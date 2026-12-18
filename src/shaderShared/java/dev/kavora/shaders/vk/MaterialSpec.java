package dev.kavora.shaders.vk;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;

/** A matched rule is a row, even if several rules share a public material ID.
 * Optional face overrides use Minecraft Direction.get3DDataValue order. */
public final class MaterialSpec {
    private static final List<String> FACES=List.of("down","up","north","south","west","east");
    Map<String,Float> defaults=Map.of();
    public Rule[] rules={};
    private transient boolean perFace;

    public record Rule(String[] blocks, Map<String,String> state, int id, String emissionColor,
                       Float emissionPower, Map<String,Float> attributes,
                       Map<String,Map<String,Float>> faces) {
        private void validate() throws IOException {
            if (blocks==null || blocks.length==0 || id<0
                    || emissionPower!=null && !(Float.isFinite(emissionPower) && emissionPower>=0)
                    || emissionColor!=null && !emissionColor.matches("#[a-fA-F0-9]{6}"))
                throw new IOException("Invalid material for block group " + id);
            for (String name:blocks) if (name==null || !name.matches("#?([a-z0-9_.-]+:)?[a-z0-9_./-]+"))
                throw new IOException("Invalid block selector " + name);
            if (state!=null && state.containsValue(null)) throw new IOException("Missing state value in group " + id);
        }
    }

    void validate() throws IOException {
        for (String key:defaults.keySet()) if (!key.matches("[a-z][a-zA-Z0-9]*"))
            throw new IOException("Invalid material attribute "+key);
        check(defaults);
        for (var rule:rules) {
            rule.validate();
            check(rule.attributes);
            if (rule.faces==null || rule.faces.isEmpty()) continue;
            perFace=true;
            for (var entry:rule.faces.entrySet()) {
                if (!FACES.contains(entry.getKey()) || entry.getValue()==null)
                    throw new IOException("Invalid face override "+entry.getKey());
                check(entry.getValue());
            }
        }
    }

    private void check(Map<String,Float> values) throws IOException {
        if (values==null) return;
        for (var e:values.entrySet())
            if (!defaults.containsKey(e.getKey()) || e.getValue()==null || !Float.isFinite(e.getValue()))
                throw new IOException("Undeclared or invalid material attribute "+e.getKey());
    }

    int stride() { return Math.multiplyExact(defaults.size(),perFace?7:1); }

    // Keep the following runtime array aligned to std430 uvec4.
    int attributeWords() {
        return Math.addExact(Math.multiplyExact(stride(),rules.length+1),3)&~3;
    }

    /** No extra storage for packs without attributes. Row zero describes unmatched states. */
    public ByteBuffer table() {
        int bytes=Math.multiplyExact(4,attributeWords());
        var data=ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
        if (bytes==0) return data;
        for (int index=0;index<=rules.length;index++) {
            var rule=index==0 ? null : rules[index-1];
            var values=rule==null || rule.attributes==null ? Map.<String,Float>of() : rule.attributes;
            var faces=rule==null || rule.faces==null ? Map.<String,Map<String,Float>>of() : rule.faces;
            for (int face=-1;face<(perFace?6:0);face++) {
                var overrides=face<0 ? Map.<String,Float>of() : faces.getOrDefault(FACES.get(face),Map.of());
                defaults.forEach((key,value) -> data.putFloat(overrides.getOrDefault(key,values.getOrDefault(key,value))));
            }
        }
        return data.rewind();
    }
}
