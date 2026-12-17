package dev.voxel.shader.pack;

import com.mojang.blaze3d.Blaze3D;
import com.mojang.blaze3d.platform.InputConstants;
import dev.voxel.KavoraVoxel;
import dev.voxel.ShaderLoadingScreen;
import dev.voxel.settings.ShaderMenuButton;
import dev.voxel.settings.VideoOption;
import dev.voxel.settings.VideoSettings;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

import static dev.voxel.KavoraVoxel.LOG;

/** Selection is a draft. Only a successfully prepared replacement can change the live renderer. */
final class PackScreen extends Screen {
    private enum After { STAY, OPTIONS, EXIT }

    private final Screen parent;
    final PackRenderer renderer;
    private final PackCatalog catalog;
    private List<PackLibrary.Entry> entries;
    private String selected;
    private boolean enabled, installing, hidden;
    private Component notice;
    private boolean error;
    private MenuGrid grid;
    private Double scroll;
    private ShaderMenuButton apply, settings;
    ShaderSettings draft;

    PackScreen(Screen parent,PackRenderer renderer) {
        super(Component.translatable("kv.packs"));
        this.parent=parent;
        this.renderer=renderer;
        catalog=renderer.catalog;
        selected=catalog.selected;
        enabled=VideoSettings.current().on(VideoOption.ENABLED);
        draft=catalog.controls==null?null:catalog.controls.saved;
        entries=PackLibrary.scan();
    }

    @Override protected void init() {
        int x=width/2, w=Math.min(152,(width-16)/2);
        if (minecraft.level!=null) {
            button(width-72,6,66,Component.translatable(hidden?"kv.show":"kv.preview"),this::hideUi);
            if (hidden) return;
        }
        var toggle=button(x-w-2,27,w,Component.translatable("kv.packs.enabled",
                Component.translatable(enabled?"options.on":"options.off")),()->{
            enabled=!enabled;
            update();
        });
        toggle.active=!installing;
        button(x+2,27,w,Component.translatable("kv.packs.refresh"),()->{
            entries=PackLibrary.scan();
            notice=null;
            scroll=null;
            rebuildWidgets();
        }).active=!installing;
        grid=addRenderableWidget(new MenuGrid(minecraft,width,49,height-71,1));
        for (var entry:entries) {
            var name=Component.literal((entry.file().equals(selected)?"✓  ":"")+entry.file());
            if (entry.file().equals(catalog.selected) && renderer.installed()) name.withColor(0x88e4cb);
            var row=new ShaderMenuButton(0,0,1,name,false,()->{
                selected=entry.file();
                enabled=true;
                update();
            });
            row.active=!installing;
            row.setTooltip(Tooltip.create(Component.literal(entry.name()+"\n"+entry.file())));
            grid.addCell(row);
            if (scroll==null && entry.file().equals(selected)) grid.revealLast();
        }
        if (scroll!=null) grid.setScrollAmount(scroll);
        button(x-w-2,height-53,w,Component.translatable("kv.packs.folder"),
                ()->CompletableFuture.runAsync(()->Blaze3D.openPath(PackLibrary.DIRECTORY)));
        settings=addRenderableWidget(new ShaderMenuButton(x+2,height-53,w,Component.translatable("kv.effects"),
                true,()->commit(After.OPTIONS)));
        w=Math.min(100,(width-16)/3);
        button(x-w/2-w-4,height-28,w,CommonComponents.GUI_CANCEL,this::exit);
        apply=button(x-w/2,height-28,w,Component.translatable("kv.apply"),()->commit(After.STAY));
        button(x-w/2+w+4,height-28,w,CommonComponents.GUI_DONE,this::onClose).active=!installing;
        boolean available=entries.stream().anyMatch(e->e.file().equals(selected));
        apply.active=!installing && dirty() && (!enabled || available);
        settings.active=!installing && enabled && available && (replacement() || draft!=null && !draft.owner.options.isEmpty());
    }

    private ShaderMenuButton button(int x,int y,int w,Component label,Runnable run) {
        return addRenderableWidget(new ShaderMenuButton(x,y,w,label,false,run));
    }

    private void hideUi() { hidden=!hidden; rebuildWidgets(); }

    private void update() {
        notice=null;
        scroll=grid.scrollAmount();
        rebuildWidgets();
    }

    private boolean replacement() {
        return !Objects.equals(selected,catalog.selected) || enabled && (!renderer.installed() || !VideoSettings.current().on(VideoOption.ENABLED));
    }

