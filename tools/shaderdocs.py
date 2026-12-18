"""Build the offline API 8 reader from Markdown. Requires markdown-it-py 4."""
import argparse
import difflib
import zipfile
from collections import Counter
import html
import json
from pathlib import Path
import re
import sys

from markdown_it import MarkdownIt

ROOT = Path(__file__).resolve().parents[1]
DOC = ROOT/"docs/shaderpacks"
API = ROOT/"src/main/resources/voxel/api"
VK = ROOT/"src/shaderShared/java/dev/voxel/vk"
CLIENT = ROOT/"src/main/java/dev/voxel"
SKILL = ROOT/".agents/skills/kavora-iris-port/SKILL.md"
SECTIONS = {
    "Architecture": {
        "Pack development": {"README":"Welcome", "overview":"How a pack works", "structure":"Files and directories",
                             "frame-order":"Life of a frame", "bindings":"From JSON to GLSL"},
    },
    "Reference": {
        "API 8": {"catalog":"Reference overview"},
        "Pack configuration": {"pack-json":"pack.json", "preprocessor":"Includes and macros",
                               "settings":"Settings and presets", "effects":"Game effects"},
        "Programs": {"program-order":"Overview and order", "scene-programs":"Scene programs",
                     "compute":"Compute programs", "graphics":"Graphics programs", "control":"Conditions and copies"},
        "Vertex attributes": {"attributes":"Overview", "quad-mid-uv":"QuadMidUV", "object-ref":"ObjectRef",
                              "object-info":"ObjectInfo", "object-key":"ObjectKey", "object-material":"ObjectMaterial"},
        "Buffers and images": {"buffers":"Overview", "view":"View color and depth", "opaque":"Opaque snapshots",
                               "attachments":"Scene attachments", "images":"Storage and sampled images",
                               "assets":"Textures and buffers", "history":"Image history"},
        "Uniforms and expressions": {"uniforms":"Overview", "camera":"Camera and coordinates",
                                    "expressions":"Frame expressions", "queries":"Game queries", "push":"Push constants"},
        "World and geometry": {"world-data":"Overview", "cells":"Cells and block states", "regions":"Geometry and regions",
                               "meshes":"Terrain and model vertices", "lights":"Dynamic lights", "capabilities":"GPU features"},
        "Presentation": {"presentation":"Color and foreground", "reconstruction":"Motion and reconstruction"},
    },
    "How-to": {
        "Rendering techniques": {"tasks":"Choose a task", "riverbed":"See through water",
                                 "wetness":"Let wet surfaces dry", "exposed-ground":"Shelter indoor floors", "materials":"Classify materials"},
        "Porting from Iris": {"iris-example":"Port a two-pass pack"},
    },
    "Getting Started": {
        "Your first pack": {"01-first-pixels":"1. Make a working pack"},
        "Light and color": {"02-air":"2. Distance fog", "03-rays":"3. Sunlight through trees", "04-color":"4. Bloom and exposure"},
        "Scene geometry": {"05-water":"5. Terrain and water", "06-lights":"6. Leaves and torches",
                           "07-shadows":"7. Terrain shadows", "08-models":"8. Moving shadows"},
        "Motion and output": {"09-history":"9. Temporal reconstruction", "10-hands":"10. Hands and packaging"},
        "All lessons": {"getting-started":"Course map and downloads"},
    },
    "Index": {
        "API 8 lookup": {"fields":"JSON fields", "endpoints":"Inputs and variables", "symbols":"GLSL functions", "layouts":"Structs and macros", "constants":"Formats and flags"},
        "Authoring": {"manifest":"Manifest and settings", "resources":"Resource planning", "frame":"Frame state", "graph":"Graph execution"},
        "Rendering": {"scene":"Game draw stages", "world":"World coordinates", "temporal":"Temporal integration", "advanced":"LabPBR and ray queries"},
        "Testing and porting": {"practice":"Troubleshooting", "iris":"Iris porting checklist"},
    }
}
PAGES = {name:items for groups in SECTIONS.values() for name,items in groups.items()}
REF=set(SECTIONS["Index"]["API 8 lookup"])
SOURCES={p.stem:p for p in DOC.rglob("*.md")}
MD = MarkdownIt("commonmark",{"html":False}).enable("table")
GUIDES = {
    "actors":"meshes","world":"cells","terrain":"meshes","model_textures":"meshes","lights":"lights",
    "distant":"world","lab_sample":"advanced","geometry":"capabilities","view":"camera","temporal":"reconstruction","resolved":"reconstruction"
}
ENDPOINT = re.compile(r'define\("([^"]+)",Port\.(\w+)\)')
SIG = re.compile(r'^(\w+\s+(\w+)\s*\([^\n;]*?\))\s*\{', re.M)
FIELD_FILES = {
    "pack":"pack.json", "resources":"resources.json", "frame":"frame.json", "graph":"passes.json",
    "scene":"scene.json", "options":"options.json", "blockMaterials":"materials.json",
    "surfaces":"surfaces.json", "batchProgram":"batch.json"
}
FIELD_TOPICS = {
    "resources.images":"images", "resources.textures":"assets", "resources.buffers":"assets",
    "resources.imports":"bindings", "scene.attachments":"attachments", "graph[].copy":"control",
    "graph[].push":"push", "graph[].program.graphics":"graphics", "frame.queries":"queries",
    "frame.device":"capabilities", "WorldGrid":"cells", "pack.host":"effects",
    "pack.sections":"cells", "pack.region":"regions", "pack.jitter":"reconstruction",
}


