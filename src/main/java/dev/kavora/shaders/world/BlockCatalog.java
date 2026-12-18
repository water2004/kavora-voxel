package dev.kavora.shaders.world;

import dev.kavora.shaders.mixin.BlockAtlasAccess;
import dev.kavora.shaders.mixin.SpriteAccess;
import dev.kavora.shaders.terrain.LabMipmaps;
import dev.kavora.shaders.terrain.Surface;

import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.phys.AABB;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;

/** Stable state handles for a single baked model set. The same handle
 * identifies a state's registry data, material rule and geometry ranges.
 * The CPU keeps only the summaries consumed by optional held lights. */
final class BlockCatalog {
    private static final Direction[] FACES = Direction.values();
    final BlockStateModelSet models = Minecraft.getInstance().getModelManager().getBlockStateModelSet();
    private final IdentityHashMap<TextureAtlasSprite, Integer> averages = new IdentityHashMap<>();
    private final IdentityHashMap<BlockState,Integer> handles = new IdentityHashMap<>();
    private final BlockMaterials materials;
    private final SceneStream states, geometry;
    private final ArrayList<Source> sources = new ArrayList<>();
    private final boolean needSources;
    private record Source(int color, int level, float power) {}
    private final Map<Identifier,TextureAtlasSprite> sprites;
    final boolean hasSpecular;
    private record Flux(double r, double g, double b) {}
    private static final Flux ABSENT = new Flux(0,0,0);
    private final IdentityHashMap<TextureAtlasSprite,Flux> lights = new IdentityHashMap<>();

