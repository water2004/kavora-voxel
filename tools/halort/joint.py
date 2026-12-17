"""Shared liquid/ice transport. One intensity and one complementary sky/ground fraction."""
import torch
import torch.nn.functional as F
from adapt import compress, condition, student
from infer import load
from survey import DATA, SAMPLES

RADIUS = 3  # Match inference/attention.comp


def inputs(path_fn, root, split):
    # Preserve the angular solution with a deterministic subset of each split.
    files = path_fn(DATA,split)[::8]
    for layer in ("liquid","ice"):
        for space in ("camera","environment"):
            files.extend(path_fn(root/layer/space,split))
    files.extend(path_fn(root/"ice/dense",split))
    files.extend(path_fn(root/"liquid/forward",split))
    return files


class NeighborhoodAttention(torch.nn.Module):
    """Every query sees the same relative offsets, independent of tile origin."""
    def __init__(self, layer):
        super().__init__()
        self.norm = layer.norm
        self.to_qkv = layer.to_qkv
        self.mem_kv = layer.mem_kv
        self.to_out = layer.to_out

    def forward(self, x):
        b, _, h, w = x.shape
        q, k, v = self.to_qkv(self.norm(x)).chunk(3, dim=1)
        _, heads, _, d = self.mem_kv.shape

        def neighborhood(t, memory):
            padded = F.pad(t, (RADIUS,)*4, mode="replicate")
            cells = F.unfold(padded, 2*RADIUS+1).view(b, heads, d, -1, h*w)
            return torch.cat((memory.expand(b, h*w, -1, -1, -1), cells.permute(0,4,1,3,2)), dim=3)

        mk, mv = self.mem_kv.to(q.dtype).unbind()
        queries = q.view(b, heads, d, h*w).permute(0,3,1,2).unsqueeze(3)
        out = F.scaled_dot_product_attention(queries, neighborhood(k, mk), neighborhood(v, mv))
        return self.to_out(out.squeeze(3).permute(0,2,3,1).reshape(b, -1, h, w))


def build():
    net=student(True)
    net.load_state_dict(torch.load(DATA/"angular/weights.pt",map_location="cpu",weights_only=True))
    # The two box filters implement the separable [1,2,1]/4 low pass.
    # Keep the full-resolution skips untouched. Plan.conv folds the filter
    # into the following learned stride-two kernel for deployment.
    for stage in net.downs[:-1]:
        stage[3][0] = torch.nn.Sequential(torch.nn.AvgPool2d(2, stride=1, padding=1),
                                         torch.nn.AvgPool2d(2, stride=1), torch.nn.PixelUnshuffle(2))
    for stage in net.ups[:-1]:
        stage[3][0] = torch.nn.Upsample(scale_factor=2, mode="bilinear", align_corners=False)
    for stage in [*net.downs, *net.ups]:
        if hasattr(stage[2], "mem_kv"):
            stage[2] = NeighborhoodAttention(stage[2])
    net.mid_attn = NeighborhoodAttention(net.mid_attn)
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


def radiance_error(a, b):
    return .6*(a-b).abs() + .4*(compress(a)-compress(b)).abs()


def translate(x, offset):
    h, w = x.shape[-2:]
    y = torch.arange(h, device=x.device) - offset[0]
    u = torch.arange(w, device=x.device) - offset[1]
    return x[:, :, y.clamp(0, h-1)[:, None], u.clamp(0, w-1)[None, :]]


def errors(net, images):
    x=images[:,:12].to(dtype=next(net.parameters()).dtype,memory_format=torch.channels_last)
    if net.training:
        # Cover one full period of the coarsest lattice. The second view
        # contains exactly the same rays, only their pixel indices change.
        period = net.downsample_factor
        offset = torch.randint(period, (2,), device=x.device) - period//2
        x = torch.cat((x, translate(x, offset))).contiguous(memory_format=torch.channels_last)
    result=net(x).float()
    if net.training:
        result, moved = result.chunk(2)
    sky,escaped,truth,interaction=images[:,12:].chunk(4,1)
    # Do not assign the energy from paths truncated by the bounce limit
    # to either hemisphere. Archived directional labels have escaped=0.
    upper=torch.sigmoid(result[:,1:])*escaped
    direct=result[:,:1]*interaction
    error = radiance_error(direct, truth) + .25*(upper-sky).abs()
    loss = error.sum()
    if net.training:
        # No repeated border samples or cells that left the crop.
        moved = translate(moved, -offset)
        agreement = radiance_error(direct, moved[:,:1]*interaction)
        agreement += .25*(upper - moved[:,1:].sigmoid()*escaped).abs()
        edge = period//2
        loss = loss + agreement[:, :, edge:-edge, edge:-edge].sum()
    return loss, interaction.sum(), direct, truth


def predict(net, features, panorama):
    # Follow CloudModel.program and prepare.comp, including the two duplicated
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
    net=build()
    net.load_state_dict(torch.load(root/"joint/weights.pt",map_location="cpu",weights_only=True))
    net.eval().half()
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