def read(path):
    return path.read_text(encoding="utf-8-sig")


def macro(name):
    return "KV_INPUT_"+re.sub("([A-Z])",r"_\1",name.replace(".","_")).upper()


def check():
    def compare(label, expected, actual):
        a=set(expected)
        b=set(actual)
        if a!=b:
            raise ValueError(f"{label}: missing {sorted(a-b)}, obsolete {sorted(b-a)}")

    def entries(name):
        return re.findall(r"^\| \x60([^\x60]+)\x60 \|",read(SOURCES[name]),re.M)

    compare("pages", SOURCES, (p for g in PAGES.values() for p in g))
    compare("signatures", [s for f in API.glob("*.glsl") for s,_ in SIG.findall(read(f))], entries("symbols"))
    inputs=dict(ENDPOINT.findall(read(VK/"Input.java")))
    queries=re.findall(r'case "([^"]+)" ->',read(CLIENT/"shader/pack/GameValues.java"))
    facts=" ".join(" ".join(re.findall('"([^"]+)"',block)) for block in
                   re.findall(r'facts\((.*?)\);',read(VK/"GraphPlan.java"),re.S)).split()
    device=re.findall(r'"((?:limits|vulkan|compute|present)\.[a-zA-Z]+)"',read(CLIENT/"vk/DeviceProfile.java"))
    compare("endpoints",list(inputs)+["attachment.<name>","texture:<namespace>:<path>","rays"]+queries+facts+device,
            entries("endpoints"))
    fields=entries("fields")
    for name in REF:
        duplicates=[s for s,count in Counter(entries(name)).items() if count>1]
        if duplicates:
            raise ValueError(f"Duplicate entries: {duplicates}")
    for owner,expr,prefix in [
        ("PackSpec","manifest,MANIFEST","pack."), ("PackSpec","json,file","resources."),
        ("PackSpec",'present,"presentation"',"resources.presentation."),
        ("PackSpec",'image.getAsJsonObject(),"image"',"resources.images[]."),
        ("PackSpec","entry.getValue().getAsJsonObject(),entry.getKey()","resources.imports.*."),
        ("PackSpec","step,spec.graph","graph[]."), ("SceneSpec","json,spec.scene","scene."),
        ("SceneSpec","program,e.getKey()","scene.programs.*."), ("SceneSpec","sampler,read.getKey()","scene.programs.*.samplers.*.")
    ]:
        groups=re.findall(r'keys\('+re.escape(expr)+r',(.*?)\);',read(VK/(owner+".java")),re.S)
        if not groups:
            raise ValueError(f"No key validator for {owner} {expr}")
        keys=re.findall('"([^"]+)"',"".join(groups))
        compare(prefix,keys,{key[len(prefix):].split(".")[0].removesuffix("[]") for key in fields if key.startswith(prefix)})
    layouts=set(entries("layouts"))
    for f in API.glob("*.glsl"):
        for struct,block in re.findall(r"struct\s+(\w+)\s*\{(.*?)\};",read(f),re.S):
            for declaration in re.sub(r"//[^\n]*","",block).split(";"):
                if declaration.strip():
                    for member in declaration.split(None,1)[1].split(","):
                        if struct+"."+member.strip() not in layouts:
                            raise ValueError(f"Missing {struct}.{member}")
    for archive in (DOC/"downloads").glob("*.zip"):
        with zipfile.ZipFile(archive) as pack:
            if "kavora/pack.json" not in pack.namelist():
                raise ValueError(f"{archive.name}: missing pack manifest")
            for name in pack.namelist():
                if name.endswith(".json"):
                    content=pack.read(name).decode("utf-8-sig").replace("\r\n","\n")
                    if content.strip()!=json.dumps(json.loads(content),indent=2,ensure_ascii=False):
                        raise ValueError(f"{archive.name}: inconsistent JSON in {name}")
    for file in [*SOURCES.values(),SKILL,ROOT/"docs/README.md"]:
        content=read(file)
        for href in re.findall(r"\]\(([^)]+)\)",content):
            if not href.startswith(("http:","https:","#")) and not (file.parent/href.split("#")[0]).exists():
                raise ValueError(f"{file.name}: broken link {href}")
        for token in MD.parse(content):
            if token.type=="fence" and token.info.strip()=="json":
                value=json.loads(token.content)
                if token.content.rstrip()!=json.dumps(value,indent=2,ensure_ascii=False):
                    raise ValueError(f"{file.name}: expected a two-space JSON example")
    return inputs


