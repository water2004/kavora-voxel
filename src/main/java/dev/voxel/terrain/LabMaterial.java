package dev.voxel.terrain;

import com.mojang.blaze3d.platform.NativeImage;
import dev.voxel.mixin.SpriteAccess;
import java.util.*;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.resources.Identifier;

/** One record on the albedo sprite for both the CPU lighting field and GPU lookups. */
public final class LabMaterial {
    public record Flux(double r,double g,double b) {}
    private static final Flux ABSENT = new Flux(0,0,0);
    private static final LabMaterial EMPTY = new LabMaterial(0,null,null,null,null,ABSENT);

    private final int index;
    final LabStorage storage;
    final MapData normal, specular;
    final LabMipmaps.Relief relief;
    private final Flux flux;

    private LabMaterial(int index, LabStorage storage, MapData normal, MapData specular,
                        LabMipmaps.Relief relief, Flux flux) {
        this.index=index;
        this.storage=storage;
        this.normal=normal;
        this.specular=specular;
        this.relief=relief;
        this.flux=flux;
    }

    public static LabMaterial of(SpriteContents base) {
        var value=((LabMipmaps.Tag)base).voxel$material();
        return value==null ? EMPTY : value;
    }

    public int index() { return index; }
    public Flux flux() { return flux; }
    public boolean hasSpecular() { return specular!=null; }

    // A live map belongs to the game. A stored map belongs to this resource reload.
    record MapData(Identifier live, LabStorage.Map stored) {}

    private record Source(SpriteContents base, SpriteContents normal, SpriteContents specular) {}

    public static List<SpriteContents> prepare(Identifier atlas, List<SpriteContents> sprites, int level, int limit) {
        var byName=new HashMap<Identifier,SpriteContents>();
        for (var sprite:sprites) byName.put(sprite.name(),sprite);
        var pairs=new ArrayList<Source>();
        var bases=new HashSet<SpriteContents>();
        for (var sprite:sprites) {
            var n=byName.get(sprite.name().withSuffix("_n"));
            var s=byName.get(sprite.name().withSuffix("_s"));
            if (n==null && s==null) continue;
            pairs.add(new Source(sprite,n,s));
            bases.add(sprite);
        }
        if (pairs.isEmpty()) return sprites;
        pairs.sort(Comparator.comparing(p -> p.base.name()));
        var builder=new LabStorage.Builder(level);
        var detached=new HashSet<SpriteContents>();
        var storage=new LabStorage();
        int index=0;
        try {
            for (var pair:pairs) {
                var n=pair.normal;
                var s=pair.specular;
                var normal=classify(n,LabMipmaps.NORMAL,bases,detached,builder);
                var specular=classify(s,LabMipmaps.SPECULAR,bases,detached,builder);
                var relief=n==null ? null : LabMipmaps.Relief.measure(image(n),n.width(),n.height());
                var emission=s==null ? ABSENT : flux(pair.base,s,specular.stored);
                var material=new LabMaterial(++index,storage,normal,specular,relief,emission);
                ((LabMipmaps.Tag)pair.base).voxel$material(material);
            }
            storage.build(atlas,builder,limit);
            if (detached.isEmpty()) return sprites;
            var retained=new ArrayList<>(sprites);
            retained.removeIf(detached::contains);
            return retained;
        } finally {
            detached.forEach(SpriteContents::close);
        }
    }

    private static MapData classify(SpriteContents sprite, LabMipmaps role, Set<SpriteContents> bases,
                                    Set<SpriteContents> detached, LabStorage.Builder builder) {
        if (sprite==null) return null;
        var pixels=image(sprite);
        // Keep frame scheduling, interpolation, layered names and nontrivial sheets in Minecraft.
        if (sprite.isAnimated() || bases.contains(sprite) || pixels.getWidth()!=sprite.width()
                || pixels.getHeight()!=sprite.height()) {
            ((LabMipmaps.Tag)sprite).voxel$role(role);
            return new MapData(sprite.name(),null);
        }
        detached.add(sprite);
        return new MapData(null,builder.add(role,pixels));
    }

    private static NativeImage image(SpriteContents sprite) {
        return ((SpriteAccess)sprite).voxel$originalImage();
    }

    // Integrate colour and the LabPBR mask together, once per sprite.
    // A mip of the mask paired with a single albedo texel can sample the
    // wick instead of the flame. Match frame UVs even for unequal pack
    // resolutions. The world field uses a steady mean over the sheets.
    private static Flux flux(SpriteContents base, SpriteContents mask, LabStorage.Map stored) {
        if (stored!=null && (stored.mask&8)==0) {
            int alpha=stored.constants>>>24;
            if (alpha==0 || alpha==255) return ABSENT;
        }
        var spec=image(mask);
        var image=image(base);
        int sw = mask.width(), sh = mask.height(), bw = base.width(), bh = base.height();
        int sx = spec.getWidth() / sw, bx = image.getWidth() / bw;
        int sc = sx * (spec.getHeight() / sh), bc = bx * (image.getHeight() / bh);
        int width = Math.max(sw, bw), height = Math.max(sh, bh), frames = Math.max(sc, bc);
        double red = 0, green = 0, blue = 0;
        for (int frame = 0; frame < frames; frame++) {
            int su = frame % sx * sw, sv = frame % sc / sx * sh;
            int bu = frame % bx * bw, bv = frame % bc / bx * bh;
            for (int y = 0; y < height; y++) {
                int sy = sv + (int)((y + .5) * sh / height);
                int by = bv + (int)((y + .5) * bh / height);
                for (int x = 0; x < width; x++) {
                    int a = spec.getPixel(su + (int)((x + .5) * sw / width), sy) >>> 24;
                    if (a == 0 || a == 255) continue;
                    int c = image.getPixel(bu + (int)((x + .5) * bw / width), by);
                    double weight = (c >>> 24) / 255. * (a / 254.);
                    int r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
                    red += r * r * weight;
                    green += g * g * weight;
                    blue += b * b * weight;
                }
            }
        }
        double area = 255. * 255. * width * height * frames;
        return new Flux(red / area, green / area, blue / area);
    }
}
