/*
 * SPDX-FileCopyrightText: Iris contributors
 * SPDX-FileCopyrightText: Modifications Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES.
 * SPDX-License-Identifier: LGPL-3.0-only
 * Adapted from Kavora's Iris UI for Kavora Voxel on 2026-12-15.
 * See META-INF/licenses/iris/NOTICE.txt.
 */
package dev.voxel.shader.pack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import dev.voxel.settings.ShaderMenuButton;


/** A single draft covers all folders, the exact-value editor and the unobstructed preview. */
public final class SettingsScreen extends Screen {
    private final PackControls model;
    private final PackRenderer renderer;
    boolean supports(String capability) { return renderer.supports(capability); }

    private final Screen parent;
    private final List<ShaderOptionWidget> controls = new ArrayList<>();
    private ShaderSettings draft;
    private String page;
    private ShaderOption editing;
    private EditBox entry;
    private ShaderMenuButton apply;
    private boolean presets, hidden, saveError;
    private int left, right, cell;

    SettingsScreen(Screen parent,PackRenderer renderer,PackControls model) {
        super(Component.literal(model.spec.name));
        this.parent=parent;
        this.renderer=renderer;
        this.model=model;
        draft=model.saved;
        model.preview(draft);
    }

    private ShaderMenuButton button(int x, int y, int w, Component label, Runnable action) {
        return addRenderableWidget(new ShaderMenuButton(x, y, w, label, false, action));
    }

    private int column(int index) { return left+(index%2)*(cell+4); }
    private int row(int index) { return 62+(index/2)*24; }

    @Override protected void init() {
        controls.clear();
        int span = Math.min(400, width-24);
        left = (width-span)/2;
        right = left+span;
        cell = (span-4)/2;
        if (editing != null) {
            buildEditor();
            return;
        }
        if (minecraft.level != null) {
            button(right-68, 8, 68, Component.translatable(hidden ? "kv.show" : "kv.preview"), () -> {
                hidden = !hidden;
                rebuildWidgets();
            });
        }
        if (hidden) return;
        button(left, 34, 54, CommonComponents.GUI_BACK, this::onClose);
        if (!presets) {
            button(right-54, 34, 54, Component.translatable("kv.reset"), () -> {
                ShaderSettings reset = draft;
                for (ShaderOption o : model.options.values()) {
                    if (page == null || page.equals(o.page)) reset = reset.with(o, o.initial);
                }
                change(reset);
                rebuildWidgets();
            }).setTooltip(Tooltip.create(Component.translatable(page == null ? "kv.reset.all" : "kv.reset.page")));
        }

        if (presets) {
            int n=0;
            for (var q:model.spec.controls.presets) {
                int i=n++;
                button(column(i),row(i),cell,model.text(q.name(),q.name()),()->{
                    change(draft.with(q.values()));
                    onClose();
                });
            }
        } else if (page==null) {
            int i=0;
            if (model.spec.controls.presets.length!=0) {
                var label=Component.translatable("kv.value",Component.translatable("kv.preset"),model.preset(draft));
                var button=addRenderableWidget(new ShaderMenuButton(left,row(0),cell,label,true,()->{
                    presets=true;
                    rebuildWidgets();
                }));
                button.setTooltip(Tooltip.create(model.text("kv.preset.tip","")));
                i++;
            }
            for (String category:model.pages) {
                addRenderableWidget(new ShaderMenuButton(column(i),row(i),cell,model.text("kv.page."+category,category),true,()->{
                    page=category;
                    rebuildWidgets();
                }));
                i++;
            }
        } else {
            for (ShaderOption o : model.options.values()) {
                if (!o.page.equals(page)) continue;
                int i = controls.size();
                controls.add(addRenderableWidget(new ShaderOptionWidget(this, o, column(i), row(i), cell)));
            }
        }
        int w = Math.min(100, (width-16)/3);
        button((width-w)/2-w-4, height-28, w, CommonComponents.GUI_CANCEL, this::close);
        apply = button((width-w)/2, height-28, w, Component.translatable("kv.apply"), this::apply);
        button((width-w)/2+w+4, height-28, w, CommonComponents.GUI_DONE, () -> { if (apply()) close(); });
        refresh();
    }