def compress(text):
    return " ".join(html.unescape(re.sub("<[^>]+>", " ",text)).split())


def slug(text):
    return re.sub(r"[^a-zA-Z0-9_.\u3400-\u9fff]+","-",text).strip("-")


def field_example(path, value):
    # Start at the file root even for fields documented under a shared type.
    parts=path.split(".")
    if parts[0]=="WorldGrid":
        parts[:1]=["pack","sections"]
    elif parts[0]=="graphics":
        parts[:1]=["graph[]","program","graphics"]
    elif parts[:2]==["surfaces","Rule"]:
        parts[1]="blocks[]"
    keys={"imports":"base","programs":"translucent" if "samplers" in parts else "opaque",
          "attachments":"surface","samplers":"litGround","pages":"root","spaces":"view"}
    for i in range(len(parts)-1,0,-1):
        part=parts[i] if parts[i]!="*" else keys[parts[i-1]]
        value={part.removesuffix("[]"):[value] if part.endswith("[]") else value}
    if parts[0]=="graph[]":
        value=[value]
    return FIELD_FILES[parts[0].removesuffix("[]")],json.dumps(value,ensure_ascii=False,indent=2)


def json_fields(prefix, value):
    """Index declarations by schema path, leaving user-chosen map keys out of the index."""
    if isinstance(value,list):
        for item in value:
            yield from json_fields(prefix+"[]",item)
    if not isinstance(value,dict):
        return
    if prefix in ("pack.sections","pack.region"):
        prefix="WorldGrid"
    elif prefix=="graph[].program.graphics":
        prefix="graphics"
    elif prefix in ("surfaces.blocks[]","surfaces.sprites[]","surfaces.materials[]"):
        prefix="surfaces.Rule"
    named=prefix in {"resources.imports","resources.batch.spaces","scene.programs","scene.attachments",
                     "scene.programs.*.samplers","options.pages"}
    for name,child in value.items():
        key=prefix+"."+("*" if named else name)
        yield key
        yield from json_fields(key,child)


