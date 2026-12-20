/*
 * SPDX-FileCopyrightText: Iris contributors
 * SPDX-FileCopyrightText: Modifications Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES.
 * SPDX-License-Identifier: LGPL-3.0-only
 * Adapted from Kavora's Iris UI for Kavora Voxel on 2026-12-15.
 * See META-INF/licenses/iris/NOTICE.txt.
 */
package dev.voxel.render;

import com.mojang.blaze3d.platform.InputConstants;
import dev.voxel.settings.ShaderMenuButton;
import dev.voxel.settings.iris.IrisWidgets;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.CompletionException;

import static dev.voxel.KavoraVoxel.LOG;

/** Keep a single draft across all quality pages and the live preview. */
final class SettingsScreen extends Screen {
    private final QualityControls model;
    private final Screen parent;
    private final VoxelRenderer renderer;
    private ShaderSettings draft;
    private final List<ShaderOptionWidget> controls=new ArrayList<>();
    private final ArrayDeque<Location> history=new ArrayDeque<>();
    private record Location(String page,double scroll) {}
    private String page="root";
    private double scroll;
    private MenuGrid grid;
    private record Result(ShaderOption option,String path,String terms) {}
    private final List<Result> index=new ArrayList<>();
    private final Map<String,String> paths=new LinkedHashMap<>();
    private String[] words={};
    private boolean refilter;
    private boolean searching,modifiedOnly;
    private String query="";
    private EditBox searchBox;
    private ShaderOption editing;
    private EditBox entry;
    private ShaderMenuButton apply,reset;
    private boolean hidden,dialog,error;
    private int presetIndex;
    private Component presetName;
    private String status;

    SettingsScreen(Screen parent,VoxelRenderer renderer,QualityControls model) {
        super(Component.literal(model.spec.name));
        this.parent=parent;
        this.renderer=renderer;
        this.draft=model.saved;
        this.model=model;
        indexPage(page,"","");
        model.preview(draft);
    }

    boolean supports(String capability) { return renderer.supports(capability); }

    private ShaderMenuButton button(int x,int y,int w,Component label,Runnable action) {
        return addRenderableWidget(new ShaderMenuButton(x,y,w,label,false,action));
    }

    @Override protected void init() {
        controls.clear();
        int center=width/2, span=Math.min(400,width-24);
        int left=center-span/2, right=left+span;
        if (editing!=null) { buildEditor(); return; }
        if (minecraft.level!=null) {
            addRenderableWidget(new ShaderMenuButton(width-25,4,Component.translatable(hidden?"kv.show":"kv.preview"),
                    hidden?IrisWidgets.Icon.SHOW:IrisWidgets.Icon.HIDE,this::hideUi));
        }
        if (hidden) return;
        if (searching || !history.isEmpty()) button(left,25,54,CommonComponents.GUI_BACK,this::onClose);
        addRenderableWidget(new ShaderMenuButton(right-92,25,Component.translatable("kv.import"),
                IrisWidgets.Icon.IMPORT,()->choose(false)));
        addRenderableWidget(new ShaderMenuButton(right-70,25,Component.translatable("kv.export"),
                IrisWidgets.Icon.EXPORT,()->choose(true)));
        reset=button(right-48,25,48,Component.translatable("kv.reset"),()->{
            if (minecraft.hasShiftDown()) {
                var defaults=new LinkedHashMap<String,Integer>();
                if (searching) {
                    for (var result:index)
                        if (matches(result)) defaults.put(result.option.key,result.option.initial);
                } else collectDefaults(page,defaults);
                change(draft.with(defaults));
                rebuildPage();
            }
        });
        reset.setTooltip(Tooltip.create(Component.translatable(searching ? "kv.reset.results"
                : history.isEmpty() ? "kv.reset.all" : "kv.reset.page")));
        grid=addRenderableWidget(new MenuGrid(minecraft,width,searching?74:49,height-46));
        if (searching) {
            searchBox=addRenderableWidget(new EditBox(font,left+2,50,span-104,18,Component.translatable("kv.search")));
            searchBox.setHint(Component.translatable("kv.search.hint"));
            searchBox.setValue(query);
            searchBox.setResponder(text->{
                query=text;
                words=text.strip().toLowerCase(Locale.ROOT).split("[\\s_]+");
                filter();
                refresh();
            });
            button(right-98,49,98,Component.translatable(modifiedOnly?"kv.modified":"kv.all"),()->{
                modifiedOnly=!modifiedOnly;
                scroll=0;
                rebuildWidgets();
            }).setTooltip(Tooltip.create(Component.translatable("kv.modified.tip")));
            filter();
        } else buildPage();
        grid.setScrollAmount(scroll);

        int w=Math.min(100,(width-16)/3);
        button(center-w/2-w-4,height-28,w,CommonComponents.GUI_CANCEL,this::exit);
        apply=button(center-w/2,height-28,w,Component.translatable("kv.apply"),this::apply);
        button(center-w/2+w+4,height-28,w,CommonComponents.GUI_DONE,()->{ if (apply()) exit(); });
        refresh();
    }

