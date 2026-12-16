"""Pack the joint checkpoint and a resolution-independent dispatch graph for the mod."""
import argparse
from pathlib import Path
import struct
import torch
from graph import Plan, Map

ASSET = Path(__file__).resolve().parents[2]/"src/main/resources/sky/clouds/transport.bin"


def package(checkpoint, dest):
    state = {k: v.numpy() for k,v in torch.load(checkpoint, map_location="cpu", weights_only=True).items()}
    # A U-Net with six downsamplings. Changing the viewport scales all
    # levels together. Serialize their divisors and aliasing, not pixels.
    plan = Plan(state)
    commands = bytearray()
    for op, args in plan.commands:
        mask = sum(1 << i for i, x in enumerate(args) if isinstance(x, Map))
        values = [x.slot if isinstance(x, Map) else x for x in args]
        values.extend([0]*(16-len(values)))
        commands += struct.pack("<16si16i", op.encode(), mask, *values)
    with dest.open("wb") as f:
        f.write(struct.pack("<4s3i",b"KVN1",len(plan.slots),len(plan.commands),len(plan.params)))
        for div,channels in plan.slots:
            f.write(struct.pack("<2i",div,channels))
        f.write(commands)
        f.write(plan.params)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkpoint", type=Path)
    parser.add_argument("--output",type=Path,default=ASSET)
    args = parser.parse_args()
    package(args.checkpoint, args.output)
