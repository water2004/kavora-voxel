package dev.voxel.world;

import dev.voxel.mixin.SpriteAccess;
import dev.voxel.mixin.BlockAtlasAccess;
import dev.voxel.terrain.LabMipmaps;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import java.util.Map;
import dev.voxel.terrain.Surface;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.function.BiConsumer;

/**
 * Append-only for the lifetime of one baked model set. One dominant quad per face,
 * a low-frequency diffuse color for GI and up to eight outline boxes per state.
 * The GPU samples the game's live block atlas, including its animation frames.
 */
final class OpticalPalette {
    private static final int STRIDE = 112, CAPACITY = 32768;
    static final int BYTES = CAPACITY * STRIDE;
    private static final Direction[] FACES = Direction.values();

    final BlockStateModelSet models = Minecraft.getInstance().getModelManager().getBlockStateModelSet();
    private final ByteBuffer data = ByteBuffer.allocateDirect(BYTES).order(ByteOrder.nativeOrder());
    private final IdentityHashMap<TextureAtlasSprite, Integer> averages = new IdentityHashMap<>();
    private int uploaded, count = 1;
    private final Map<Identifier,TextureAtlasSprite> sprites;
    final boolean hasSpecular;
    private record Flux(double r, double g, double b) {}
    private static final Flux ABSENT = new Flux(0,0,0);
    private final IdentityHashMap<TextureAtlasSprite,Flux> lights = new IdentityHashMap<>();