    void edit(ShaderOption option) {
        editing = option;
        rebuildWidgets();
    }

    private void buildEditor() {
        int x = width/2, y = height/2;
        String text = entry == null ? editing.input(draft.get(editing)) : entry.getValue();
        entry = addRenderableWidget(new EditBox(font, x-122, y-7, 244, 20, editing.label()));
        entry.setBordered(false);
        entry.setValue(text);
        button(x-130, y+38, 126, CommonComponents.GUI_CANCEL, this::onClose);
        var done = button(x+4, y+38, 126, CommonComponents.GUI_DONE, this::acceptNumber);
        done.active = editing.parse(text) != null;
        entry.setResponder(input -> done.active = editing.parse(input) != null);
        setInitialFocus(entry);
        entry.setHighlightPos(0);
    }

    private void acceptNumber() {
        Integer parsed = editing.parse(entry.getValue());
        if (parsed == null) return;
        change(editing, parsed);
        onClose();
    }

    @Override public boolean keyPressed(KeyEvent event) {
        if (editing != null && event.isConfirmation()) { acceptNumber(); return true; }
        return super.keyPressed(event);
    }

    private void refresh() {
        apply.active = !draft.same(model.saved);
        for (var control : controls) control.refresh(draft);
    }

    void change(ShaderOption option, int value) { change(draft.with(option, value)); }

    private void change(ShaderSettings value) {
        if (draft == value) return;
        draft = value;
        saveError = false;
        model.preview(draft);
        refresh();
    }

    private boolean apply() {
        saveError = !draft.save();
        refresh();
        return !saveError;
    }

    private void close() { minecraft.gui.setScreen(parent); }

    @Override public void onClose() {
        if (editing != null) { editing = null; entry = null; }
        else if (hidden) hidden = false;
        else if (presets) presets = false;
        else if (page != null) page = null;
        else { close(); return; }
        rebuildWidgets();
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public void removed() {
        model.preview(model.saved);
        super.removed();
    }

    @Override public void extractBackground(GuiGraphicsExtractor gui, int x, int y, float delta) {
        if (hidden) return;
        if (minecraft.level == null) extractMenuBackground(gui);
        else extractTransparentBackground(gui);
    }

    @Override public void extractRenderState(GuiGraphicsExtractor gui, int mouseX, int mouseY, float delta) {
        int x = width/2, y = height/2;
        if (editing != null) {
            gui.fill(x-142, y-55, x+142, y+70, 0xff171c23);
            gui.centeredText(font, editing.label(), x, y-40, 0xffeeeeee);
            gui.fill(x-130, y-14, x+130, y+16, 0xff080b10);
            var min = editing.format(editing.min);
            var range = Component.translatable("kv.range", min, editing.format(editing.max));
            gui.centeredText(font, range, x, y+23, editing.parse(entry.getValue()) != null ? 0xffa9b6c4 : 0xffff9f8a);
        } else if (!hidden) {
            gui.centeredText(font, title, x, 12, 0xfff1f3f5);
            var heading = page == null ? Component.translatable(presets ? "kv.preset" : "kv.effects") : model.text("kv.page."+page,page);
            gui.centeredText(font, heading, x, 40, 0xffe8edf2);
            String status = saveError ? "kv.error"
                    : !draft.same(model.saved) ? "kv.changed" : null;
            if (status != null) gui.centeredText(font, Component.translatable(status), x, height-44,
                    saveError ? 0xffff8c82 : 0xffffc94a);
        }
        super.extractRenderState(gui, mouseX, mouseY, delta);
    }
}
