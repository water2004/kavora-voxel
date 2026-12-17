"""Shared liquid/ice transport. One intensity and one complementary sky/ground fraction."""
import torch
import torch.nn.functional as F
from adapt import condition, student
from infer import load
from survey import DATA, SAMPLES


def inputs(path_fn, root, split):
    # Preserve the angular solution with a deterministic subset of each split.
    files = path_fn(DATA,split)[::8]
    for layer in ("liquid","ice"):
        for space in ("camera","environment"):
            files.extend(path_fn(root/layer/space,split))
    files.extend(path_fn(root/"ice/dense",split))
    files.extend(path_fn(root/"liquid/forward",split))
    return files


def build():
    net=student(True)
    net.load_state_dict(torch.load(DATA/"angular/weights.pt",map_location="cpu",weights_only=True))
    old=net.final_conv
    head=torch.nn.Conv2d(old.in_channels,2,1,device="cuda")
    with torch.no_grad():
        head.weight.zero_()
        head.bias.zero_()
        head.weight[:1].copy_(old.weight)
        head.bias[:1].copy_(old.bias)
    net.final_conv=head
    return net.to(memory_format=torch.channels_last)


def features(raw):
    # Match transportPhase in cloud_features.comp. Attenuate only the
    # excess over the broad two-collision lobe, preserving the OPAC tail.
    x=condition(raw,True)
    g2=raw[...,5].square()
    q=1.+g2.square()-2.*g2*raw[...,8]
    broad=(1.-g2.square())/(4.*torch.pi*q*q.sqrt())
    phase=raw[...,11].expm1()
    beam=phase*raw[...,6]
    diffuse=(1.-raw[...,6])/(4.*torch.pi)
    filtered=torch.lerp(torch.minimum(phase,broad),phase,beam/(beam+diffuse))
    x[:,11]=filtered.log1p()*(raw[...,4]>0)
    return x


def patches(file):
    raw=load(file)
    interaction=-torch.expm1(-raw[...,4])
    if not (interaction>0).any():
        return
    direct=(raw[...,12]+raw[...,13])/SAMPLES
    if file.parent==DATA:
        sky=escaped=torch.zeros_like(interaction)
    else:
        sky=raw[...,14]/SAMPLES
        escaped=sky+raw[...,15]/SAMPLES
        if (escaped>interaction+.001).any() or (raw[...,12:]<0).any():
            raise ValueError(f"Invalid transport in {file}")
    x=features(raw)[0]
    y=torch.stack([sky,escaped,direct,interaction])
    # Fill the receptive field around narrow views and panorama rows,
    # with loss restricted to the traced pixels.
    h,w=x.shape[-2:]
    if h<256 or w<256:
        dx,dy=max(0,256-w),max(0,256-h)
        pad=(dx//2,dx-dx//2,dy//2,dy-dy//2)
        x=F.pad(x[None],pad,"replicate")[0]
        y=F.pad(y,pad)
    for a,b in zip(x.split(256,-1),y.split(256,-1)):
        if b[-1].any():
            yield torch.cat([a,b])


def prepare(files):
    samples=[sample for file in files for sample in patches(file)]
    print(f"{len(samples)} nonempty patches from {len(files)} views",flush=True)
    return torch.stack(samples).contiguous(memory_format=torch.channels_last)


def metrics(net, images):
    x=images[:,:12].to(dtype=next(net.parameters()).dtype,memory_format=torch.channels_last)
    result=net(x).float()
    sky,escaped,truth,interaction=images[:,12:].chunk(4,1)
    # Do not assign the energy from paths truncated by the bounce limit
    # to either hemisphere. Archived directional labels have escaped=0.
    upper=torch.sigmoid(result[:,1:])*escaped
    return result[:,:1]*interaction,truth,interaction,(upper-sky).abs(),escaped


def predict(net, features, panorama):
    # Follow CloudModel.plan and prepare.comp, including the two duplicated
    # longitude texels. Do not split a panorama into separate training crops.
    h,w=features.shape[-2:]
    dh,dw=2+(-(h+2))%64,2+(-(w+2))%64
    y=torch.arange(h+dh,device=features.device)-dh//2
    x=torch.arange(w+dw,device=features.device)-dw//2
    x=1+(x-1)%(w-2) if panorama else x.clamp(0,w-1)
    padded=features[:,:,y.clamp(0,h-1)[:,None],x[None,:]]
    raw=net(padded.contiguous(memory_format=torch.channels_last)).float()
    raw=raw[...,dh//2:dh//2+h,dw//2:dw//2+w]
    return torch.cat([raw[:,:1].clamp_min(0.),raw[:,1:].sigmoid()],1)*(features[:,4:5]>0)


@torch.inference_mode()
def report(root,path_fn):
    import csv
    from padding import local_windows
    net=build()
    net.load_state_dict(torch.load(root/"joint/weights.pt",map_location="cpu",weights_only=True))
    net.eval().half()
    local_windows(net)
    with (root/"joint/blind.csv").open("w",newline="") as f:
        writer=csv.writer(f)
        writer.writerow(["layer","projection","cloud_pixels","direct_nL1","upper_fraction_mae","unresolved_fraction"])
        for layer in ("liquid","ice"):
            for projection in (("camera","environment","dense" if layer=="ice" else "forward")):
                totals=torch.zeros(6,device="cuda",dtype=torch.float64)
                for file in path_fn(root/layer/projection,"blind"):
                    raw=load(file)
                    direct,upper=predict(net,features(raw).half(),projection=="environment")[0]
                    hit=-torch.expm1(-raw[...,4])
                    truth=raw[...,12:14].sum(-1)/SAMPLES
                    sky=raw[...,14]/SAMPLES
                    escaped=raw[...,14:].sum(-1)/SAMPLES
                    totals+=torch.stack([(hit>0).sum(),(direct*hit-truth).abs().sum(),truth.sum(),
                                         (upper*escaped-sky).abs().sum(),escaped.sum(),hit.sum()])
                n,a,b,c,d,e=totals.tolist()
                if not (b>0 and d>0 and e>0):
                    raise ValueError(f"No cloud transport in {layer}/{projection} blind views")
                row=[layer,projection,int(n),a/b,c/d,1.-d/e]
                print(row,flush=True)
                writer.writerow(row)
