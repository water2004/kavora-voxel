package dev.kavora.shaders.shader.pack;

import com.google.gson.JsonObject;
import dev.kavora.shaders.settings.ConfigFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;

import static dev.kavora.shaders.KavoraShaders.LOG;

/** An immutable draft. Loading and importing never publish or save a value. */
final class ShaderSettings {
    private static final String FORMAT = "kavora-settings/1";
    final PackControls owner;
    private final int[] values;

    private ShaderSettings(PackControls owner,int[] values) { this.owner=owner; this.values=values; }
    static ShaderSettings defaults(PackControls owner) {
        return new ShaderSettings(owner,owner.options.values().stream().mapToInt(o -> o.initial).toArray());
    }
    int get(ShaderOption option) { return values[option.index]; }
    boolean same(ShaderSettings other) { return Arrays.equals(values,other.values); }

    ShaderSettings with(ShaderOption option,int value) {
        if (get(option)==value || !option.spec.accepts(value)) return this;
        int[] next=values.clone();
        next[option.index]=value;
        return new ShaderSettings(owner,next);
    }

    ShaderSettings with(Map<String,Integer> changes) {
        var next=this;
        for(var e:changes.entrySet()) next=next.with(owner.options.get(e.getKey()),e.getValue());
        return next;
    }

    static ShaderSettings read(PackControls owner,Path path,boolean importing) throws IOException {
        if (!Files.isRegularFile(path) || !path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
            throw new IOException("Expected a Kavora settings JSON file");
        var json=ConfigFile.read(path);
        if (!json.has("format") || !json.has("pack") || !json.has("options") ||
                !FORMAT.equals(json.get("format").getAsString()) || !owner.spec.id.equals(json.get("pack").getAsString()))
            throw new IOException("Settings belong to another pack or format");
        var draft=defaults(owner);
        int recognized=0;
        for(var e:json.getAsJsonObject("options").entrySet()) {
            var o=owner.options.get(e.getKey());
            if (o==null) continue; // Removed in this version.
            var value=e.getValue().getAsJsonPrimitive();
            if (o.toggle() ? !value.isBoolean() : !value.isNumber()) throw new IOException("Invalid type for "+o.key);
            int n=o.toggle() ? (value.getAsBoolean()?1:0) : value.getAsBigDecimal().intValueExact();
            if (!o.spec.accepts(n)) {
                if (importing) throw new IOException("Value outside current range for "+o.key);
                continue;
            }
            draft.values[o.index]=n;
            recognized++;
        }
        if (importing && recognized==0 && !json.getAsJsonObject("options").isEmpty())
            throw new IOException("No matching options");
        return draft;
    }

    void write(Path path,boolean includeDefaults) throws IOException {
        var json=new JsonObject();
        json.addProperty("format",FORMAT);
        json.addProperty("pack",owner.spec.id);
        var options=new JsonObject();
        for (var o:owner.options.values()) {
            if (!includeDefaults && get(o)==o.initial) continue;
            if (o.toggle()) options.addProperty(o.key,get(o)!=0);
            else options.addProperty(o.key,get(o));
        }
        json.add("options",options);
        ConfigFile.write(path,json);
    }

    boolean save() {
        try {
            if (!same(owner.saved)) write(owner.settings,false);
            owner.saved=this;
            owner.preview(this);
            return true;
        } catch (IOException | RuntimeException e) {
            LOG.warn("Could not save {}",owner.settings,e);
            return false;
        }
    }
}