def build():
    inputs=check()
    pages={}
    refs={}
    code={}
    paths={}

    def add_file(path):
        path=path.resolve()
        if not path.is_file() or not path.is_relative_to(ROOT):
            raise ValueError(path)
        key=path.relative_to(ROOT).as_posix()
        code[key]=read(path)
        return "#file/"+key

    renderer=ROOT/"packs/kavora-voxel"
    add_file(renderer/"pack.json")
    for path in sorted((renderer/"graph").glob("*.json")):
        add_file(path)
    for root in (API, ROOT/"examples/course", ROOT/"examples/shaderpacks"):
        for path in sorted(root.rglob("*")):
            if path.is_file() and path.suffix in {".json",".glsl",".vsh",".fsh",".comp",".vert",".frag",".py",".properties"}:
                add_file(path)

    def link(match):
        href=match[1]
        if href.startswith(("https:","http:","#")):
            return match[0]
        path=(source.parent/href).resolve()
        if path.suffix==".zip":
            return 'download href="'+path.relative_to(DOC).as_posix()+'"'
        if path==DOC/"index.html":
            return 'href="#search"'
        if path in SOURCES.values():
            return f'href="#{path.stem}"'
        if path.is_dir():
            return 'href="#files/'+path.relative_to(ROOT).as_posix()+'/"'
        return 'href="'+add_file(path)+'"'

    for group,items in PAGES.items():
        for page,label in items.items():
            source=SOURCES[page]
            text=read(source)
            rows=[]
            meta={}
            if page=="fields":
                text,examples=text.split("## Object and array examples")
                for field,example in re.findall(r"^### Example \x60([^\x60]+)\x60\n\n\x60{3}json\n(.*?)\n\x60{3}",examples,re.M|re.S):
                    meta[field]=json.loads(example)[field.split(".")[-1]]
            if page in REF:
                section=guide=""
                for line in text.splitlines():
                    if line.startswith("## "):
                        section=line[3:]
                        guide=GUIDES.get(section.removeprefix("api/").split(".")[0],"")
                    if line.startswith("[Usage and examples]"):
                        guide=Path(line.split("(")[1].rstrip(")")).stem
                    if line.startswith("| ") and not line.startswith(("| -","| "+chr(96))):
                        columns=line[2:-2].split(" | ")
                    if not line.startswith("| "+chr(96)):
                        continue
                    values=[v.strip(chr(96)) for v in line[2:-2].split(" | ")]
                    if len(columns)!=len(values):
                        raise ValueError(line)
                    name=values[0]
                    fn=name.split("(")[0].split()[-1] if page=="symbols" else name
                    key=page+"/"+slug(name)
                    if key in refs:
                        raise ValueError(f"Duplicated permalink {key}")
                    data=dict(zip(columns[1:],values[1:]))
                    topic=guide
                    if page=="fields":
                        value=meta[name] if data["Example"].startswith("[Example]") else json.loads(data["Example"])
                        filename,example=field_example(name,value)
                        data["Example"]=example
                        data["Example file"]="kavora/"+filename
                        topic=next((v for k,v in FIELD_TOPICS.items() if name==k or name.startswith((k+".",k+"[]"))),guide)
                    if page=="endpoints" and "Example alias" in data:
                        member="queries" if section=="Game queries" else "device"
                        data["Example file"]="kavora/frame.json"
                        data["Example"]=json.dumps({member:{data["Example alias"]:name}},indent=2)
                    if page=="endpoints" and name in inputs:
                        data["Binding macro"]=macro(name)
                        data["Descriptor"]=inputs[name]
                        data["Import"]=json.dumps({"imports":{"example":{"source":name,"binding":0}}},indent=2)
                    if page=="symbols":
                        data["Include"]='#include "'+section+'"'
                    refs[key]={"page":page,"group":section,"name":name,"fn":fn,"data":data,"guide":topic}
                    rows.append(key)
                    paths.setdefault(fn,[]).append(key)
            content=MD.render(text)
            if page=="fields":
                content=re.sub(r'<a href="#example-[^"]+">Example</a>',"<code>[Example]</code>",content)
            content=re.sub(r'href="([^"]+)"',link,content)
            def image(m):
                rel=(source.parent/m[1]).resolve().relative_to(DOC)
                return 'src="'+rel.as_posix()+'"'
            content=re.sub(r'src="([^"]+)"',image,content)
            heads=[]
            def heading(m):
                title=compress(m[2])
                node="s"+str(len(heads)+1)
                heads.append([node,title,m[1]])
                return f'<h{m[1]} id="{node}">{m[2]}</h{m[1]}>'
            content=re.sub(r"<h([23])>(.*?)</h\1>",heading,content)
            if rows:
                row_iter=iter(rows)
                def cell(m):
                    key=next(row_iter)
                    return f'<tr id="row-{key.split("/")[1]}"><td><a class="entry" href="#{key}">{m[1]}</a></td>'
                content=re.sub(r"<tr>\s*<td>(.*?)</td>",cell,content)
                if next(row_iter,None):
                    raise ValueError("Not enough rows in "+page)
            pages[page]={"title":label,"group":group,"content":content,"heads":heads}

    # Only bundled, human-readable sources are exposed. No local or upstream private packs.
    for name,source in sorted(code.items()):
        if name.startswith("src/") or name.endswith(".md"):
            continue
        if name.endswith(".json"):
            # The shipped renderer's own declarations are compact on disk.
            # Indent the copy shown by the reader without changing the pack.
            value=json.loads(source)
            if name.startswith("packs/"):
                code[name]=json.dumps(value,ensure_ascii=False,indent=2)+"\n"
            prefix=next((k for k,v in FIELD_FILES.items() if Path(name).name==v),None)
            if not prefix:
                continue
            for field in set(json_fields(prefix,value)):
                for key in paths.get(field,[]):
                    if key.startswith("fields/"):
                        refs[key].setdefault("uses",[]).append(name)
        for word in set(re.findall(r"\b[A-Za-z_]\w*(?:\.\w+)*\b",source)):
            for key in paths.get(word,[]):
                if not key.startswith("fields/"):
                    refs[key].setdefault("uses",[]).append(name)
    return {"sections":SECTIONS,"pages":pages,"refs":refs,"files":dict(sorted(code.items())),"lessons":course()}


