package dev.voxel.shader.pack;

import com.google.gson.JsonParser;
import dev.voxel.settings.ConfigFile;
import dev.voxel.vk.Expressions;
import dev.voxel.vk.PackSpec;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.util.*;

import static dev.voxel.KavoraVoxel.LOG;

/** Options, presets, translations and previews are scoped to one installed pack. */
final class PackControls {
    final PackSpec spec;
    final Map<String,ShaderOption> options=new LinkedHashMap<>();
    final Set<String> pages=new LinkedHashSet<>();
    final Expressions values=new Expressions();
    final ConfigFile<ShaderOption> file;
    ShaderSettings saved,current;
    private final Map<String,String> language=new HashMap<>();
    private String locale;

    PackControls(PackSpec spec) {
        this.spec=spec;
        for(var o:spec.controls.options) values.declare(o.key());
        for(var o:spec.controls.options) {
            if(o.initial()<o.min() || o.initial()>o.max() || o.min()>=o.max() || o.step()<=0 || o.page()==null)
                throw new IllegalArgumentException("Invalid option " + o.key());
            options.put(o.key(),new ShaderOption(this,o,options.size()));
            pages.add(o.page());
        }
        for (var p:spec.controls.presets) for (var e:p.values().entrySet()) {
            var o=options.get(e.getKey());
            if (o==null || e.getValue()<o.min || e.getValue()>o.max) throw new IllegalArgumentException("Invalid preset " + p.name());
        }
        file=new ConfigFile<>("kavora-shaders/"+spec.id+".json",options.values().toArray(ShaderOption[]::new));
        saved=current=new ShaderSettings(this,file.load());
    }

    private void load(String code) {
        String path="lang/"+code+".json";
        if (!Files.isRegularFile(spec.root.resolve(path))) return;
        try(var reader=Files.newBufferedReader(spec.file(path))) {
            JsonParser.parseReader(reader).getAsJsonObject().entrySet().forEach(e->language.put(e.getKey(),e.getValue().getAsString()));
        } catch(IOException | RuntimeException e) {
            LOG.warn("Cannot read translations from {}",path,e);
        }
    }
    Component text(String key,String fallback) {
        String code=Minecraft.getInstance().getLanguageManager().getSelected();
        if (!code.equals(locale)) {
            locale=code;
            language.clear();
            load("en_us");
            if (!code.equals("en_us")) load(code);
        }
        return Component.literal(language.getOrDefault(key,fallback));
    }

    Component preset(ShaderSettings draft) {
        for(var p:spec.controls.presets)
            if (p.values().entrySet().stream().allMatch(e -> draft.get(options.get(e.getKey()))==e.getValue()))
                return text(p.name(),p.name());
        return Component.translatable("kv.custom");
    }
    void preview(ShaderSettings next) {
        current=next;
        for (var o:options.values()) values.set(o.key,next.get(o));
    }

    /** Deferred values only enter the frame after Apply, never during a drag. */
    boolean bind(Expressions vars) {
        boolean invalidate=false;
        for(var o:options.values()) {
            int next=(o.spec.deferred()?saved:current).get(o);
            if (next!=vars.get(o.key) && !o.spec.preserveHistory()) invalidate=true;
            vars.set(o.key,next);
        }
        return invalidate;
    }
}