    OpticalPalette() {
        var atlas = Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS);
        sprites = ((BlockAtlasAccess)atlas).voxel$sprites();
        hasSpecular = LabMipmaps.ENABLED && sprites.keySet().stream().anyMatch(id -> id.getPath().endsWith("_s"));
        data.putInt(0, 0x808080);
        data.putInt(12, 0x808080);
        data.putFloat(100,1f);
        data.putFloat(104,1f);
        // Slot zero has no shape. Share the pack's snow colour with
        // snow-capped distant treetops, including coarse pages without IDs.
        var snow = models.get(Blocks.SNOW_BLOCK.defaultBlockState()).particleMaterial().sprite();
        data.putInt(64, averageFor(snow));
    }

    void flush(BiConsumer<Integer, ByteBuffer> upload) {
        if (uploaded == count) return;
        int start = uploaded * STRIDE;
        upload.accept(start, data.slice(start, count * STRIDE - start));
        uploaded = count;
    }

    int color(int material) {
        return data.getInt((material & 0x7fff) * STRIDE) & 0xffffff;
    }

    float power(int material) { return data.getFloat((material & 0x7fff)*STRIDE+100); }

    int emission(int material, BlockState state) {
        int slot = material & 0x7fff;
        return slot==0 ? state.getLightEmission() : data.getInt(slot*STRIDE+8)>>>28;
    }

    // Integrate colour and the LabPBR mask together, once per sprite.
    // A mip of the mask paired with a single albedo texel can sample the
    // wick instead of the flame. Match frame UVs even for unequal pack
    // resolutions. The world field uses a steady mean over the sheets.
    private Flux flux(TextureAtlasSprite sprite) {
        var base = sprite.contents();
        var companion = sprites.get(base.name().withSuffix("_s"));
        if (companion == null) return ABSENT;
        var mask = companion.contents();
        var spec = ((SpriteAccess)mask).voxel$originalImage();
        var image = ((SpriteAccess)base).voxel$originalImage();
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

    int append(BlockState state, int optical, BlockMaterials.Entry rule) {
        int kind = optical >>> 24;
        if (kind == BlockOptics.AIR || count == CAPACITY) return kind << 24;
        int id = count++;
        int start = id * STRIDE;
        int upGrey = 255;
        var client = Minecraft.getInstance();
        var model = models.get(state);
        var fallback = model.particleMaterial().sprite();
        BakedQuad[] faces = new BakedQuad[6];
        boolean thin = kind == BlockOptics.THIN || (kind == BlockOptics.WATER && !state.is(Blocks.WATER));
        PlantSheets sheets = thin && state.getLightEmission() == 0 ? new PlantSheets(state) : null;
        TextureAtlasSprite overlay = null;
        if (state.is(Blocks.WATER) || state.is(Blocks.LAVA)) {
            fallback = client.getModelManager().getFluidStateModelSet().get(state.getFluidState()).stillMaterial().sprite();
        } else {
            var parts = new ArrayList<BlockStateModelPart>();
            model.collectParts(RandomSource.create(0L), parts);
            for (var part : parts) {
                for (int i = 0; i <= 6; i++) {
                    for (var q : part.getQuads(i == 6 ? null : FACES[i])) {
                        if (sheets != null) sheets.add(q);
                        int f = q.direction().get3DDataValue();
                        if (kind == BlockOptics.SOLID && state.is(Blocks.GRASS_BLOCK) && f >= 2
                                && q.materialInfo().isTinted()) {
                            overlay = q.materialInfo().sprite();
                        } else if (faces[f] == null || area(q) > area(faces[f])) faces[f] = q;
                    }
                }
            }
        }
        int tint = 0xffffff, tinted = 0, glow = 0, flags = boxes(start, state, kind);
        int r = 0, g = 0, b = 0;
        double red=0, green=0, blue=0;
        for (int f = 0; f < 6; f++) {
            var quad = faces[f];
            var sprite = quad == null ? fallback : quad.materialInfo().sprite();
            int family = Surface.glowFamily(sprite.contents().name());
            if (family != 0 && (glow == 0 || glow >> 6 == family))
                glow |= (family << 6) | (1 << f);
            int factor = 0xffffff;
            if (quad != null && quad.materialInfo().isTinted()) {
                var source = client.getBlockColors().getTintSource(state, quad.materialInfo().tintIndex());
                if (source != null) {
                    tint = factor = Integer.reverseBytes(source.color(state)) >>> 8;
                    tinted |= 1 << f;
                }
            }
            if (quad != null) flags |= orientation(quad, f) << (4 + 3 * f);
            data.putInt(start + 16 + f * 8, uv(sprite.getU0(), sprite.getV0()));
            data.putInt(start + 20 + f * 8, uv(sprite.getU1(), sprite.getV1()));
            if (hasSpecular) {
                Flux flux = lights.computeIfAbsent(sprite, this::flux);
                red += flux.r * (factor & 255) / 255.;
                green += flux.g * (factor >> 8 & 255) / 255.;
                blue += flux.b * (factor >> 16 & 255) / 255.;
            }
            int rgb = averageFor(sprite);
            if (f == 1) upGrey = ((rgb & 255) + 2*(rgb >> 8 & 255) + (rgb >> 16 & 255)) >> 2;
            r += (rgb & 255) * (factor & 255);
            g += (rgb >> 8 & 255) * (factor >> 8 & 255);
            b += (rgb >> 16 & 255) * (factor >> 16 & 255);
        }
        // Full solid cubes need no intersection boxes. Reuse the first
        // two words for the tinted side overlay where the model has one.
        if (overlay != null) {
            flags |= 1 << 27;
            data.putInt(start + 64, uv(overlay.getU0(), overlay.getV0()));
            data.putInt(start + 68, uv(overlay.getU1(), overlay.getV1()));
        }
        // Distant columns retain the palette index, without the local
        // cell's area bit. Carry the same fluid emission law to them.
        if (state.is(Blocks.LAVA)) flags |= 1 << 26;
        // Medium-specific bit. Water uses it for a source, glass for an
        // undyed interface. The terrain tree carries the same palette ID.
        if ((kind == BlockOptics.WATER && state.getFluidState().isSource())
                || state.is(Blocks.GLASS) || state.is(Blocks.GLASS_PANE)) flags |= 1 << 25;
        int planes = sheets == null ? 0 : sheets.write(data, start);
        flags |= planes << 22;
        int level = state.getLightEmission();
        data.putInt(start+96, rule.id()).putFloat(start+100, rule.power())
                .putFloat(start+104, rule.transmission()).putInt(start+108, level);
        if (level>0 && rule.tint()!=-1) optical = rule.tint();
        // The LabPBR mask controls visible radiance per texel. Its coverage
        // (e.g. a flame on a mostly transparent sprite) cannot replace the
        // block light that Minecraft propagated to neighbouring vertices.
        // Keep the authored hue and allow added emission on any material.
        double peak = Math.max(red, Math.max(green, blue));
        if (peak > 0) {
            int authored = (int)Math.round(15 * Math.sqrt(peak / 6.));
            level = Math.max(level, authored);
            optical = (int)Math.round(255 * red / peak)
                    | (int)Math.round(255 * green / peak) << 8
                    | (int)Math.round(255 * blue / peak) << 16;
        }
        data.putInt(start, (optical & 0xffffff) | (upGrey << 24));
        // Above the six tint flags, carry the emitter shape for light
        // bricks, which have a palette index but no voxel type byte.
        int emitter = kind == BlockOptics.THIN ? 2 : kind == BlockOptics.SOLID ? 1 : 0;
        data.putInt(start + 4, tint | tinted << 24 | emitter << 30);
        data.putInt(start + 8, flags | level << 28);
        data.putInt(start + 12, r / 1530 | (g / 1530) << 8 | (b / 1530) << 16 | glow << 24);
        return (kind << 24) | (planes > 0 ? BlockOptics.SHEETS : 0) | id;
    }

    private static float area(BakedQuad quad) {
        return quad.position0().distanceSquared(quad.position1()) * quad.position0().distanceSquared(quad.position3());
    }

    // The UV transform of an axis-aligned cube is a swap and two reflections.
    // Choose the dominant axes of the quad so rotated logs do not all run vertically.
    private static int orientation(BakedQuad q, int face) {
        int x = face >= 4 ? 2 : 0, y = face < 2 ? 2 : 1;
        float xu = 0, yu = 0, xv = 0, yv = 0;
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) & 3;
            float du = UVPair.unpackU(q.packedUV(i)) - UVPair.unpackU(q.packedUV(j));
            float dv = UVPair.unpackV(q.packedUV(i)) - UVPair.unpackV(q.packedUV(j));
            float dx = q.position(i).get(x) - q.position(j).get(x);
            float dy = q.position(i).get(y) - q.position(j).get(y);
            xu += dx * du;
            yu += dy * du;
            xv += dx * dv;
            yv += dy * dv;
        }
        boolean swap = Math.abs(yu) > Math.abs(xu);
        return (swap ? 1 : 0) | ((swap ? yu : xu) < 0 ? 2 : 0) | ((swap ? xv : yv) < 0 ? 4 : 0);
    }

    private static int uv(float u, float v) {
        return Math.round(u * 65535) | Math.round(v * 65535) << 16;
    }

    int averageFor(TextureAtlasSprite sprite) {
        return averages.computeIfAbsent(sprite, OpticalPalette::average);
    }

    private static int average(TextureAtlasSprite sprite) {
        var contents = sprite.contents();
        var pixels = ((SpriteAccess) contents).voxel$originalImage();
        int r = 0, g = 0, b = 0, count = 0;
        for (int y = 0; y < contents.height(); y += Math.max(1, contents.height() / 16)) {
            for (int x = 0; x < contents.width(); x += Math.max(1, contents.width() / 16)) {
                int c = pixels.getPixel(x, y);
                if ((c >>> 24) < 32) continue;
                r += c >> 16 & 255;
                g += c >> 8 & 255;
                b += c & 255;
                count++;
            }
        }
        return count == 0 ? 0x808080 : r / count | (g / count) << 8 | (b / count) << 16;
    }

    private static int quantize(double x) {
        return (int)Math.round(Math.clamp(x, 0., 1.) * 16);
    }

    private int boxes(int start, BlockState state, int kind) {
        if (kind <= BlockOptics.LEAVES || state.getBlock().hasDynamicShape()) return 0;
        if (kind == BlockOptics.THIN && state.getLightEmission() == 0) return 0;
        int n = 0;
        for (AABB box : state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs()) {
            int lo = quantize(box.minX) | quantize(box.minY) << 5 | quantize(box.minZ) << 10;
            int hi = quantize(box.maxX) | quantize(box.maxY) << 5 | quantize(box.maxZ) << 10;
            if (((lo ^ hi) & 31) == 0 || ((lo ^ hi) & 992) == 0 || ((lo ^ hi) & 31744) == 0) continue;
            data.putInt(start + 64 + 4 * n, lo | hi << 15);
            if (++n == 8) break;
        }
        return n;
    }
}