    private void search() {
        if (searching) { setFocused(searchBox); return; }
        searching=true;
        query="";
        words=new String[0];
        modifiedOnly=false;
        history.push(new Location(page,grid.scrollAmount()));
        scroll=0;
        rebuildWidgets();
    }

    private Component groupTitle(String name) {
        return model.text("kv.group."+name,name);
    }

    private static String join(String path,String name) {
        return path.isEmpty() ? name : path+" › "+name;
    }

    // Derive both search and breadcrumbs from the same tree as the menu.
    private void indexPage(String name,String path,String terms) {
        paths.put(name,path);
        for (var group:model.spec.controls.pages.get(name)) {
            String location=path, names=terms;
            if (group.title()!=null) {
                location=join(location,groupTitle(group.title()).getString());
                names+=" "+model.searchNames("kv.group."+group.title());
            }
            if (group.pages()!=null) {
                for (String child:group.pages())
                    indexPage(child,join(location,pageTitle(child).getString()),names+" "+model.searchNames("kv.page."+child));
            } else for (String key:group.options()) {
                String words=names+" "+model.searchNames("kv.option."+key)+" "+key.replace('_',' ');
                index.add(new Result(model.options.get(key),location,words.toLowerCase(Locale.ROOT)));
            }
        }
    }

    private boolean matches(Result result) {
        if (modifiedOnly && draft.get(result.option)==result.option.initial) return false;
        for (String word:words) if (!result.terms.contains(word)) return false;
        return true;
    }

    private void filter() {
        refilter=false;
        controls.clear();
        grid.clearRows();
        for (var result:index)
            if (matches(result)) addOption(result.option,Component.literal(result.path));
    }

    private void collectDefaults(String name,Map<String,Integer> defaults) {
        for (var group:model.spec.controls.pages.get(name)) {
            if (group.pages()!=null) for (String child:group.pages()) collectDefaults(child,defaults);
            else for (String key:group.options()) defaults.put(key,model.options.get(key).initial);
        }
    }

    private void addOption(ShaderOption option,Component section) {
        var widget=new ShaderOptionWidget(this,option,section);
        grid.addCell(widget);
        controls.add(widget);
    }

    private void buildPage() {
        if (history.isEmpty()) {
            if (model.spec.controls.presets.length>0) grid.addCell(new ProfileButton());
            var search=new ShaderMenuButton(0,0,1,Component.translatable("kv.search"),true,this::search);
            search.setTooltip(Tooltip.create(Component.translatable("kv.search.tip")));
            grid.addCell(search);
        }
        for (var group:model.spec.controls.pages.get(page)) {
            grid.startGroup(group.title()!=null ? groupTitle(group.title()) : null);
            if (group.pages()!=null) for (String child:group.pages()) {
                var link=new ShaderMenuButton(0,0,1,pageTitle(child),true,()->navigate(child));
                link.setTooltip(Tooltip.create(summary(child)));
                link.setTooltipDelay(java.time.Duration.ofMillis(450));
                grid.addCell(link);
            } else for (String key:group.options()) addOption(model.options.get(key),null);
        }
    }

    private Component summary(String name) {
        var topics=new ArrayList<String>();
        for (var group:model.spec.controls.pages.get(name)) {
            if (group.title()!=null) topics.add(groupTitle(group.title()).getString());
            else if (group.pages()!=null) for (String child:group.pages()) topics.add(pageTitle(child).getString());
            else for (String key:group.options()) topics.add(model.options.get(key).label().getString());
        }
        return Component.literal(String.join(" · ",topics)).withColor(0xffc3d9ee);
    }

    private Component pageTitle(String name) {
        return name.equals("root") ? Component.translatable("kv.effects") : model.text("kv.page."+name,name);
    }

