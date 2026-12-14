package dev.voxel.world;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.*;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;

import static dev.voxel.world.TerrainSection.*;

/** One baked-model epoch. Stored block properties and biome names survive atlas repacks. */
final class DistantModels {
    private record Style(int fixed, int slot, int abgr, BlockState state, Biome biome, BlockTintSource tint) {
        static Style constant(int color, int slot) { return new Style(color, slot, 0, null, null, null); }
    }
    private static final Style MISSING = Style.constant(0x8410, 0);
    private final Registry<Biome> biomes;
    private final IdentityHashMap<BlockState, Integer> shapes = new IdentityHashMap<>();
    private final Long2ObjectLinkedOpenHashMap<String> names = new Long2ObjectLinkedOpenHashMap<>();
    private final LinkedHashMap<String, Style> styles = new LinkedHashMap<>(256, .75f, true);
    private final TintView view = new TintView();
    private int nextSection, nextStyle=1;
    private int[][] resolved=new int[0][];
    final BlockOptics optics;
    private final OpticalPalette palette;
    private LevelChunk chunk;

    DistantModels(ClientLevel level, BlockOptics optics) {
        this.optics = optics;
        this.palette = optics.palette;
        biomes = level.registryAccess().lookupOrThrow(Registries.BIOME);
    }

    DistantChunk capture(LevelChunk chunk, DistantChunk.Capture task, long deadline) {
        this.chunk=chunk;
        try {
            return task.advance(chunk,this,deadline);
        } finally {
            this.chunk=null;
        }
    }

    int flags(BlockState state) {
        return shapes.computeIfAbsent(state, s -> classify(s) | (s.isSolidRender() ? OPAQUE : 0)
                | (s.is(Blocks.WATER) || s.is(Blocks.LAVA) ? FLUID : 0));
    }

