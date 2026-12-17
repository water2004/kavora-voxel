/*
 * SPDX-FileCopyrightText: Iris contributors
 * SPDX-FileCopyrightText: Modifications Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES.
 * SPDX-License-Identifier: LGPL-3.0-only
 * Adapted from Kavora's Iris UI for Kavora Voxel on 2026-12-15.
 * See META-INF/licenses/iris/NOTICE.txt.
 */
package dev.voxel.shader.pack;

import com.mojang.blaze3d.platform.InputConstants;
import dev.voxel.settings.ShaderMenuButton;
import dev.voxel.vk.PackSpec;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;

import static dev.voxel.KavoraVoxel.LOG;

/** A single draft covers every pack-defined page and the unobstructed preview. */
final class SettingsScreen extends Screen {
    private final PackControls model;
    private final PackScreen list;
    private final List<ShaderOptionWidget> controls=new ArrayList<>();
    private final ArrayDeque<Location> history=new ArrayDeque<>();
    private record Location(String page,double scroll) {}
    private String page="root";
    private double scroll;
    private MenuGrid grid;
    private ShaderOption editing;
    private EditBox entry;
    private ShaderMenuButton apply;
    private boolean presets,hidden,dialog,error;
    private String status;

    SettingsScreen(PackScreen list,PackControls model) {
        super(Component.literal(model.spec.name));
        this.list=list;
        this.model=model;
        model.preview(list.draft);
    }

    boolean supports(String capability) { return list.renderer.supports(capability); }

    private ShaderMenuButton button(int x,int y,int w,Component label,Runnable action) {
        return addRenderableWidget(new ShaderMenuButton(x,y,w,label,false,action));
    }

    @Override protected void init() {
        controls.clear();
        int center=width/2, span=Math.min(400,width-24);
        int left=center-span/2, right=left+span;
        if (editing!=null) { buildEditor(); return; }
        if (minecraft.level!=null) {
            button(width-72,6,66,Component.translatable(hidden?"kv.show":"kv.preview"),this::hideUi);
        }
        if (hidden) return;
        button(left,27,54,CommonComponents.GUI_BACK,this::onClose);
        if (!presets) {
            button(right-54,27,54,Component.translatable("kv.reset"),this::reset)
                    .setTooltip(Tooltip.create(Component.translatable(history.isEmpty()?"kv.reset.all":"kv.reset.page")));
        }
        var menu=model.spec.controls.pages.get(page);
        grid=addRenderableWidget(new MenuGrid(minecraft,width,49,height-71,menu.columns()));
        if (presets) {
            for (var preset:model.spec.controls.presets) {
                grid.addCell(new ShaderMenuButton(0,0,1,model.text(preset.name(),preset.name()),false,()->{
                    change(list.draft.with(preset.values()));
                    onClose();
                }));
            }
        } else for (var item:menu.items()) addItem(item);
        grid.setScrollAmount(scroll);

        int w=Math.min(100,(width-16)/3);
        button(center-w/2-w-4,height-53,w,Component.translatable("kv.import"),()->choose(false));
        button(center-w/2,height-53,w,Component.translatable("kv.export"),()->choose(true));
        button(center-w/2+w+4,height-53,w,Component.translatable("kv.packs"),this::showList);
        button(center-w/2-w-4,height-28,w,CommonComponents.GUI_CANCEL,list::exit);
        apply=button(center-w/2,height-28,w,Component.translatable("kv.apply"),this::apply);
        button(center-w/2+w+4,height-28,w,CommonComponents.GUI_DONE,()->{ if (apply()) list.exit(); });
        refresh();
    }

    private void addItem(PackSpec.MenuItem item) {
        if (item.page()!=null) {
            grid.addCell(new ShaderMenuButton(0,0,1,pageTitle(item.page()),true,()->navigate(item.page())));
        } else if (item.presets()) {
            var label=Component.translatable("kv.value",Component.translatable("kv.preset"),model.preset(list.draft));
            var button=new ShaderMenuButton(0,0,1,label,true,()->navigate(null));
            button.setTooltip(Tooltip.create(model.text("kv.preset.tip","")));
            grid.addCell(button);
        } else if (item.option()!=null) {
            var widget=new ShaderOptionWidget(this,model.options.get(item.option()),0,0,1);
            grid.addCell(widget);
            controls.add(widget);
        } else grid.addCell(null);
    }

    private Component pageTitle(String name) {
        return name.equals("root") ? Component.translatable("kv.effects") : model.text("kv.page."+name,name);
    }

    private void navigate(String next) {
        history.push(new Location(page,grid.scrollAmount()));
        scroll=0;
        presets=next==null;
        if (!presets) page=next;
        rebuildWidgets();
    }

    private void reset() {
        var reset=list.draft;
        if (history.isEmpty()) reset=ShaderSettings.defaults(model);
        else for (var item:model.spec.controls.pages.get(page).items()) {
            if (item.option()==null) continue;
            var option=model.options.get(item.option());
            reset=reset.with(option,option.initial);
        }
        change(reset);
        rebuildPage();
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
        String text=entry==null ? editing.input(list.draft.get(editing)) : entry.getValue();
        entry=addRenderableWidget(new EditBox(font,x-122,y-7,244,20,editing.label()));
        entry.setBordered(false);
        entry.setValue(text);
        button(x-130,y+38,126,CommonComponents.GUI_CANCEL,this::onClose);
        var done=button(x+4,y+38,126,CommonComponents.GUI_DONE,this::acceptNumber);
        done.active=editing.parse(text)!=null;
        entry.setResponder(input->done.active=editing.parse(input)!=null);
        setInitialFocus(entry);
        entry.setHighlightPos(0);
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
        var snapshot=list.draft;
        SettingsDialog.choose(client.getWindow().handle(),model.settings.getParent(),exporting).thenApplyAsync(file->{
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
        } else if (event.key()==InputConstants.KEY_F1 && minecraft.level!=null) {
            hideUi();
            return true;
        } else if (!hidden && event.isCycleFocus()) {
            showList();
            return true;
        }
        return super.keyPressed(event);
    }

    private void refresh() {
        apply.active=!list.draft.same(model.saved);
        for (var control:controls) control.refresh(list.draft);
    }

    void change(ShaderOption option,int value) { change(list.draft.with(option,value)); }

    private void change(ShaderSettings value) {
        if (list.draft==value) return;
        list.draft=value;
        status=null;
        model.preview(value);
        refresh();
    }

    private boolean apply() {
        boolean ok=list.draft.save();
        report(ok?null:"kv.error",!ok);
        refresh();
        return ok;
    }

    private void showList() {
        if (apply()) minecraft.gui.setScreen(list);
    }

    @Override public void onClose() {
        if (editing!=null) { editing=null; entry=null; }
        else if (hidden) hidden=false;
        else if (!history.isEmpty()) {
            var previous=history.pop();
            page=previous.page();
            scroll=previous.scroll();
            presets=false;
        } else { minecraft.gui.setScreen(list); return; }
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
            gui.centeredText(font,title,x,11,0xfff1f3f5);
            gui.centeredText(font,presets?Component.translatable("kv.preset"):pageTitle(page),x,33,0xffe8edf2);
            String message=status!=null ? status : !list.draft.same(model.saved) ? "kv.changed" : null;
            if (message!=null) gui.centeredText(font,Component.translatable(message),x,height-66,
                    status!=null && error?0xffff9f8a:0xffffc94a);
        }
        super.extractRenderState(gui,mouseX,mouseY,delta);
    }
}
