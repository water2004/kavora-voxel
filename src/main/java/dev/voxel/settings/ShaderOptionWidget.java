/*
 * SPDX-FileCopyrightText: Iris contributors
 * SPDX-FileCopyrightText: Modifications Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES.
 * SPDX-License-Identifier: LGPL-3.0-only
 * Adapted from Kavora's Iris UI for Kavora Voxel on 2026-12-15.
 * See META-INF/licenses/iris/NOTICE.txt.
 */
package dev.voxel.settings;

import com.mojang.blaze3d.platform.InputConstants;
import dev.voxel.settings.iris.IrisWidgets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.network.chat.Component;

import java.time.Duration;

final class ShaderOptionWidget extends AbstractWidget {
    private final SettingsScreen screen;
    private final Option option;
    private Component value;
    private int number;
    private boolean dragging;

    ShaderOptionWidget(SettingsScreen screen, Option option, int x, int y, int width) {
        super(x, y, width, 20, option.label());
        this.screen = screen;
        this.option = option;
        var tip = option.hint().copy().append("\n").append(Component.translatable(
                option.toggle() || option.choice() ? "kv.toggle.tip" : "kv.slider.tip").withColor(0x9cb7cb));
        setTooltip(Tooltip.create(tip));
        setTooltipDelay(Duration.ofMillis(500));
    }

    void refresh(Settings draft) {
        active = option.available(draft);
        number = draft.get(option);
        if ((option==Option.CLOUD_RENDERING && !dev.voxel.HybridRenderer.INSTANCE.cloudInferenceAvailable()) ||
                (option==Option.SHADOW_MODE && !dev.voxel.vk.DeviceProfile.raysAvailable())) {
            active=false;
            number=0;
        }
        value = option.format(number);
    }

    @Override protected void extractWidgetRenderState(GuiGraphicsExtractor gui, int mouseX, int mouseY, float delta) {
        var font = Minecraft.getInstance().font;
        double position = option.toggle() || option.choice() ? -1 : (double)(number-option.min)/(option.max-option.min);
        if (!option.toggle() && !option.choice() && active && (isHoveredOrFocused() || dragging)) {
            IrisWidgets.drawSlider(gui, font, value, getX(), getY(), width, height, isFocused(), dragging, position);
        } else {
            IrisWidgets.drawOption(gui, font, getMessage(), value, getX(), getY(), width, height,
                    isHoveredOrFocused(), active, active && number != Settings.saved().get(option), position);
        }
    }

    @Override protected boolean isValidClickButton(MouseButtonInfo event) {
        return event.button() == InputConstants.MOUSE_BUTTON_LEFT || event.button() == InputConstants.MOUSE_BUTTON_RIGHT;
    }

    @Override public void onClick(MouseButtonEvent event, boolean doubleClick) {
        dragging = false;
        if (event.hasShiftDown()) screen.change(option, option.initial);
        else if (option.choice()) screen.change(option, option.cycle(number,
                event.button() == InputConstants.MOUSE_BUTTON_RIGHT ? -1 : 1));
        else if (option.toggle()) screen.change(option, 1-number);
        else if (event.hasControlDown() || event.button() == InputConstants.MOUSE_BUTTON_RIGHT) screen.edit(option);
        else {
            dragging = true;
            dragTo(event.x());
        }
    }

    private void dragTo(double mouseX) {
        double fraction = Math.clamp((mouseX-getX()-4)/(width-8), 0., 1.);
        int steps = (option.max-option.min)/option.step;
        screen.change(option, option.min + (int)Math.round(fraction*steps)*option.step);
    }

    @Override protected void onDrag(MouseButtonEvent event, double dx, double dy) {
        if (dragging && event.button() == InputConstants.MOUSE_BUTTON_LEFT) dragTo(event.x());
    }

    @Override public void onRelease(MouseButtonEvent event) { dragging = false; }

    @Override public boolean keyPressed(KeyEvent event) {
        if (!active || !visible) return false;
        if (event.isConfirmation() && event.hasShiftDown()) screen.change(option, option.initial);
        else if (option.choice() && (event.isConfirmation() || event.isRight() || event.isLeft()))
            screen.change(option, option.cycle(number, event.isLeft() ? -1 : 1));
        else if (option.toggle() && (event.isConfirmation() || event.isRight() || event.isLeft()))
            screen.change(option, 1-number);
        else if (event.isConfirmation()) screen.edit(option);
        else if (event.isLeft() || event.isRight()) screen.change(option, number+(event.isRight() ? option.step : -option.step));
        else return false;
        return true;
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(NarratedElementType.TITLE, Component.translatable("kv.value", getMessage(), value));
    }
}
