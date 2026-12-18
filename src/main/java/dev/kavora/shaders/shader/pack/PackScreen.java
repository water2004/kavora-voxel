/*
 * SPDX-FileCopyrightText: Iris contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 * Adapted from ShaderPackSelectionList and ShaderPackScreen on 2026-12-17.
 * See META-INF/licenses/iris/NOTICE.txt.
 */
package dev.kavora.shaders.shader.pack;

import com.mojang.blaze3d.Blaze3D;
import com.mojang.blaze3d.platform.InputConstants;
import dev.kavora.shaders.KavoraShaders;
import dev.kavora.shaders.ShaderLoadingScreen;
import dev.kavora.shaders.settings.ShaderMenuButton;
import dev.kavora.shaders.settings.VideoOption;
import dev.kavora.shaders.settings.VideoSettings;
import dev.kavora.shaders.settings.iris.IrisWidgets;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.nio.file.FileSystems;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchService;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

import static dev.kavora.shaders.KavoraShaders.LOG;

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
    private ShaderMenuButton settings;
    private WatchService watcher;
    ShaderSettings draft;

    PackScreen(Screen parent,PackRenderer renderer) {
        super(Component.translatable("kv.packs"));
        this.parent=parent;
        this.renderer=renderer;
        catalog=renderer.catalog;
        selected=catalog.selected;
        enabled=VideoSettings.current().on(VideoOption.ENABLED);
        draft=catalog.controls==null?null:catalog.controls.saved;
    }

    @Override public void added() {
        super.added();
        try {
            watcher=FileSystems.getDefault().newWatchService();
            PackLibrary.DIRECTORY.register(watcher,StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_MODIFY,StandardWatchEventKinds.ENTRY_DELETE);
        } catch (IOException | UnsupportedOperationException e) {
            LOG.warn("Shader pack directory watching unavailable",e);
            stopWatching();
        }
        entries=PackLibrary.scan();
    }

    private void stopWatching() {
        if (watcher!=null) {
            try { watcher.close(); }
            catch (IOException e) { LOG.warn("Cannot close shader pack watcher",e); }
            watcher=null;
        }
    }

    @Override public void removed() {
        stopWatching();
        super.removed();
    }

    @Override public void tick() {
        if (watcher==null || installing || hidden) return;
        var key=watcher.poll();
        if (key==null) return;
        boolean changed=!key.pollEvents().isEmpty();
        if (!key.reset()) stopWatching();
        if (changed) {
            var scanned=PackLibrary.scan();
            if (!entries.equals(scanned)) {
                entries=scanned;
                scroll=grid.scrollAmount();
                rebuildWidgets();
            }
        }
    }

    @Override protected void init() {
        int x=width/2, w=Math.min(152,(width-16)/2);
        if (minecraft.level!=null) {
            addRenderableWidget(new ShaderMenuButton(width-25,4,Component.translatable(hidden?"kv.show":"kv.preview"),
                    hidden?IrisWidgets.Icon.SHOW:IrisWidgets.Icon.HIDE,this::hideUi));
            if (hidden) return;
        }
        int half=Math.min(154,(width-50)/2);
        boolean available=entries.stream().anyMatch(e->e.file().equals(selected));
        var toggle=button(x-half,25,half*2-24,Component.translatable("kv.packs.enabled",
                Component.translatable(enabled && available?"options.on":"options.off")),()->{
            enabled=!enabled;
            update();
        });
        toggle.active=!installing && available;
        addRenderableWidget(new ShaderMenuButton(x+half-20,25,Component.translatable("kv.packs.refresh"),IrisWidgets.Icon.REFRESH,()->{
            entries=PackLibrary.scan();
            notice=null;
            scroll=null;
            rebuildWidgets();
        })).active=!installing;
        grid=addRenderableWidget(new MenuGrid(minecraft,width,49,height-71,1,true));
        int focus=-1;
        for (var entry:entries) {
            var row=new PackRow(entry);
            row.active=!installing;
            grid.addCell(row);
            if (entry.file().equals(selected)) focus=grid.children().size()-1;
        }
        if (scroll!=null) grid.setScrollAmount(scroll);
        else if (focus>=0) grid.reveal(focus);
        button(x-w-2,height-53,w,Component.translatable("kv.packs.folder"),PackScreen::openFolder);
        settings=addRenderableWidget(new ShaderMenuButton(x+2,height-53,w,Component.translatable("kv.effects"),
                true,()->commit(After.OPTIONS)));
        w=Math.min(100,(width-16)/3);
        button(x-w/2-w-4,height-28,w,CommonComponents.GUI_CANCEL,this::exit);
        var apply=button(x-w/2,height-28,w,Component.translatable("kv.apply"),()->commit(After.STAY));
        button(x-w/2+w+4,height-28,w,CommonComponents.GUI_DONE,this::onClose).active=!installing;
        apply.active=!installing && dirty() && (!enabled || available);
        settings.active=!installing && enabled && available && (replacement() || draft!=null && !draft.owner.options.isEmpty());
    }

    private final class PackRow extends ShaderMenuButton {
        private final String file;

        PackRow(PackLibrary.Entry entry) {
            super(0,0,1,Component.literal(entry.file()),false,()->{
                selected=entry.file();
                enabled=true;
                update();
            });
            file=entry.file();
            setHeight(16);
            setTooltip(Tooltip.create(Component.literal(entry.name()+"\n"+file)));
            setTooltipDelay(java.time.Duration.ofMillis(700));
        }

        @Override protected void extractWidgetRenderState(GuiGraphicsExtractor gui,int mx,int my,float delta) {
            var font=Minecraft.getInstance().font;
            boolean hover=active && isHoveredOrFocused();
            if (hover) IrisWidgets.drawButton(gui,getX()-2,getY()-2,width+4,height+4,true,false);
            if (file.equals(selected)) gui.outline(getX()-2,getY()-2,width+4,height+4,0xfff1f1f1);
            String name=file;
            if (font.width(Component.literal(name).withStyle(ChatFormatting.BOLD))>width-3)
                name=font.plainSubstrByWidth(name,width-12)+"…";
            var text=Component.literal(name);
            if (hover) text.withStyle(ChatFormatting.BOLD);
            int color=enabled && renderer.installed() && file.equals(catalog.selected) ? 0xfffff263
                    : !enabled && !hover ? 0xffa2a2a2 : 0xffffffff;
            gui.centeredText(font,text,getX()+width/2,getY()+3,color);
        }
    }

    private ShaderMenuButton button(int x,int y,int w,Component label,Runnable run) {
        return addRenderableWidget(new ShaderMenuButton(x,y,w,label,false,run));
    }

    private void hideUi() { hidden=!hidden; rebuildWidgets(); }

    static void openFolder() { CompletableFuture.runAsync(()->Blaze3D.openPath(PackLibrary.DIRECTORY)); }

    private void update() {
        notice=null;
        error=false;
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
        if (enabled && entries.stream().noneMatch(e->e.file().equals(selected))) {
            if (dirty() && after!=After.EXIT) { fail("kv.packs.invalid"); return; }
            if (after==After.EXIT) exit();
            return;
        }
        if (!replacement()) {
            if (draft!=null && !draft.save()) { fail("kv.error"); return; }
            if (!VideoSettings.current().select(selected,enabled).save()) { fail("kv.error"); return; }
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
            KavoraShaders.SHADERS.replace(candidate);
            if (after==After.EXIT) exit();
            else new PackScreen(parent,candidate).finish(after);
        };
        if (enabled) ShaderLoadingScreen.prepareReplacement(this,candidate,publish);
        else publish.run();
    }

    private void finish(After after) {
        if (after==After.EXIT) { exit(); return; }
        var client=Minecraft.getInstance();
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
        if (installing || hidden || paths.isEmpty()) return;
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

    void exit() { Minecraft.getInstance().gui.setScreen(parent); }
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
