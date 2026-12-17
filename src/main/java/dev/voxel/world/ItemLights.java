package dev.voxel.world;

import com.google.gson.JsonParser;
import dev.voxel.KavoraVoxel;
import net.minecraft.client.Minecraft;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

import java.io.IOException;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

/** Resolved alongside the block palette, so resource reloads replace both. */
final class ItemLights {
    record Source(int color, int level, float radius, float power) {}
    private static final Source DARK = new Source(0, 0, 0, 0);
    private final Map<Identifier, Source> definitions = new HashMap<>();
    private final IdentityHashMap<BlockState, Source> blocks = new IdentityHashMap<>();
    final BlockOptics optics;

    ItemLights(BlockOptics optics) {
        this.optics = optics;
        var path = Identifier.fromNamespaceAndPath(KavoraVoxel.ID, "held_lights.json");
        for (var pack : Minecraft.getInstance().getResourceManager().getResourceStack(path)) {
            try (var reader = pack.openAsReader()) {
                for (var entry : JsonParser.parseReader(reader).getAsJsonObject().entrySet()) {
                    try {
                        var obj = entry.getValue().getAsJsonObject();
                        int level = obj.get("level").getAsInt();
                        String color = level == 0 ? "000000" : obj.get("color").getAsString();
                        if (!color.matches("#?[0-9a-fA-F]{6}")) throw new IllegalArgumentException("Expected RRGGBB");
                        int rgb = Integer.parseInt(color.substring(color.length()-6), 16);
                        float radius = obj.has("radius") ? obj.get("radius").getAsFloat() : .08f;
                        if (level < 0 || level > 15 || !(radius > 0 && Float.isFinite(radius)))
                            throw new IllegalArgumentException("Invalid light parameters");
                        definitions.put(Identifier.parse(entry.getKey()), new Source(Integer.reverseBytes(rgb) >>> 8, level, radius, 1));
                    } catch (RuntimeException e) {
                        KavoraVoxel.LOG.warn("Bad held light for {}", entry.getKey(), e);
                    }
                }
            } catch (IOException | RuntimeException e) {
                KavoraVoxel.LOG.warn("Failed to load {}", path, e);
            }
        }
    }

    Source source(ItemStack stack) {
        if (stack.isEmpty()) return null;
        Source light = definitions.get(BuiltInRegistries.ITEM.getKey(stack.getItem()));
        if (light == null && stack.getItem() instanceof BlockItem item) {
            var state = item.getBlock().defaultBlockState();
            var properties = stack.get(DataComponents.BLOCK_STATE);
            if (properties != null) state = properties.apply(state);
            light = blocks.computeIfAbsent(state, this::resolve);
        }
        return light != null && light.level > 0 ? light : null;
    }

    private Source resolve(BlockState state) {
        int level = optics.emission(state);
        if (level == 0) return DARK;
        int material = optics.material(state);
        int tint = optics.palette.color(material);
        float radius = switch (material >>> 24) {
            case BlockOptics.SOLID -> .23f;
            case BlockOptics.THIN -> .083f;
            default -> .12f;
        };
        return new Source(tint, level, radius, optics.palette.power(material));
    }
}
