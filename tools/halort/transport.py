"""Independent unit sun, sky and ground transfer from the same 4096-spp paths."""
import argparse
import json
import random
import numpy as np
from stage import ROOT as PROJECT, WORK, SHADERS, capture, prepare, replace, write_inverse
from survey import DATA, SAMPLES, generate, install, save_spec

ROOT = WORK.parent / "transport"


def backlit(split,count,seed):
    # Revisit only training/validation/held-out views from the same split.
    # Use optical depth, never path labels or a model's residuals, to find
    # views where the apparent light source actually falls behind a cloud.
    candidates=[]
    for folder in (DATA,ROOT/"liquid/camera"):
        w,h=json.loads((folder/"trace.json").read_text())["image"]
        for view in json.loads((folder/"views.json").read_text()):
            if view["split"]!=split:
                continue
            image=np.fromfile(folder/(view["name"]+f".{w}x{h}.ptdata"),"<f4").reshape(-1,16)
            disc=image[image[:,8]>np.cos(np.deg2rad(2)),4]
            depth=float(np.median(disc)) if disc.size else 0.
            if depth>1.:
                candidates.append((depth,view))
    rng=random.Random(seed)
    rng.shuffle(candidates)
    # Stratify by optical depth to keep both thin edges and dense cores.
    if len(candidates)<count:
        raise ValueError(f"{split} has only {len(candidates)} backlit views")
    candidates.sort(key=lambda item:item[0])
    return [dict(candidates[int((i+.5)*len(candidates)/count)][1],name=f"{split}{i:04}")
            for i in range(count)]


def launch(layer, env, counts, offline, dense=False,forward=False):
    ice = layer == "ice"
    size = (512,160) if env else (256,256)
    projection = "environment" if env else "dense" if dense else "camera"
    if forward:
        projection,size="forward",(160,128)
    out = ROOT / layer / projection
    seed = 902117 + 437*ice + 31*env + 73*dense + 107*forward
    views = []
    for i,(split,n) in enumerate(zip(("valid","blind","train"),counts)):
        views.extend((backlit if forward else generate)(split,n,seed+i))
    if ice:
        import ice_field
        ice_field.views(views,seed)
        if env or dense:
            ice_field.overcast(views,seed,PROJECT)
        if env:
            for v in views:
                v["altitude"] = min(v["altitude"], 7400)
    depth, per_batch, stripes = 128,128,8
    save_spec(out,"trace.json",dict(spp=SAMPLES,depth=depth,seed=seed,image=size,
              layer=layer,projection=projection,channels=["multiple","first","sky","ground"]))
    save_spec(out,"views.json",views)
    write_inverse(out, ice)
    w,h = size
    views = [v for v in views if not (out/f"{v['name']}.{w}x{h}.ptdata").exists()]
    if not views:
        return
    prepare("pt",per_batch,depth,survey=True,stripes=stripes)
    install(views)
    trace = SHADERS / "pt_trace.comp"
    replace(trace, "#define PT_GROUP", "#define PT_BOUNDARIES\n#define PT_GROUP")
    if ice:
        ice_field.install()
    if forward or env:
        projection="PT_FORWARD" if forward else "PT_ENVIRONMENT"
        include='#include "capture_ray.glsl"'
        for path in (trace, SHADERS / "halo_profile.comp"):
            replace(path,include,f"#define {projection}\n{include}")
    count = SAMPLES//per_batch*stripes
    capture("pt",",".join(v["name"] for v in views),out,out,count+3,offline,w,h,fixed=0,
            extra=[f"-Dvoxel.haloBatches={count}",f"-Dvoxel.haloSeed={seed}"],
            profile=f"{views[0]['name']}-gpu.csv")


if __name__=="__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("layer",choices=["liquid","ice"])
    parser.add_argument("--environment",action="store_true")
    parser.add_argument("--dense",action="store_true")
    parser.add_argument("--forward",action="store_true")
    parser.add_argument("--offline",action="store_true")
    parser.add_argument("--train",type=int,default=32)
    parser.add_argument("--valid",type=int,default=6)
    parser.add_argument("--blind",type=int,default=6)
    a=parser.parse_args()
    if a.dense and (a.layer!="ice" or a.environment):
        parser.error("Dense views are supplementary ice camera samples")
    if a.forward and (a.layer!="liquid" or a.environment or a.dense):
        parser.error("Forward views use liquid camera samples")
    launch(a.layer,a.environment,(a.valid,a.blind,a.train),a.offline,a.dense,a.forward)
