"""Read-only Iris inventory and non-overwriting Kavora API 8 scaffolding. Python 3.10+."""
import argparse
from contextlib import contextmanager
import json
from pathlib import Path, PurePosixPath
import posixpath
import re
import shutil
import sys
import zipfile

REPO = Path(__file__).resolve().parents[4]
STAGES = {".vsh", ".fsh", ".csh", ".gsh", ".tcs", ".tes"}
SOURCE = STAGES | {".glsl", ".inc", ".h"}
COMMENT = re.compile(r"/\*.*?\*/|//[^\n]*", re.S)
INCLUDE = re.compile(r'^\s*#\s*include\s*["<]([^">]+)[">]', re.M)
TARGETS = re.compile(r"\b(RENDERTARGETS|DRAWBUFFERS)\s*:\s*([0-9N][0-9N, \t]*)")
RESOURCE = re.compile(r"\b(?:(?:colortex|depthtex|shadowtex|shadowcolor|colorimg|shadowcolorimg)\d+|"
                      r"gcolor|gdepth|gnormal|composite|gaux[1-4]|watershadow|shadow|noisetex)\b")
HAZARDS = re.compile(r"\b(?:mc_\w+|at_\w+|va\w+Coord|gl_FragData|gl_FragColor|gl_FragDepth|gl_VertexID|"
                     r"gl_ModelView\w*|gl_Projection\w*|image\w+|atomic\w+|subgroup\w+|"
                     r"dFd[xy]\w*|fwidth|textureGrad|textureGather|textureLod|texelFetch|discard|"
                     r"barrier|memoryBarrier\w*|shared|EmitVertex|gl_Layer|layout|buffer)\b")
CONFIG = re.compile(r"^(?:program|flip|blend|alphaTest|scale|size|texture|customTexture|image|bufferObject|"
                    r"uniform|variable|profile|screen|sliders|iris|clouds|oldLighting|separateAo|"
                    r"particles|shadow|rain|weather|underwater|vignette|beacon|frustum|dh|voxy|"
                    r"allowConcurrentCompute)(?:\.|[A-Z]|$)")
DIRECTIVES = re.compile(r"\bconst\s+\w+\s+(\w+(?:ClearColor|Clear|Format|MipmapEnabled|Nearest)|"
                        r"wetnessHalflife|drynessHalflife|shadowMapResolution|shadowDistance|"
                        r"workGroups|workGroupsRender)\s*=\s*([^;]+);")


def natural(name):
    return tuple((0, int(s)) if s.isdigit() else (1, s) for s in re.split(r"(\d+)", name))


def regular_files(root):
    for path in sorted(root.rglob("*")):
        if path.is_symlink() or not path.resolve().is_relative_to(root):
            raise ValueError(f"Refusing link outside regular pack files: {path}")
        if path.is_file():
            yield path.relative_to(root).as_posix(), path


@contextmanager
def sources(source):
    base = source.resolve()
    if base.is_dir():
        files = dict(regular_files(base))
        yield files.keys(), lambda name: files[name].read_bytes()
    else:
        with zipfile.ZipFile(base) as archive:
            files = {}
            for entry in archive.infolist():
                if entry.is_dir():
                    continue
                path = PurePosixPath(entry.filename.replace("\\", "/"))
                if path.is_absolute() or ".." in path.parts or path.as_posix() in files:
                    raise ValueError(f"Unsafe or duplicate archive path: {entry.filename}")
                files[path.as_posix()] = entry
            yield files.keys(), lambda name: archive.read(files[name])


def root_for(names, source):
    roots = set()
    for name in names:
        segments = name.split("/")
        if "__MACOSX" in segments or PurePosixPath(name).suffix not in STAGES:
            continue
        if "shaders" in segments[:-1]:
            roots.add("/".join(segments[:segments.index("shaders")+1]) + "/")
    if not roots and source.is_dir() and source.resolve().name == "shaders":
        return ""
    if len(roots) != 1:
        raise ValueError(f"Expected one shaders/ tree with entry points, found {sorted(roots)}")
    return roots.pop()


def analyze(path, text):
    hints = []
    for match in COMMENT.finditer(text):
        for directive in TARGETS.finditer(match.group()):
            hints.append([text.count("\n", 0, match.start())+1, directive[1], directive[2].strip()])
    code = COMMENT.sub(lambda m: "\n"*m.group().count("\n"), text)
    refs = []
    for inc in INCLUDE.findall(code):
        target = inc[1:] if inc.startswith("/") else posixpath.join(posixpath.dirname(path), inc)
        refs.append(posixpath.normpath(target))
    return {key: value for key, value in {
        "include": list(dict.fromkeys(refs)),
        "targetHints": hints,
        "resourceTokens": sorted(set(RESOURCE.findall(code))),
        "uniformNames": sorted(set(re.findall(r"\buniform\s+(?:(?:readonly|writeonly|highp|mediump|lowp|coherent)\s+)*\w+\s+(\w+)", code))),
        "review": sorted(set(HAZARDS.findall(code))-{"layout"}),
        "constants": DIRECTIVES.findall(code),
        "conditionLines": len(re.findall(r"^\s*#\s*(?:if|ifdef|ifndef|elif)\b", code, re.M))
    }.items() if value}


