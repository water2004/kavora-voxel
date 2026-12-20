package dev.voxel.render;

import com.google.gson.JsonParser;
import dev.voxel.vk.Expressions;
import dev.voxel.vk.RenderLayout;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static dev.voxel.KavoraVoxel.LOG;

/** Keeps preview values separate from the committed quality preset. */
final class QualityControls {
    final RenderLayout spec;
    final Map<String,ShaderOption> options=new LinkedHashMap<>();
    final Expressions values=new Expressions();
    final Path settings;
    ShaderSettings saved,current;
    private boolean previewDeferred;
    private final Map<String,String> language=new HashMap<>();
    private String locale;
    private Map<String,String> english;

    QualityControls(RenderLayout spec,Path settings) {
        this.spec=spec;
        this.settings=settings;
        for(var o:spec.controls.options) values.declare(o.key());
        for(var o:spec.controls.options)
            options.put(o.key(),new ShaderOption(this,o,options.size()));
        saved=ShaderSettings.defaults(this);
        preview(saved);
        reload();
    }

    void reload() {
        try {
            saved=Files.isRegularFile(settings) ? ShaderSettings.read(this,settings,false) : ShaderSettings.defaults(this);
            preview(saved);
        } catch (IOException | RuntimeException e) {
            LOG.warn("Cannot load {}, retaining active settings",settings,e);
        }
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
            english=Map.copyOf(language);
            if (!code.equals("en_us")) load(code);
        }
        return Component.literal(language.getOrDefault(key,fallback));
    }

    String searchNames(String key) {
        String local=text(key,key).getString();
        String fallback=english.getOrDefault(key,local);
        return local.equals(fallback) ? local : local+" "+fallback;
    }

    int presetIndex(ShaderSettings draft) {
        var presets=spec.controls.presets;
        for (int i=0;i<presets.length;i++) {
            var p=presets[i];
            if (p.values().entrySet().stream().allMatch(e -> draft.get(options.get(e.getKey()))==e.getValue()))
                return i;
        }
        return -1;
    }
    void preview(ShaderSettings next) { preview(next,false); }

    void preview(ShaderSettings next,boolean includeDeferred) {
        previewDeferred=includeDeferred;
        current=next;
        for (var o:options.values()) values.set(o.key,next.get(o));
    }

    /** Deferred values only enter the frame after Apply, never during a drag. */
    boolean bind(Expressions vars) {
        boolean invalidate=false;
        for(var o:options.values()) {
            int next=(o.spec.deferred() && !previewDeferred?saved:current).get(o);
            if (next!=vars.get(o.key) && !o.spec.preserveHistory()) invalidate=true;
            vars.set(o.key,next);
        }
        return invalidate;
    }
}
