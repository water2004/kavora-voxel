package dev.voxel.terrain;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import java.util.HashMap;
import java.util.IdentityHashMap;

import static net.minecraft.world.level.block.Blocks.*;

/** A worker-local table. Keep state semantics for foliage, emitters, fluids and transmitting models. */
public final class Surface {
    // Preserve Sodium's low three bits in the compact material byte.
    private final IdentityHashMap<BlockState,Integer> bits = new IdentityHashMap<>();
    // Keys are identifiers only. A cached sprite would retain its atlas through a resource reload.
    private final HashMap<Identifier,Integer> sprites = new HashMap<>();

    public int bits(BlockState state) {
        Integer found = bits.get(state);
        if (found != null) return found;
        int packed = classify(state) << 3;
        bits.put(state,packed);
        return packed;
    }

    /** Used at Sodium BlockRenderer.bufferQuad's Material.bits call. Zero indicates no override. */
    public int quadBits(int fallback, TextureAtlasSprite sprite) {
        int base = fallback >>> 3;
        if (sprite == null || base == 2 || (base >= 4 && base <= 7) || base == 9 || base == 10 || base == 14 || base == 15) return fallback;
        Identifier id = sprite.contents().name();
        Integer found = sprites.get(id);
        if (found == null) {
            found = spriteCode(id) << 3;
            sprites.put(id,found);
        }
        return found == 0 ? fallback : found;
    }

    public static int classify(BlockState state) {
        Block b = state.getBlock();
        if (b == WATER) return 14;
        if (b == LAVA) return 15;
        if (b instanceof LeavesBlock) return 2;
        if (b == GRASS_BLOCK || b == PODZOL || b == MYCELIUM) return 3;
        if (b instanceof StainedGlassBlock || b instanceof StainedGlassPaneBlock || b == TINTED_GLASS) return 4;
        if (b == GLASS || b == GLASS_PANE) return 5;
        if (b instanceof IceBlock || b == PACKED_ICE || b == BLUE_ICE) return 6;
        if (b == SNOW || b == SNOW_BLOCK || b == POWDER_SNOW) return 7;
        if (b == SAND || b == RED_SAND) return 8;
        if (state.getLightEmission() > 0) return 9;
        if (b instanceof VegetationBlock || b instanceof VineBlock || b instanceof GrowingPlantBlock) return 10;
        Identifier key = BuiltInRegistries.BLOCK.getKey(b);
        int code = key.getNamespace().equals("minecraft") ? pathCode(key.getPath()) : 0;
        return code == 0 ? 1 : code;
    }

    // Only the named faces glow. End grain and stripped stems stay dark.
    // Match the live resource by name so atlas reloads and rotation are harmless.
    public static int glowFamily(Identifier id) {
        if (!id.getNamespace().equals("minecraft")) return 0;
        return switch (id.getPath()) {
            case "block/crimson_stem" -> 1;
            case "block/warped_stem" -> 2;
            case "block/chorus_plant", "block/chorus_flower" -> 3;
            default -> 0;
        };
    }

    static int spriteCode(Identifier id) {
        if (!id.getNamespace().equals("minecraft") || !id.getPath().startsWith("block/")) return 0;
        // Two tags available on solid terrain. Only the translucent
        // attachment uses 14 for water. Actors have a separate alpha tag.
        int family = glowFamily(id);
        if (family != 0) return family == 3 ? 14 : 16;
        return pathCode(id.getPath().substring(6));
    }

    // Physical classes 1..15 preserve the original IDs. 0 is untagged, 16 belongs to actors.
    static int pathCode(String path) {
        if (path.endsWith("_ore") || path.startsWith("raw_")) return 1;
        if (path.startsWith("waxed_")) path = path.substring(6);
        if ((path.contains("copper") && !path.contains("torch") && !path.contains("lantern"))
                || path.endsWith("lightning_rod") || path.equals("lightning_rod_on")) {
            if (path.startsWith("oxidized_") || path.startsWith("weathered_")) return 23;
            if (path.startsWith("exposed_")) return 22;
            return 21;
        }
        if (path.startsWith("iron_") || path.endsWith("anvil") || path.endsWith("anvil_top") || path.equals("stonecutter_saw")
                || path.equals("heavy_core") || path.equals("heavy_weighted_pressure_plate")) return 12;
        if (path.equals("gold_block") || path.equals("light_weighted_pressure_plate")) return 20;
        if (path.equals("netherite_block")) return 29;
        if (path.contains("sandstone")) return 31;
        if (path.startsWith("suspicious_") || path.endsWith("_concrete_powder")
                || path.equals("gravel") || path.equals("sand") || path.equals("red_sand")) return 8;
        if (path.endsWith("_dirt") || path.startsWith("dirt") || path.equals("mud")
                || path.equals("clay") || path.equals("soul_soil") || path.equals("farmland")
                || path.equals("farmland_moist") || path.equals("soul_sand")) return 17;
        if (path.endsWith("_wool") || (path.endsWith("_carpet") && !path.contains("moss"))) return 18;
        if (path.endsWith("_log") || path.endsWith("crimson_stem") || path.endsWith("warped_stem") || path.endsWith("_wood")
                || path.endsWith("_hyphae")) return path.startsWith("stripped_") ? 13 : 19;
        if (path.equals("nether_brick_fence")) return 27;
        if (path.endsWith("_log_top") || path.endsWith("crimson_stem_top") || path.endsWith("warped_stem_top") || path.endsWith("_planks")
                || path.endsWith("_shelf") || path.endsWith("_fence") || path.endsWith("_fence_gate")
                || path.endsWith("_door_top") || path.endsWith("_door_bottom") || path.endsWith("_trapdoor")
                || path.startsWith("bamboo_block") || path.startsWith("stripped_bamboo_block")
                || path.equals("bamboo_mosaic") || path.equals("ladder") || path.startsWith("barrel_")) return 13;
        if (path.startsWith("quartz_") || path.startsWith("smooth_quartz") || path.startsWith("chiseled_quartz")) return 11;
        if (path.contains("glazed_terracotta")) return 25;
        if (path.endsWith("terracotta") || path.endsWith("bricks") || path.equals("packed_mud")) return 27;
        if (path.endsWith("_concrete")) return 28;
        if (path.startsWith("honey_block") || path.equals("slime_block")) return 30;
        if (path.equals("obsidian")) return 26;
        if (path.startsWith("polished_") || path.startsWith("smooth_stone")) return 11;
        if (path.equals("diamond_block") || path.equals("emerald_block") || path.equals("amethyst_block")
                || path.equals("budding_amethyst") || path.equals("lapis_block")) return 24;
        return 0;
    }
}
