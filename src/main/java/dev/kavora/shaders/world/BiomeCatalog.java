package dev.kavora.shaders.world;

import dev.kavora.shaders.vk.PackSpec;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.nio.ByteBuffer;
import java.util.IdentityHashMap;

/** One registry index and one pack-defined value per Minecraft biome sample. */
public final class BiomeCatalog {
    static final int BYTES=64*8;
    private final IdentityHashMap<Holder<Biome>,Long> cache=new IdentityHashMap<>();
    private final PackSpec.BiomeRule[] rules;

    public BiomeCatalog(PackSpec.BiomeRule[] rules) { this.rules=rules; }

    public int sample(ClientLevel level,net.minecraft.core.BlockPos pos) {
        var biome=level.getBiome(pos);
        var key=level.registryAccess().lookupOrThrow(Registries.BIOME).getKey(biome.value());
        return value(biome,key);
    }

    private int value(Holder<Biome> biome,Identifier key) {
        for (var rule:rules) {
            if (rule.precipitation()!=null && rule.precipitation()!=biome.value().hasPrecipitation()) continue;
            if (rule.match().length==0) return rule.value();
            for (String name:rule.match()) {
                if (name.startsWith("#") ? biome.is(TagKey.create(Registries.BIOME,Identifier.parse(name.substring(1))))
                        : Identifier.parse(name).equals(key)) return rule.value();
            }
        }
        return 0;
    }

    void write(ClientLevel level,LevelChunkSection section,ByteBuffer out) {
        for (int i=0;i<64;i++) {
            if (section==null) {
                out.putInt(-1).putInt(0);
                continue;
            }
            var biome=section.getNoiseBiome(i&3,i>>4,i>>2&3);
            Long packed=cache.get(biome);
            if (packed==null) {
                var registry=level.registryAccess().lookupOrThrow(Registries.BIOME);
                int id=registry.getId(biome.value());
                int code=value(biome,registry.getKey(biome.value()));
                packed=Integer.toUnsignedLong(id)|((long)code<<32);
                cache.put(biome,packed);
            }
            out.putInt(packed.intValue()).putInt((int)(packed>>>32));
        }
    }
}
