"""Compare native outputs to PyTorch on exactly the 12 FP16 inputs read from Vulkan."""
import csv
import numpy as np


def verify(folder, scenes, w, h):
    import torch
    from torch.nn import functional as F
    from infer import alignment,padded
    from padding import local_windows,resize
    from score_survey import weights
    from survey import DATA

    with torch.inference_mode(), (folder/"agreement.csv").open("w",newline="") as f:
        writer=csv.writer(f)
        writer.writerow(["scene","variant","width","height","active","nL1","bias","max_abs","sum_ref","sum_native"])
        net=weights(DATA,"angular")
        for mode in ("full","local","half"):
            if mode=="local":
                local_windows(net)
            for name in scenes:
                path = folder / f"{name}.{w}x{h}.{mode}.nvdata"
                raw=np.fromfile(path,dtype="<f2",count=w*h*12).reshape(h,w,12)
                out=np.fromfile(path,dtype="<f4",offset=w*h*24).reshape(h,w)
                if not np.isfinite(out).all() or not np.isfinite(raw).all():
                    raise FloatingPointError(path.name)
                x=torch.from_numpy(raw).cuda().permute(2,0,1)[None]
                buf,crop=padded(resize(x,.5 if mode=="half" else 1.),alignment(net) if mode=="full" else net.downsample_factor)
                y=net(buf)[0,0][crop].float()
                if mode=="half":
                    y=F.interpolate(y[None,None],size=(h,w),mode="bilinear",align_corners=False)[0,0]
                ref=torch.where(x[0,4]>0,y.clamp_min(0),0.).cpu().numpy()
                error=out.astype(np.float64)-ref
                energy=ref.sum(dtype=np.float64)
                if not np.isfinite(energy) or energy<=0:
                    raise ValueError(f"No finite positive reference energy for {path.name}")
                row=[name,mode,w,h,int((raw[...,4]>0).sum()),abs(error).sum()/energy,
                     error.sum()/energy,abs(error).max(),energy,out.sum(dtype=np.float64)]
                writer.writerow(row)
                print(name,mode,np.round(row[5:],6))