    BlockCatalog(WorldInputs inputs) {
        materials = new BlockMaterials(inputs.rules);
        states = inputs.states;
        geometry = inputs.geometry;
        needSources = inputs.heldLights;
        var atlas = Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS);
        sprites = ((BlockAtlasAccess)atlas).voxel$sprites();
        hasSpecular = LabMipmaps.ENABLED && sprites.keySet().stream().anyMatch(id -> id.getPath().endsWith("_s"));
        handle(Blocks.AIR.defaultBlockState());
    }

    int handle(BlockState state) {
        // The first registered state is regular air. Cave and void air keep
        // their distinct registry identities even in sections with no renderable cells.
        if (state==Blocks.AIR.defaultBlockState() && !handles.isEmpty()) return 0;
        Integer existing = handles.get(state);
        if (existing!=null) return existing;
        int id=handles.size();
        append(state,materials.resolve(state));
        handles.put(state,id);
        return id;
    }

    int count() { return handles.size(); }

    // Compact snapshots carry 15 bits for the optional exact state reference.
    // Never wrap a larger handle onto an unrelated model.
    private static int compact(int id) { return id<=0x7fff ? id : 0; }
    int distantSlot(BlockState state) { return compact(handle(state)); }

    int color(int id) { return sources.get(id).color; }
    float power(int id) { return sources.get(id).power; }
    private int emission(int id) { return sources.get(id).level; }
    int emission(BlockState state) {
        if (!hasSpecular || state.isAir()) return state.getLightEmission();
        return emission(handle(state));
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

    private void append(BlockState state, BlockMaterials.Entry rule) {
        if (!needSources && states==null) return;
        var model = models.get(state);
        var fallback = model.particleMaterial().sprite();
        if (state.is(Blocks.WATER) || state.is(Blocks.LAVA))
            fallback = Minecraft.getInstance().getModelManager().getFluidStateModelSet()
                    .get(state.getFluidState()).stillMaterial().sprite();
        var parts = new ArrayList<BlockStateModelPart>();
        model.collectParts(RandomSource.create(0L), parts);
        int begin=words();
        BakedQuad[] faces = hasSpecular ? new BakedQuad[6] : null;
        for (var part:parts) {
            for (int i=0; i<=6; i++) {
                for (var q:part.getQuads(i==6 ? null : FACES[i])) {
                    if (geometry!=null) quad(state,q,i);
                    if (faces==null) continue;
                    int f=q.direction().get3DDataValue();
                    if (faces[f]==null || area(q)>area(faces[f])) faces[f]=q;
                }
            }
        }
        int end=words();
        var fluid=state.getFluidState();
        var map=state.getMapColor(EmptyBlockGetter.INSTANCE,BlockPos.ZERO);
        int rgb=map==MapColor.NONE ? -1 : Integer.reverseBytes(map.col)>>>8;
        int dye=-1;
        if (state.getBlock() instanceof StainedGlassBlock glass) dye=glass.getColor().getTextureDiffuseColor();
        if (state.getBlock() instanceof StainedGlassPaneBlock pane) dye=pane.getColor().getTextureDiffuseColor();
        if (dye!=-1) dye=Integer.reverseBytes(dye)>>>8;
        int level=state.getLightEmission();
        int tint=rgb==-1 ? 0x848b91 : rgb;
        if (level>0 && rule.tint()!=-1) tint=rule.tint();
        double red=0, green=0, blue=0;
        if (faces!=null && !state.isAir()) for (var q:faces) {
            var sprite=q==null ? fallback : q.materialInfo().sprite();
            int factor=q==null ? 0xffffff : tint(state,q);
            var flux=lights.computeIfAbsent(sprite,this::flux);
            red+=flux.r*(factor&255)/255.;
            green+=flux.g*(factor>>8&255)/255.;
            blue+=flux.b*(factor>>16&255)/255.;
        }
        if (needSources) {
            double peak=Math.max(red, Math.max(green,blue));
            if (peak>0) {
                level=Math.max(level,(int)Math.round(15*Math.sqrt(peak/6.)));
                tint=(int)Math.round(255*red/peak) | (int)Math.round(255*green/peak)<<8
                        | (int)Math.round(255*blue/peak)<<16;
            }
            sources.add(new Source(tint,level,rule.power()));
        }
        if (states==null) return;
        boolean dynamic=state.getBlock().hasDynamicShape();
        int outline=words();
        if (geometry!=null && !dynamic) boxes(state.getShape(EmptyBlockGetter.INSTANCE,BlockPos.ZERO).toAabbs());
        int collision=words();
        if (geometry!=null && !dynamic) boxes(state.getCollisionShape(EmptyBlockGetter.INSTANCE,BlockPos.ZERO).toAabbs());
        int flags=(state.isAir()?1:0) | (state.isSolidRender()?2:0) | (dynamic?4:0)
                | (state.getRenderShape()==RenderShape.INVISIBLE?8:0)
                | (fluid.getType().isSame(Fluids.WATER)?16:0) | (fluid.getType().isSame(Fluids.LAVA)?32:0)
                | (fluid.isSource()?64:0) | (state.is(Blocks.WATER)||state.is(Blocks.LAVA)?128:0)
                | (state.hasBlockEntity()?256:0);
        var offset=state.getOffset(BlockPos.ZERO);
        var out=states.append(128);
        out.putInt(Block.getId(state)).putInt(BuiltInRegistries.BLOCK.getId(state.getBlock()))
                .putInt(flags).putInt(state.getLightEmission());
        out.putInt(rgb).putInt(dye).putInt(averageFor(fallback)).putInt(Surface.faceGroup(fallback.contents().name()));
        out.putInt(rule.id()).putInt(rule.tint()).putFloat(rule.power()).putInt(rule.row());
        out.putInt(outline).putInt((collision-outline)/6).putInt(collision).putInt((words()-collision)/6);
        out.putInt(begin).putInt((end-begin)/32).putInt(BuiltInRegistries.FLUID.getId(fluid.getType())).putInt(fluid.getAmount());
        out.putFloat((float)offset.x).putFloat((float)offset.y).putFloat((float)offset.z).putFloat(0);
        bounds(out,fallback);
        out.putFloat((float)(red/6.)).putFloat((float)(green/6.)).putFloat((float)(blue/6.)).putFloat(0);
    }

    private int words() { return geometry==null ? 0 : geometry.bytes()/4; }

    private void boxes(java.util.List<AABB> boxes) {
        var out=geometry.append(Math.multiplyExact(24,boxes.size()));
        for (var b:boxes) {
            out.putFloat((float)b.minX).putFloat((float)b.minY).putFloat((float)b.minZ);
            out.putFloat((float)b.maxX).putFloat((float)b.maxY).putFloat((float)b.maxZ);
        }
    }

    private static void bounds(ByteBuffer out,TextureAtlasSprite sprite) {
        out.putFloat(sprite.getU0()).putFloat(sprite.getV0()).putFloat(sprite.getU1()).putFloat(sprite.getV1());
    }

    private static int tint(BlockState state,BakedQuad quad) {
        if (!quad.materialInfo().isTinted()) return 0xffffff;
        var source=Minecraft.getInstance().getBlockColors().getTintSource(state,quad.materialInfo().tintIndex());
        return source==null ? 0xffffff : Integer.reverseBytes(source.color(state))>>>8;
    }

    private void quad(BlockState state,BakedQuad q,int cull) {
        var out=geometry.append(128);
        for (int i=0;i<4;i++) {
            var pos=q.position(i);
            out.putFloat(pos.x()).putFloat(pos.y()).putFloat(pos.z());
            out.putFloat(UVPair.unpackU(q.packedUV(i))).putFloat(UVPair.unpackV(q.packedUV(i)));
        }
        var info=q.materialInfo();
        var sprite=info.sprite();
        bounds(out,sprite);
        out.putInt(q.direction().get3DDataValue()).putInt(cull).putInt(info.tintIndex()).putInt(tint(state,q));
        out.putInt(averageFor(sprite)).putInt(Surface.faceGroup(sprite.contents().name())).putInt(0).putInt(0);
    }

    private static float area(BakedQuad quad) {
        return quad.position0().distanceSquared(quad.position1()) * quad.position0().distanceSquared(quad.position3());
    }

    int averageFor(TextureAtlasSprite sprite) {
        return averages.computeIfAbsent(sprite, BlockCatalog::average);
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
}