    private static int classify(BlockState state) {
        int kind = BlockOptics.describe(state) >>> 24;
        if (kind == WATER || state.is(Blocks.LAVA)) {
            return (kind == WATER ? WATER : EMISSIVE) << 4
                    | Math.clamp(Math.round(state.getFluidState().getOwnHeight() * 9), 1, 9);
        }
        if (state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.POWDER_SNOW)) return SOLID << 4 | 9;
        if (state.getLightEmission() >= 8) return EMISSIVE << 4 | 9;
        if (kind == BlockOptics.AIR) return 0;
        if (state.is(Blocks.SNOW) || kind >= 8) kind = PARTIAL;
        if (kind == BlockOptics.THIN) return 0;
        int height = 9;
        if (kind == PARTIAL && !state.getBlock().hasDynamicShape()) {
            var shape = state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            if (!shape.isEmpty()) height = Math.clamp(Math.round(shape.max(Direction.Axis.Y) * 9), 1, 9);
        }
        return kind << 4 | height;
    }

    String surfaceName(BlockState state, int x, int y, int z) {
        // Sample the real 4x4x4 packet biome directly. ClientLevel's blend can probe unloaded neighbours.
        Biome biome = chunk.getNoiseBiome(x >> 2, y >> 2, z >> 2).value();
        long code = DistantStore.key(Block.getId(state), biomes.getId(biome));
        String key = names.getAndMoveToLast(code);
        if (key != null) return key;
        key = BlockStateParser.serialize(state) + " " + biomes.getKey(biome);
        if (names.size() >= 8192) names.removeFirst();
        names.put(code, key);
        return key;
    }

    void discard() { nextStyle=1; nextSection=0; }

    // The persistent states include biomes, never baked atlas addresses.
    // Resolve the section palette once for all levels of its tree.
    int[][] color(DistantChunk snapshot,int cx,int cz,long deadline) {
        if (resolved.length<snapshot.sections.length) resolved=new int[snapshot.sections.length][];
        for (; nextSection<snapshot.sections.length; nextSection++) {
            var section=snapshot.sections[nextSection];
            if (section==null) continue;
            int[] entries=resolved[nextSection];
            if (entries==null || entries.length<section.names.length)
                entries=resolved[nextSection]=new int[section.names.length];
            while (nextStyle<section.names.length) {
                int i=nextStyle++;
                String name=section.names[i];
                Style style=styles.get(name);
                if (style==null) style=remember(name,resolve(name));
                int y=(snapshot.minSection+nextSection)*16+8;
                int rgb=style.fixed>=0 ? style.fixed : rgb565(style,cx*16+8,y,cz*16+8);
                entries[i]=rgb | style.slot<<16;
                if (System.nanoTime()>=deadline) return null;
            }
            nextStyle=1;
        }
        discard();
        return resolved;
    }

    record Material(BlockState state, Biome biome) {}

    private Style resolve(String name) {
        var m = parse(name);
        return m == null ? MISSING : bake(m.state(),m.biome());
    }

    Material parse(String name) {
        int split = name.lastIndexOf(' ');
        if (split < 1) return null;
        try {
            var id = Identifier.tryParse(name.substring(split + 1));
            var biome = id == null ? null : biomes.getValue(id);
            if (biome == null) return null;
            var block = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, name.substring(0, split), false);
            return new Material(block.blockState(),biome);
        } catch (CommandSyntaxException missingState) {
            return null;
        }
    }

    private Style remember(String name, Style style) {
        if (styles.size() >= 8192) styles.pollFirstEntry();
        styles.put(name, style);
        return style;
    }

    private Style bake(BlockState state, Biome biome) {
        var client = Minecraft.getInstance();
        var model = palette.models.get(state);
        var sprite = model.particleMaterial().sprite();
        BlockTintSource tint = null;
        if (state.is(Blocks.WATER) || state.is(Blocks.LAVA)) {
            sprite = client.getModelManager().getFluidStateModelSet().get(state.getFluidState()).stillMaterial().sprite();
        } else {
            var parts = new ArrayList<BlockStateModelPart>();
            model.collectParts(RandomSource.create(0), parts);
            BakedQuad best = null;
            float bestArea = 0;
            for (var part : parts) {
                for (int pass = 0; pass < 2; pass++) {
                    for (var face : part.getQuads(pass == 0 ? Direction.UP : null)) {
                        if (face.direction() != Direction.UP) continue;
                        float area = face.position0().distanceSquared(face.position1())
                                * face.position0().distanceSquared(face.position3());
                        if (area > bestArea) {
                            best = face;
                            bestArea = area;
                        }
                    }
                }
            }
            if (best != null) {
                sprite = best.materialInfo().sprite();
                if (best.materialInfo().isTinted()) tint = client.getBlockColors().getTintSource(state, best.materialInfo().tintIndex());
            }
        }
        int slot = optics.distantSlot(state);
        Style style = new Style(-1, slot, palette.averageFor(sprite), state, biome, tint);
        // Vanilla foliage, water and ordinary grass are constant within one biome.
        // Preserve the position-dependent swamp grass noise and arbitrary custom tint sources.
        if (tint == null || state.getBlock() instanceof LeavesBlock
                || (state.is(Blocks.GRASS_BLOCK) && biome.getSpecialEffects().grassColorModifier()
                        != BiomeSpecialEffects.GrassColorModifier.SWAMP)) {
            style = Style.constant(rgb565(style, 0, 0, 0), slot);
        }
        return style;
    }

    int tint(Material material, int index, int x, int y, int z) {
        var source = Minecraft.getInstance().getBlockColors().getTintSource(material.state(),index);
        if (source == null) return 0xffffff;
        view.biome = material.biome();
        view.state = material.state();
        return source.colorInWorld(view.state,view,view.pos.set(x,y,z));
    }

    private int rgb565(Style s, int x, int y, int z) {
        int tint = 0xffffff;
        if (s.state.is(Blocks.WATER)) {
            tint = s.biome.getWaterColor();
        } else if (s.tint != null) {
            view.biome = s.biome;
            view.state = s.state;
            tint = s.tint.colorInWorld(s.state, view, view.pos.set(x, y, z));
        }
        int r = (s.abgr & 255) * (tint >> 16 & 255) / 255;
        int g = (s.abgr >> 8 & 255) * (tint >> 8 & 255) / 255;
        int b = (s.abgr >> 16 & 255) * (tint & 255) / 255;
        return (r >> 3) << 11 | (g >> 2) << 5 | (b >> 3);
    }

    /** Tint sources can evaluate position-dependent grass or foliage without a live level. */
    private static final class TintView implements BlockAndTintGetter {
        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        private BlockState state;
        private Biome biome;

        public int getBlockTint(BlockPos p, ColorResolver color) { return color.getColor(biome, p.getX(), p.getZ()); }
        public BlockState getBlockState(BlockPos p) { return p.equals(pos) ? state : Blocks.AIR.defaultBlockState(); }
        public FluidState getFluidState(BlockPos p) { return getBlockState(p).getFluidState(); }
        public CardinalLighting cardinalLighting() { return CardinalLighting.DEFAULT; }
        public LevelLightEngine getLightEngine() { return LevelLightEngine.EMPTY; }
        public BlockEntity getBlockEntity(BlockPos p) { return null; }
        public int getHeight() { return 4096; }
        public int getMinY() { return -2048; }
    }
}
