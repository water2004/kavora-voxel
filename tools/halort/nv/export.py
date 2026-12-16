"""Lower the trained 12-channel directional network to a packed Vulkan execution plan."""
from collections import defaultdict
from dataclasses import dataclass
import struct

import numpy as np


def ceil(n, k):
    return (n+k-1)//k


@dataclass(eq=False)
class Map:
    width: int
    height: int
    channels: int

    @property
    def size(self):
        # One zero texel on each side. Strided convolutions read 16
        # positions at a time even at the smallest levels of the U-Net.
        return (32*ceil(self.width, 32)+2)*(self.height+2)*(self.channels//8)


class Plan:
    def __init__(self, state, width, height, mode):
        self.state = state
        self.params = bytearray()
        self.commands = []
        scale = 2 if mode == "half" else 1
        grid = 256 if mode == "full" else 64
        w, h = ceil(width, scale*grid)*grid, ceil(height, scale*grid)*grid
        screen = [width, height, scale, (w-width//scale)//2, (h-height//scale)//2]
        x = Map(w, h, 16)
        self.add("nv_prepare", w, h, 8, 8, w, h, x, *screen)
        root = x = self.conv("init_conv", x)
        skips = []
        for i in range(7):
            layer = f"downs.{i}"
            x = self.block(layer+".0", x)
            skips.append(x)
            x = self.parallel(layer, x)
            skips.append(x)
            x = self.conv(layer+".3.1", x, down=True) if i < 6 else self.conv(layer+".3", x)
        x = self.block("mid_block1", x)
        x = self.attention("mid_attn", x, 4)
        x = self.block("mid_block2", x)
        for i in range(7):
            layer = f"ups.{i}"
            x = self.block(layer+".0", x, skips.pop())
            x = self.parallel(layer, x, skips.pop())
            if i < 6:
                y = Map(x.width*2, x.height*2, x.channels)
                self.add("nv_transform", y.width, y.height, 8, 8, y.width, y.height, y, x, x.channels//8, -1)
                x = self.conv(layer+".3.1", y)
            else:
                x = self.conv(layer+".3", x)
        x = self.block("final_res_block", x, root)
        self.add("nv_finish", width, height, 8, 8, w, h, x, *screen,
                 self.pack(state["final_conv.weight"]), self.pack(state["final_conv.bias"]))
        self.allocate()

    def add(self, op, w, h, dx, dy, *args):
        self.commands.append((op, ceil(w, dx), ceil(h, dy), args))

    def pack(self, x):
        offset = len(self.params)//16
        self.params.extend(np.asarray(x, dtype="<f2").tobytes())
        self.params.extend(bytes(-len(self.params)%16))
        return offset

    def conv(self, name, a, b=None, *, norm=None, skip=None, down=False, double=False):
        weight = self.state[name+".weight"]
        oc, ic, k, _ = weight.shape
        if name == "init_conv":
            weight = np.pad(weight, ((0,0), (0,4), (0,0), (0,0)))
        if down:
            # Pixel unshuffle then 1x1 projection equals a stride-two 2x2 convolution.
            weight = weight.reshape(oc, ic//4, 2, 2)
            k = 2
        assert weight.shape[1] == a.channels + (b.channels if b else 0)
        assert not b or (a.width,a.height) == (b.width,b.height)
        step = 2 if down else 1
        y = Map(a.width//step, a.height//step, oc)
        bias = self.state.get(name+".bias")
        self.add(f"nv_conv{oc}", y.width, y.height, 16, 1, y.width, y.height, y, a, a.channels//8,
                 b or -1, b.channels//8 if b else 0, self.pack(weight.transpose(2,3,1,0)),
                 self.pack(bias) if bias is not None else -1,
                 self.pack(self.state[norm]) if norm else -1, skip or -1, int(double), k)
        return y

    def block(self, name, a, b=None, double=False):
        x = self.conv(name+".block1.proj", a, b, norm=name+".block1.norm.g")
        skip = self.conv(name+".res_conv", a, b) if name+".res_conv.weight" in self.state else a
        return self.conv(name+".block2.proj", x, norm=name+".block2.norm.g", skip=skip, double=double)

    def parallel(self, name, a, b=None):
        # The published forward adds attn(x) to x even when attn is identity.
        attention = name+".2.mem_kv" in self.state
        x = self.block(name+".1", a, b, double=not attention)
        return self.attention(name+".2", x, 8) if attention else x

    def attention(self, name, x, tile):
        w, h = x.width, x.height
        unit = Map(w, h, x.channels)
        self.add("nv_transform", w, h, 8, 8, w, h, unit, x, x.channels//8, self.pack(self.state[name+".norm.g"]))
        qkv = self.conv(name+".to_qkv", unit)
        y = Map(w, h, 16)
        memory = self.state[name+".mem_kv"]
        assert memory.shape == (2,4,8,4)
        self.add("nv_attention", w, h, tile, tile, w, h, y, qkv, tile, self.pack(memory))
        return self.conv(name+".to_out", y, skip=x)

    def allocate(self):
        # Recycle only identically shaped tensors, preserving the zero borders.
        last = {x:i for i, (_,_,_,args) in enumerate(self.commands) for x in args if isinstance(x, Map)}
        available = defaultdict(list)
        offset = len(self.params)//16
        self.jobs = []
        for i, (op, gx, gy, args) in enumerate(self.commands):
            maps = {x for x in args if isinstance(x, Map)}
            for x in maps:
                if not hasattr(x, 'base'):
                    pool = available[x.width,x.height,x.channels]
                    if pool:
                        x.base = pool.pop()
                    else:
                        x.base = offset
                        offset += x.size
            self.jobs.append((op, gx, gy, [x.base if isinstance(x, Map) else x for x in args]))
            for x in maps:
                if last[x] == i:
                    available[x.width,x.height,x.channels].append(x.base)
        self.bytes = offset*16


def export(checkpoint, path, w, h):
    import torch
    state = {k:v.numpy() for k,v in torch.load(checkpoint, map_location="cpu", weights_only=True).items()}
    plans = [Plan(state, w, h, m) for m in ("full","local","half")]
    weights = plans[0].params
    assert all(p.params == weights for p in plans)
    with path.open("wb") as f:
        f.write(struct.pack("<5i", 0x31564e48, w, h, max(p.bytes for p in plans), len(weights)))
        f.write(weights)
        for p in plans:
            f.write(struct.pack("<i", len(p.jobs)))
            for op, gx, gy, args in p.jobs:
                f.write(struct.pack("<16sii16i", op.encode("ascii"), gx, gy, *args, *([0]*(16-len(args)))))
    print(w, h, len(plans[0].jobs), "ops. Arena MiB", [round(p.bytes/2**20,1) for p in plans], flush=True)
