/*
 * SPDX-FileCopyrightText: Iris contributors
 * SPDX-FileCopyrightText: Modifications Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES.
 * SPDX-License-Identifier: LGPL-3.0-only
 * Adapted from Kavora's Iris UI for Kavora Voxel on 2026-12-15.
 * See META-INF/licenses/iris/NOTICE.txt.
 */
package dev.voxel.settings;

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
import static dev.voxel.settings.Option.*;

/** A single draft covers all folders, the exact-value editor and the unobstructed preview. */
public final class SettingsScreen extends Screen {
    private enum Quality {
        PERFORMANCE(4, 60, 0), BALANCED(8, 100, 0), QUALITY(12, 150, 1);
        final int shadows, detail, sky;
        Quality(int shadows, int detail, int sky) {
            this.shadows = shadows;
            this.detail = detail;
            this.sky = sky;
        }
        Settings select(Settings draft) {
            return draft.with(SHADOW_TEXELS, shadows).with(MODEL_DETAIL, detail).with(FULL_SKY, sky);
        }
        Component label() { return Component.translatable("kv.preset."+ordinal()); }
        static Component current(Settings draft) {
            for (Quality q : values()) {
                if (draft.get(SHADOW_TEXELS)==q.shadows && draft.get(MODEL_DETAIL)==q.detail && draft.get(FULL_SKY)==q.sky)
                    return q.label();
            }
            return Component.translatable("kv.custom");
        }
    }

    private final Screen parent;
    private final List<ShaderOptionWidget> controls = new ArrayList<>();
    private Settings draft = Settings.saved();
    private Page page;
    private Option editing;
    private EditBox entry;
    private ShaderMenuButton apply;
    private boolean presets, hidden, saveError;
    private int left, right, cell;

    public static void open(Screen parent) {
        Minecraft.getInstance().gui.setScreen(new SettingsScreen(parent));
    }

    private SettingsScreen(Screen parent) {
        super(Component.literal("Kavora Voxel"));
        this.parent = parent;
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
                Settings reset = draft;
                for (Option o : Option.values()) {
                    if (!o.video() && (page == null || page == o.page)) reset = reset.with(o, o.initial);
                }
                change(reset);
                rebuildWidgets();
            }).setTooltip(Tooltip.create(Component.translatable(page == null ? "kv.reset.all" : "kv.reset.page")));
        }

        if (presets) {
            for (var q : Quality.values()) {
                int i = q.ordinal();
                button(column(i), row(i), cell, q.label(), () -> {
                    change(q.select(draft));
                    onClose();
                });
            }
        } else if (page == null) {
            var quality = Component.translatable("kv.value", Component.translatable("kv.preset"), Quality.current(draft));
            addRenderableWidget(new ShaderMenuButton(left, row(0), cell, quality, true, () -> {
                presets = true;
                rebuildWidgets();
            })).setTooltip(Tooltip.create(Component.translatable("kv.preset.tip")));
            int i = 0;
            for (Page category : Page.values()) {
                if (category == Page.VIDEO) continue;
                i++;
                addRenderableWidget(new ShaderMenuButton(column(i), row(i), cell, category.title(), true, () -> {
                    page = category;
                    rebuildWidgets();
                }));
            }
        } else {
            for (Option o : Option.values()) {
                if (o.video() || o.page != page) continue;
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

    void edit(Option option) {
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
        apply.active = !draft.same(Settings.saved());
        for (var control : controls) control.refresh(draft);
    }

    void change(Option option, int value) { change(draft.with(option, value)); }

    private void change(Settings value) {
        if (draft == value) return;
        draft = value;
        saveError = false;
        Settings.preview(draft);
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
        Settings.preview(Settings.saved());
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
            var min = editing == MODEL_MIB ? Component.translatable("kv.enterzero") : editing.format(editing.min);
            var range = Component.translatable("kv.range", min, editing.format(editing.max));
            gui.centeredText(font, range, x, y+23, editing.parse(entry.getValue()) != null ? 0xffa9b6c4 : 0xffff9f8a);
        } else if (!hidden) {
            gui.centeredText(font, title, x, 12, 0xfff1f3f5);
            var heading = page == null ? Component.translatable(presets ? "kv.preset" : "kv.effects") : page.title();
            gui.centeredText(font, heading, x, 40, 0xffe8edf2);
            String status = saveError ? "kv.error" : draft.qualityRestartRequired() ? "kv.restart"
                    : !draft.same(Settings.saved()) ? "kv.changed" : null;
            if (status != null) gui.centeredText(font, Component.translatable(status), x, height-44,
                    saveError ? 0xffff8c82 : draft.qualityRestartRequired() ? 0xffffbf70 : 0xffffc94a);
        }
        super.extractRenderState(gui, mouseX, mouseY, delta);
    }
}
