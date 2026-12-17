"""Lower the trained 12-channel directional network to a packed Vulkan execution plan."""
from collections import defaultdict
from dataclasses import dataclass

import numpy as np


@dataclass(eq=False)
class Map:
    divisor: int
    channels: int
    slot: int | None = None


class Plan:
    def __init__(self, state):
        if state["init_conv.weight"].shape[1] != 12 or state["final_conv.weight"].shape != (2,16,1,1):
            raise ValueError("Expected the joint 12-input direct and boundary model")
        self.state = state
        self.params = bytearray()
        self.commands = []
        self.slots = []
        x = Map(1, 16)
        self.add("prepare", x, 0, 0, 0, 0, 0)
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
        x = self.attention("mid_attn", x)
        x = self.block("mid_block2", x)
        for i in range(7):
            layer = f"ups.{i}"
            x = self.block(layer+".0", x, skips.pop())
            x = self.parallel(layer, x, skips.pop())
            if i < 6:
                y = Map(x.divisor//2, x.channels)
                self.add("transform", y, x, x.channels//8, -1)
                x = self.conv(layer+".3.1", y)
            else:
                x = self.conv(layer+".3", x)
        x = self.block("final_res_block", x, root)
        self.add("finish", x, 0, 0, 0, 0, 0,
                 self.pack(state["final_conv.weight"]), self.pack(state["final_conv.bias"]))
        self.allocate()

    def add(self, op, *args):
        self.commands.append((op, (0, 0, *args)))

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
            # Compose the binomial prefilter and the learned four phases.
            # One tap of zero border suffices for this stride-two 4x4 kernel.
            phases = weight.reshape(oc, ic//4, 2, 2)
            lowpass = np.outer([1, 2, 1], [1, 2, 1]).astype(weight.dtype)/16
            k = 4
            weight = np.zeros((oc, ic//4, k, k), dtype=phases.dtype)
            for y in range(2):
                for x in range(2):
                    weight[:, :, y:y+3, x:x+3] += phases[:, :, y:y+1, x:x+1]*lowpass
        assert weight.shape[1] == a.channels + (b.channels if b else 0)
        assert not b or a.divisor == b.divisor
        step = 2 if down else 1
        y = Map(a.divisor*step, oc)
        bias = self.state.get(name+".bias")
        self.add(f"conv{oc}", y, a, a.channels//8,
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
        return self.attention(name+".2", x) if attention else x

    def attention(self, name, x):
        unit = Map(x.divisor, x.channels)
        self.add("transform", unit, x, x.channels//8, self.pack(self.state[name+".norm.g"]))
        qkv = self.conv(name+".to_qkv", unit)
        y = Map(x.divisor, 16)
        memory = self.state[name+".mem_kv"]
        assert memory.shape == (2,4,8,4)
        self.add("attention", y, qkv, 8, self.pack(memory))
        return self.conv(name+".to_out", y, skip=x)

    def allocate(self):
        # Recycle only identically shaped tensors, preserving the zero borders.
        last = {x:i for i, (_, args) in enumerate(self.commands) for x in args if isinstance(x, Map)}
        available = defaultdict(list)
        for i, (_, args) in enumerate(self.commands):
            maps = dict.fromkeys(x for x in args if isinstance(x, Map))
            for x in maps:
                if x.slot is None:
                    key = x.divisor, x.channels//8
                    if available[key]:
                        x.slot = available[key].pop()
                    else:
                        x.slot = len(self.slots)
                        self.slots.append(key)
            for x in maps:
                if last[x] == i:
                    available[x.divisor, x.channels//8].append(x.slot)
