"""Build local, optional Fabric packs from the SDK lock. The game never downloads native code."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[1]
NATIVE = ROOT / "native"
BUILD = ROOT / "build" / "native"
OUTPUT = ROOT / "build" / "addons"
PLATFORM = "windows-x86_64"


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def verify(root, name, entry, fetch):
    for relative, expected in entry["files"].items():
        path = root / name / relative
        if path.is_file() and digest(path) == expected:
            continue
        if not fetch:
            raise SystemExit(f"Missing or invalid {path}. Supply a verified SDK tree or use --fetch.")
        path.parent.mkdir(parents=True, exist_ok=True)
        url = f'https://raw.githubusercontent.com/{entry["repo"]}/{entry["tag"]}/{relative}'
        temp = path.with_suffix(path.suffix + ".part")
        print(f"Fetching {name}/{relative}", flush=True)
        try:
            with urllib.request.urlopen(url, timeout=300) as response, temp.open("wb") as stream:
                while block := response.read(1024 * 1024):
                    stream.write(block)
            if digest(temp) != expected:
                raise SystemExit(f"SHA-256 mismatch for {url}")
            temp.replace(path)
        finally:
            temp.unlink(missing_ok=True)


def bundle(root, name, entry, version):
    mod = f"kavora-voxel-{name}"
    descriptor = {
        "schemaVersion": 1, "id": mod, "version": version, "environment": "client",
        "name": f"Kavora Voxel | {name.upper()} SDK {entry['tag']}",
        "description": "Optional Vulkan provider discovery for Kavora Voxel.",
        "custom": {"kavora-voxel:provider": 1}
    }
    target = OUTPUT / f"{mod}-{version}-{PLATFORM}.jar"
    sources = [root / name / path for path in entry["files"]]
    files = [BUILD / "Release" / f"kv_{name}.dll"] + [p for p in sources if p.suffix == ".dll"]
    folder = f"native/{PLATFORM}/"
    with zipfile.ZipFile(target, "w", compression=zipfile.ZIP_DEFLATED) as jar:
        jar.writestr("fabric.mod.json", json.dumps(descriptor, indent=2))
        jar.writestr(folder + "files.sha256", "".join(f"{digest(p)}  {p.name}\n" for p in files))
        for path in files:
            jar.write(path, folder + path.name)
        for path in sources:
            if path.suffix in (".txt", ".md"):
                jar.write(path, "licenses/" + path.name)
    print(f"{target.name}: {target.stat().st_size / 2**20:.2f} MiB")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sdk", type=Path, default=ROOT / ".dev" / "sdk")
    parser.add_argument("--fetch", action="store_true", help="Download locked SDK files after reviewing vendor terms")
    parser.add_argument("providers", nargs="*", help="dlss fsr xess (default all)")
    args = parser.parse_args()
    root = args.sdk.resolve()
    lock = json.loads((NATIVE / "sdk.lock.json").read_text(encoding="utf8"))
    names = list(dict.fromkeys(args.providers or [key for key in lock if key != "vulkan"]))
    if not all(name in lock and name != "vulkan" for name in names):
        parser.error("Unknown provider")
    for name in ["vulkan", *names]:
        verify(root, name, lock[name], args.fetch)
    version = re.search(r"(?m)^version = '([^']+)'", (ROOT / "build.gradle").read_text(encoding="utf8"))[1]
    subprocess.run(["cmake", "-S", NATIVE, "-B", BUILD, "-A", "x64",
                    f"-DSDK={root}", f"-DKV_VERSION={version}", "-DPACKS=" + ";".join(names)], check=True)
    subprocess.run(["cmake", "--build", BUILD, "--config", "Release", "--parallel"], check=True)
    OUTPUT.mkdir(parents=True, exist_ok=True)
    for name in names:
        bundle(root, name, lock[name], version)


if __name__ == "__main__":
    main()