    private void navigate(String next) {
        history.push(new Location(page,grid.scrollAmount()));
        scroll=0;
        page=next;
        rebuildWidgets();
    }

    private final class ProfileButton extends ShaderMenuButton {
        ProfileButton() {
            super(0,0,1,Component.translatable("kv.preset"),false,()->cycle(1));
            setTooltip(Tooltip.create(model.text("kv.preset.tip","")));
        }

        @Override protected boolean isValidClickButton(MouseButtonInfo info) {
            return info.button()==InputConstants.MOUSE_BUTTON_RIGHT || super.isValidClickButton(info);
        }

        @Override public void onClick(MouseButtonEvent event,boolean twice) {
            cycle(event.button()==InputConstants.MOUSE_BUTTON_RIGHT ? -1 : 1);
        }

        @Override public boolean keyPressed(KeyEvent event) {
            if (!event.isLeft() && !event.isRight()) return super.keyPressed(event);
            cycle(event.isLeft() ? -1 : 1);
            return true;
        }

        @Override protected void extractWidgetRenderState(GuiGraphicsExtractor gui,int mx,int my,float delta) {
            IrisWidgets.drawOption(gui,font,getMessage(),presetName,getX(),getY(),width,height,
                    isHoveredOrFocused(),true,false,-1);
        }
    }

    private void cycle(int direction) {
        var presets=model.spec.controls.presets;
        int index=presetIndex<0 ? direction>0 ? 0 : presets.length-1 : Math.floorMod(presetIndex+direction,presets.length);
        change(draft.with(presets[index].values()));
    }

    private void rebuildPage() {
        scroll=grid.scrollAmount();
        rebuildWidgets();
    }

    void edit(ShaderOption option) {
        editing=option;
        rebuildPage();
    }

    private void buildEditor() {
        int x=width/2, y=height/2;
        String text=entry==null ? editing.input(draft.get(editing)) : entry.getValue();
        entry=addRenderableWidget(new EditBox(font,x-122,y-7,244,20,editing.label()));
        entry.setBordered(false);
        entry.setValue(text);
        button(x-130,y+38,126,CommonComponents.GUI_CANCEL,this::onClose);
        var done=button(x+4,y+38,126,CommonComponents.GUI_DONE,this::acceptNumber);
        done.active=editing.parse(text)!=null;
        entry.setResponder(input->done.active=editing.parse(input)!=null);
        entry.setHighlightPos(0);
    }

    @Override protected void setInitialFocus() {
        if (editing!=null) setInitialFocus(entry);
        else if (searching && !hidden) setInitialFocus(searchBox);
        else super.setInitialFocus();
    }

    @Override public boolean mouseClicked(MouseButtonEvent event,boolean twice) {
        boolean handled=super.mouseClicked(event,twice);
        // Minecraft assigns focus to the clicked button after its action.
        // Navigation may already have replaced that button with a text field.
        if (handled && getFocused()!=null && !children().contains(getFocused())) {
            setFocused(null);
            setInitialFocus();
        }
        return handled;
    }

    @Override public void tick() {
        super.tick();
        if (refilter && !isDragging()) {
            refilter=false;
            if (searching && modifiedOnly && editing==null && !hidden) {
                double previous=grid.scrollAmount();
                filter();
                grid.setScrollAmount(previous);
                refresh();
            }
        }
    }

    private void acceptNumber() {
        Integer parsed=editing.parse(entry.getValue());
        if (parsed==null) return;
        change(editing,parsed);
        onClose();
    }

    private void choose(boolean exporting) {
        if (dialog) return;
        dialog=true;
        var client=minecraft;
        var snapshot=draft;
        Path folder=model.settings.getParent();
        if (!java.nio.file.Files.isDirectory(folder)) folder=folder.getParent();
        SettingsDialog.choose(client.getWindow().handle(),folder,exporting).thenApplyAsync(file->{
            try {
                if (file!=null && exporting) snapshot.write(SettingsDialog.exportPath(file,model.settings),true);
                return file;
            } catch (IOException e) { throw new CompletionException(e); }
        }).whenCompleteAsync((file,problem)->{
            dialog=false;
            if (client.gui.screen()!=this) return;
            if (problem!=null) {
                LOG.warn("Settings dialog failed",problem);
                report(exporting?"kv.export.failed":"kv.import.failed",true);
            } else if (file!=null) {
                if (exporting) report("kv.export.done",false);
                else importFile(file);
            }
        },client);
    }

