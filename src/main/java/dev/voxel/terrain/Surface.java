package dev.voxel.terrain;

import dev.voxel.vk.SceneSpec;
import dev.voxel.vk.SceneSpec.Rule;
import java.util.HashMap;
import java.util.IdentityHashMap;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;

/** Per-worker caches of block and sprite classifications shared by raster and world geometry. */
public final class Surface {
    private static final SceneSpec.Surfaces EMPTY = new SceneSpec.Surfaces();
    private static volatile SceneSpec.Surfaces current = EMPTY;
    private SceneSpec.Surfaces rules;
    private final IdentityHashMap<BlockState,Integer> bits = new IdentityHashMap<>();
    private final HashMap<Identifier,Integer> sprites = new HashMap<>();

    static void install(SceneSpec.Surfaces tags) { current = tags==null ? EMPTY : tags; }

    public int bits(BlockState state) {
        if (rules!=current) {
            rules=current;
            bits.clear();
            sprites.clear();
        }
        Integer found=bits.get(state);
        if (found!=null) return found;
        var id=BuiltInRegistries.BLOCK.getKey(state.getBlock());
        Rule rule=find(rules.blocks,id,id.getPath(),state);
        if (rule==null) rule=find(rules.materials,id,id.getPath(),null);
        int value=(rule==null || rule.value()==0 ? rules.defaultValue : rule.value())<<3;
        bits.put(state,value);
        return value;
    }

    public int quadBits(int fallback, TextureAtlasSprite sprite) {
        if (sprite==null || rules==null) return fallback;
        return surfaceTag(fallback>>>3,spriteData(sprite.contents().name()))<<3;
    }

    /** Low five bits match the terrain vertex. The upper bits identify luminous texels. */
    public int faceData(BlockState state, TextureAtlasSprite sprite) {
        int fallback=bits(state)>>>3;
        int data=spriteData(sprite.contents().name());
        return (data&~31) | surfaceTag(fallback,data);
    }

    private int surfaceTag(int fallback,int data) {
        for (int kept:rules.keepBlock) if (kept==fallback) return fallback;
        int tag=data&31;
        return tag==0 ? fallback : tag;
    }

    private int spriteData(Identifier id) {
        Integer found=sprites.get(id);
        if (found==null) {
            Rule rule=spriteRule(rules,id);
            found=rule==null ? 0 : (rule.group()<<5) | rule.value();
            sprites.put(id,found);
        }
        return found;
    }

    private static Rule spriteRule(SceneSpec.Surfaces rules,Identifier id) {
        if (!id.getPath().startsWith("block/")) return null;
        String name=id.getPath().substring(6);
        Rule rule=find(rules.sprites,id,name,null);
        return rule!=null ? rule : find(rules.materials,id,name,null);
    }

    private static Rule find(Rule[] table,Identifier id,String path,BlockState state) {
        for (var rule:table) for (String key:rule.select()) {
            if (key.charAt(0)=='@') {
                if (trait(state,key)) return rule;
                continue;
            }
            int ns=key.indexOf(':');
            if (ns<0 ? !id.getNamespace().equals("minecraft") :
                id.getNamespace().length()!=ns || !key.startsWith(id.getNamespace())) continue;
            if (matches(key,ns+1,path)) return rule;
        }
        return null;
    }

    private static boolean trait(BlockState state,String key) {
        Block b=state.getBlock();
        return switch(key) {
            case "@leaves" -> b instanceof LeavesBlock;
            case "@emitting" -> state.getLightEmission()>0;
            case "@stained_glass" -> b instanceof StainedGlassBlock || b instanceof StainedGlassPaneBlock;
            case "@ice" -> b instanceof IceBlock;
            case "@plant" -> b instanceof VegetationBlock || b instanceof VineBlock || b instanceof GrowingPlantBlock;
            default -> false;
        };
    }

    private static boolean matches(String key,int i,String path) {
        int j=0, star=-1, mark=0;
        while (j<path.length()) {
            if (i<key.length() && key.charAt(i)=='*') { star=++i; mark=j; }
            else if (i<key.length() && key.charAt(i)==path.charAt(j)) { i++; j++; }
            else if (star>=0) { i=star; j=++mark; }
            else return false;
        }
        while (i<key.length() && key.charAt(i)=='*') i++;
        return i==key.length();
    }
}