def inventory(source):
    with sources(source) as (names, read):
        root = root_for(names, source)
        paths = {name[len(root):] for name in names if name.startswith(root)}
        entries = sorted((p for p in paths if PurePosixPath(p).suffix in STAGES and
                          ("/" not in p or re.fullmatch(r"world[^/]*/[^/]+", p))), key=natural)
        if not entries:
            raise ValueError("No shader entry points in shaders/ or shaders/world*/")
        code, settings, missing, cycles, legacy = {}, [], set(), set(), []

        def load(path):
            raw = read(root+path)
            try:
                return raw.decode("utf-8-sig")
            except UnicodeDecodeError:
                legacy.append(path)
                return raw.decode("latin1")

        def visit(path, stack):
            if path in stack:
                cycles.add(" -> ".join(stack[stack.index(path):]+[path]))
            elif path not in code:
                code[path] = analyze(path, load(path))
                for child in code[path].get("include", ()):
                    if child not in paths:
                        missing.add((path, child))
                    else:
                        visit(child, stack+[path])

        for entry in entries:
            visit(entry, [])
        if "shaders.properties" in paths:
            raw = load("shaders.properties")
            for line in re.sub(r"\\\r?\n\s*", " ", raw).splitlines():
                key, sep, val = line.strip().partition("=")
                if sep and CONFIG.match(key.strip()):
                    settings.append([key.strip(), val.strip()])
        return {
            "notice": "Lexical candidates only. No macro evaluation, active-path selection, read/write inference or execution ordering.",
            "root": root, "entries": entries, "properties": settings,
            "propertyFiles": sorted(p for p in paths if p.endswith(".properties")),
            "licenseFiles": sorted(n for n in names if re.search(r"(?i)(^|/)(licen[sc]e|notice|copying|credits)[^/]*$", n)),
            "otherSources": sorted(p for p in paths-code.keys() if PurePosixPath(p).suffix in SOURCE),
            "unresolvedIncludes": sorted(missing), "cycles": sorted(cycles),
            "nonUtf8": sorted(legacy), "files": dict(sorted(code.items()))
        }


def init_pack(dest, template, identifier, name):
    if not re.fullmatch(r"[a-z0-9_-]+", identifier) or not name.strip():
        raise ValueError("Use a lowercase pack --id and a non-empty --name")
    src = REPO/"examples"/"shaderpacks"/template/"kavora"
    spec = json.loads((src/"pack.json").read_text("utf-8"))
    spec.update(id=identifier, name=name)
    dest.mkdir(parents=True, exist_ok=False)
    shutil.copytree(src, dest/"kavora")
    (dest/"kavora"/"pack.json").write_text(json.dumps(spec, ensure_ascii=False, indent=2)+"\n", encoding="utf-8")


def pack(source, dest, extra):
    base = source.resolve()
    if dest.suffix.lower() not in {".kavora", ".zip"} or dest.resolve().is_relative_to(base):
        raise ValueError("Choose a new .zip or .kavora outside the input directory")
    files = dict(regular_files(base))
    if "kavora/pack.json" not in files:
        raise ValueError("Expected kavora/pack.json under the input directory")
    chosen = {n for n in files if n.startswith("kavora/") or
              re.fullmatch(r"(?i)(licen[sc]e|notice|copying|credits)(?:[._-][^/]*)?", n)}
    for item in extra:
        more = {n for n in files if n == item or n.startswith(item.rstrip("/")+"/")}
        if not more:
            raise ValueError(f"No matching files for --include {item}")
        chosen.update(more)
    dest.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(dest, "x") as archive:
        for name in sorted(chosen):
            info = zipfile.ZipInfo(name)
            info.compress_type = zipfile.ZIP_DEFLATED
            with files[name].open("rb") as source_file, archive.open(info, "w") as target:
                shutil.copyfileobj(source_file, target)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="cmd", required=True)
    scan = commands.add_parser("scan", help="Inventory an Iris directory or ZIP without extracting it")
    scan.add_argument("source", type=Path)
    scan.add_argument("-o", "--output", type=Path, help="New JSON file (default stdout)")
    init = commands.add_parser("init", help="Copy a working API 8 example into a new directory")
    init.add_argument("dest", type=Path)
    init.add_argument("--id", required=True)
    init.add_argument("--name", required=True)
    init.add_argument("--template", choices=("first-light", "layers"), default="first-light")
    build = commands.add_parser("pack", help="Create a new archive with kavora/ and root license notices")
    build.add_argument("source", type=Path)
    build.add_argument("dest", type=Path)
    build.add_argument("--include", action="append", default=[], help="Also package this relative file or directory")
    args = parser.parse_args()
    if args.cmd == "scan":
        result = inventory(args.source)
        if not args.output:
            print(json.dumps(result, ensure_ascii=False, indent=2))
            return
        args.output.parent.mkdir(parents=True, exist_ok=True)
        with args.output.open("x", encoding="utf-8") as out:
            json.dump(result, out, ensure_ascii=False, indent=2)
            out.write("\n")
        print("  ".join(f"{key}={len(result[key])}" for key in
                        ("entries", "files", "properties", "unresolvedIncludes", "cycles", "nonUtf8")))
    elif args.cmd == "init":
        init_pack(args.dest, args.template, args.id, args.name)
        print(args.dest)
    else:
        pack(args.source, args.dest, args.include)
        print(args.dest)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, zipfile.BadZipFile, RuntimeError) as error:
        sys.exit(str(error))