    private boolean dirty() {
        return !Objects.equals(selected,catalog.selected) || enabled!=VideoSettings.current().on(VideoOption.ENABLED)
                || draft!=null && !draft.same(draft.owner.saved);
    }

    private void commit(After after) {
        if (installing) return;
        if (enabled && selected==null) {
            if (after==After.EXIT) exit();
            return;
        }
        if (!replacement()) {
            if (draft!=null && !draft.save()) { fail("kv.error"); return; }
            if (dirty() && !VideoSettings.current().select(selected,enabled).save()) { fail("kv.error"); return; }
            finish(after);
            return;
        }
        var candidate=new PackRenderer(selected);
        if (!candidate.installed()) {
            candidate.close();
            fail("kv.packs.invalid");
            return;
        }
        Runnable publish=()->{
            if (!VideoSettings.current().select(selected,enabled).save()) {
                candidate.close();
                fail("kv.error");
                return;
            }
            KavoraVoxel.SHADERS.replace(candidate);
            if (after==After.EXIT) exit();
            else new PackScreen(parent,candidate).finish(after);
        };
        if (enabled) ShaderLoadingScreen.prepareReplacement(this,candidate,publish);
        else publish.run();
    }

    private void finish(After after) {
        if (after==After.EXIT) { exit(); return; }
        var client=net.minecraft.client.Minecraft.getInstance();
        if (after==After.OPTIONS && draft!=null && !draft.owner.options.isEmpty())
            client.gui.setScreen(new SettingsScreen(this,draft.owner));
        else {
            if (after==After.OPTIONS) fail("kv.packs.noOptions");
            if (client.gui.screen()!=this) client.gui.setScreen(this);
            else update();
        }
    }

    private void fail(String key) { notice=Component.translatable(key); error=true; }

    @Override public void onFilesDrop(List<Path> paths) {
        if (installing || paths.isEmpty()) return;
        installing=true;
        notice=Component.translatable("kv.packs.installing");
        error=false;
        rebuildWidgets();
        var client=minecraft;
        var sources=List.copyOf(paths);
        CompletableFuture.runAsync(()->{
            int count=0, duplicates=0;
            String last=null;
            for (var path:sources) {
                try { last=PackLibrary.install(path); count++; }
                catch (FileAlreadyExistsException e) { duplicates++; }
                catch (IOException | RuntimeException e) { LOG.warn("Cannot install {}: {}",path,e.getMessage()); }
            }
            var refreshed=PackLibrary.scan();
            int added=count, skipped=duplicates;
            String file=last;
            client.execute(()->{
                installing=false;
                if (client.gui.screen()!=this) return;
                entries=refreshed;
                if (added==1) { selected=file; enabled=true; }
                error=added!=sources.size();
                notice=Component.translatable("kv.packs.installed",added,skipped,sources.size()-added-skipped);
                scroll=null;
                rebuildWidgets();
            });
        });
    }

    void exit() { net.minecraft.client.Minecraft.getInstance().gui.setScreen(parent); }
    @Override public void onClose() { if (hidden) hideUi(); else commit(After.EXIT); }
    @Override public boolean isPauseScreen() { return false; }

    @Override public boolean keyPressed(KeyEvent event) {
        if (event.key()==InputConstants.KEY_F1 && minecraft.level!=null) { hideUi(); return true; }
        if (!hidden && event.isCycleFocus() && settings.active) { commit(After.OPTIONS); return true; }
        return super.keyPressed(event);
    }

    @Override public void extractBackground(GuiGraphicsExtractor gui,int x,int y,float delta) {
        if (!hidden) {
            if (minecraft.level==null) extractMenuBackground(gui);
            else extractTransparentBackground(gui);
        }
    }

    @Override public void extractRenderState(GuiGraphicsExtractor gui,int mx,int my,float delta) {
        if (!hidden) {
            gui.centeredText(font,title,width/2,11,0xffffffff);
            Component status=notice!=null ? notice : Component.translatable(entries.isEmpty()?"kv.packs.empty":
                    dirty()?"kv.changed":"kv.packs.choose");
            gui.centeredText(font,status,width/2,height-66,notice!=null && error?0xffff9f8a:dirty()?0xffffc94a:0xffb4bdc6);
        }
        super.extractRenderState(gui,mx,my,delta);
    }
}
