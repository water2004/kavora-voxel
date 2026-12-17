"""Match the renderer's high ice sheet, including its independent OPAC phase table."""
import random
from stage import SHADERS, VK, replace


def views(samples, seed):
    rng = random.Random(seed)
    for i, v in enumerate(samples):
        # The ice deck disappears in a storm. Keep thin transition states.
        v["rain"] = round(.90*v["rain"],5)
        v["pitch"] = rng.randint(-79,-25)
        if i%5 == 2:
            v["altitude"] = rng.randint(4900,7630)
        if i%8 == 3:
            v["altitude"] = rng.randint(8860,10800)
            v["pitch"] = rng.randint(20,72)


def overcast(samples, seed, root):
    # Bias the supplementary cases towards significant high cloud. A
    # uniform weather origin commonly lands between ice filaments.
    import numpy as np
    rng = random.Random(seed)
    field = np.fromfile(root/"src/main/resources/sky/clouds/revelation_maps.bin",
                        dtype=np.uint8,offset=4*(1024**2+256**2+32**2),
                        count=4*512**2).reshape(512,512,4)/255.
    types = np.maximum(1.5*field[...,:3]-.5,0.)
    types[...,2] *= 2
    density = (types**3).sum(-1)*8*field[...,3]**2
    for v in samples:
        # Vary longitude within the same split. Average over a patch
        # comparable to the projected footprint on the high sheet.
        z = int(v["z"]/786000*512)
        candidates = []
        for _ in range(256):
            x = rng.randint(-249999,249999)
            i = int(x/786000*512)
            score = density[np.arange(z-4,z+5)[:,None]%512,np.arange(i-4,i+5)%512].mean()
            candidates.append((score,x))
        v["x"] = sorted(candidates)[rng.randint(235,255)][1]
        v["rain"] = min(v["rain"],.50)


def install():
    renderer = VK.parent / "shader/builtin/HybridRenderer.java"
    replace(renderer, "double u = (eye.x-1.5*dx)/20000, v = (eye.z-1.5*dz)/20000;",
            "double u = (surveyX-.5*dx)/20000, v = (surveyZ-.5*dz)/20000;")
    replace(renderer,"Math.IEEEremainder(eye.x-dx, 3144000)","Math.IEEEremainder(surveyX, 3144000)")
    replace(renderer,"Math.IEEEremainder(eye.z-dz, 3144000)","Math.IEEEremainder(surveyZ, 3144000)")
    for name in ("pt_trace.comp","pt_field.comp"):
        replace(SHADERS/name,'#include "formation.glsl"', '#define PT_ICE\n#include "formation.glsl"')
    replace(SHADERS/"halo_profile.comp",'#include "sky.glsl"','#define PT_ICE\n#include "sky.glsl"')
