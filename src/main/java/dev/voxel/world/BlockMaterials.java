package dev.voxel.world;

import dev.voxel.vk.PackSpec;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Match on first encounter of a baked state, never per cell or per frame.
 * Pack order is significant. Optional mod identifiers need not be installed. */
final class BlockMaterials {
    record Entry(int id, int tint, float power, float transmission) {}
    private static final Entry DEFAULT = new Entry(0,-1,1,1);
    private record Rule(Identifier block, TagKey<Block> tag, Map<String,String> state, Entry entry) {}
    private final List<Rule> rules = new ArrayList<>();

    BlockMaterials(PackSpec.BlockRule[] source) {
        for (var rule:source) {
            int tint = rule.emissionColor()==null ? -1 :
                    Integer.reverseBytes(Integer.parseInt(rule.emissionColor().substring(1),16))>>>8;
            var entry = new Entry(rule.id(),tint,rule.emissionPower()==null ? 1 : rule.emissionPower(),
                    rule.transmission()==null ? 1 : rule.transmission());
            for (String name:rule.blocks()) {
                boolean tag = name.startsWith("#");
                var id = Identifier.parse(tag ? name.substring(1) : name);
                rules.add(new Rule(tag ? null : id,tag ? TagKey.create(Registries.BLOCK,id) : null,rule.state(),entry));
            }
        }
    }

    Entry resolve(BlockState state) {
        if (rules.isEmpty()) return DEFAULT;
        var key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        for (Rule rule:rules) {
            if (rule.tag()!=null ? !state.is(rule.tag()) : !key.equals(rule.block())) continue;
            if (rule.state()!=null && !matches(state,rule.state())) continue;
            return rule.entry();
        }
        return DEFAULT;
    }

    private static boolean matches(BlockState state, Map<String,String> conditions) {
        for (var condition:conditions.entrySet()) {
            Property<?> property = state.getBlock().getStateDefinition().getProperty(condition.getKey());
            if (property==null || !value(state,property).equals(condition.getValue())) return false;
        }
        return true;
    }

    private static <T extends Comparable<T>> String value(BlockState state,Property<T> property) {
        return property.getName(state.getValue(property));
    }
}
