"""Independent unit sun, sky and ground transfer from the same 4096-spp paths."""
import argparse
from stage import ROOT as PROJECT, WORK, SHADERS, capture, prepare, replace, write_inverse
from survey import SAMPLES, generate, install, save_spec

ROOT = WORK.parent / "transport"


def launch(layer, env, counts, offline, dense=False):
    ice = layer == "ice"
    size = (512,160) if env else (256,256)
    projection = "environment" if env else "dense" if dense else "camera"
    out = ROOT / layer / projection
    seed = 902117 + 437*ice + 31*env + 73*dense
    views = []
    for i,(split,n) in enumerate(zip(("valid","blind","train"),counts)):
        views.extend(generate(split,n,seed+i))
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
    if env:
        replace(trace, '#include "cloud_model.glsl"', '#include "cloud_model.glsl"\n#include "environment_ray.glsl"')
        for path in (trace, SHADERS / "halo_profile.comp"):
            replace(path, "viewRay(uv-jitterPixels.xy/vec2(screen))", "environmentRay(p,size)")
    count = SAMPLES//per_batch*stripes
    capture("pt",",".join(v["name"] for v in views),out,out,count+3,offline,w,h,fixed=0,
            extra=[f"-Dvoxel.haloBatches={count}",f"-Dvoxel.haloSeed={seed}"],
            profile=f"{views[0]['name']}-gpu.csv")


if __name__=="__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("layer",choices=["liquid","ice"])
    parser.add_argument("--environment",action="store_true")
    parser.add_argument("--dense",action="store_true")
    parser.add_argument("--offline",action="store_true")
    parser.add_argument("--train",type=int,default=32)
    parser.add_argument("--valid",type=int,default=6)
    parser.add_argument("--blind",type=int,default=6)
    a=parser.parse_args()
    if a.dense and (a.layer!="ice" or a.environment):
        parser.error("Dense views are supplementary ice camera samples")
    launch(a.layer,a.environment,(a.valid,a.blind,a.train),a.offline,a.dense)