    @Override public void onFilesDrop(List<Path> paths) {
        if (editing!=null || hidden || dialog) return;
        if (paths.size()==1) importFile(paths.getFirst());
        else report("kv.import.failed",true);
    }

    private void importFile(Path path) {
        try {
            var imported=ShaderSettings.read(model,path,true);
            change(imported);
            rebuildPage();
            report("kv.import.done",false);
        } catch (IOException | RuntimeException e) {
            LOG.warn("Cannot import {}: {}",path,e.getMessage());
            report("kv.import.failed",true);
        }
    }

    private void report(String key,boolean failed) { status=key; error=failed; }

    private void hideUi() {
        if (!hidden) scroll=grid.scrollAmount();
        hidden=!hidden;
        rebuildWidgets();
    }

    @Override public boolean keyPressed(KeyEvent event) {
        if (editing!=null) {
            if (event.isConfirmation()) { acceptNumber(); return true; }
        } else if (!hidden && event.hasControlDown() && event.key()==InputConstants.KEY_F) {
            search();
            return true;
        } else if (event.key()==InputConstants.KEY_F1 && minecraft.level!=null) {
            hideUi();
            return true;
        }
        return super.keyPressed(event);
    }

    private void refresh() {
        apply.active=!draft.same(model.saved);
        presetIndex=model.presetIndex(draft);
        if (presetIndex<0) presetName=Component.translatable("kv.custom");
        else {
            String key=model.spec.controls.presets[presetIndex].name();
            presetName=model.text(key,key);
        }
        for (var control:controls) control.refresh(draft);
    }

    void change(ShaderOption option,int value) {
        change(draft.with(option,value));
        if (searching && modifiedOnly && value==option.initial) refilter=true;
    }

    private void change(ShaderSettings value) {
        if (draft==value) return;
        draft=value;
        status=null;
        model.preview(value);
        refresh();
    }

    private boolean apply() {
        boolean ok=draft.save();
        report(ok?null:"kv.error",!ok);
        refresh();
        return ok;
    }

    private void exit() { minecraft.gui.setScreen(parent); }

    @Override public void onClose() {
        if (editing!=null) { editing=null; entry=null; }
        else if (hidden) hidden=false;
        else if (!history.isEmpty()) {
            searching=false;
            var previous=history.pop();
            page=previous.page();
            scroll=previous.scroll();
        } else { exit(); return; }
        rebuildWidgets();
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public void removed() {
        model.preview(model.saved);
        super.removed();
    }

    @Override public void extractBackground(GuiGraphicsExtractor gui,int x,int y,float delta) {
        if (hidden) return;
        if (minecraft.level==null) extractMenuBackground(gui);
        else extractTransparentBackground(gui);
    }

    @Override public void extractRenderState(GuiGraphicsExtractor gui,int mouseX,int mouseY,float delta) {
        int x=width/2,y=height/2;
        if (editing!=null) {
            gui.fill(x-142,y-55,x+142,y+70,0xff171c23);
            gui.centeredText(font,editing.label(),x,y-40,0xffeeeeee);
            gui.fill(x-130,y-14,x+130,y+16,0xff080b10);
            var range=Component.translatable("kv.range",editing.format(editing.min),editing.format(editing.max));
            gui.centeredText(font,range,x,y+23,editing.parse(entry.getValue())!=null ? 0xffa9b6c4 : 0xffff9f8a);
        } else if (!hidden) {
            reset.active=minecraft.hasShiftDown();
            int half=Math.min(400,width-24)/2;
            gui.textRenderer().acceptScrolling(title,x,30,width-30,10,20);
            Component heading=searching ? Component.translatable("kv.results",controls.size())
                    : history.isEmpty() ? pageTitle(page) : Component.literal(paths.get(page));
            gui.textRenderer().acceptScrolling(heading,x,x-half+60,x+half-96,30,40);
            if (searching && controls.isEmpty())
                gui.centeredText(font,Component.translatable("kv.no_results"),x,86,0xffb6c1cc);
            String message=status!=null ? status : !draft.same(model.saved) ? "kv.changed" : null;
            if (message!=null) gui.centeredText(font,Component.translatable(message),x,height-41,
                    status!=null && error?0xffff9f8a:0xffffc94a);
        }
        super.extractRenderState(gui,mouseX,mouseY,delta);
    }
}