def course():
    # Read the same installable archives that readers download.
    result={}
    before={}
    for n in range(11):
        filename=f"afterglow-{n}.zip" if n else "amber.zip"
        with zipfile.ZipFile(DOC/"downloads"/filename) as archive:
            files={path[7:]:archive.read(path).decode("utf-8-sig").replace("\r\n","\n") for path in sorted(archive.namelist())
                   if path.startswith("kavora/") and not path.endswith("/")}
        if n==0:
            pattern=r"### kavora/([^\n]+)\n\n\x60{3}\w+\n(.*?)\n\x60{3}"
            if files!={name:t+"\n" for name,t in re.findall(pattern,read(SOURCES["overview"]),re.S)}:
                raise ValueError("Amber and the architecture example differ")
        changes={}
        for name in sorted(files.keys() | before.keys()):
            if files.get(name)==before.get(name):
                continue
            if name not in before:
                changes[name]="Added"
            elif name not in files:
                changes[name]="Removed"
            else:
                changes[name]="".join(difflib.unified_diff(before[name].splitlines(True),
                    files[name].splitlines(True),fromfile="Previous",tofile="This lesson",n=2))
        result[n or "overview"]={"files":files,"changes":changes,"url":"downloads/"+filename}
        if n:
            before=files
    return result


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check",action="store_true",help="Fail if public contracts or the reader are stale")
    args=parser.parse_args()
    data=build()
    target=DOC/"site/manual.js"
    out="// Generated by tools/shaderdocs.py from public documentation and examples.\nconst manual="+json.dumps(
        data,ensure_ascii=False,separators=(",",":"))+";\n"
    if args.check:
        if not target.exists() or read(target)!=out:
            sys.exit("Offline reader out of date. Run python tools/shaderdocs.py")
    else:
        target.write_text(out,encoding="utf-8",newline="\n")
    print(f'{len(data["pages"])} chapters, {len(data["refs"])} API entries, {len(data["files"])} bundled sources')
    print(Counter(key.split("/")[0] for key in data["refs"]))


if __name__=="__main__":
    main()
