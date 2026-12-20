/*
 * SPDX-FileCopyrightText: Iris contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 * Adapted from ShaderPackOptionList for Kavora on 2026-12-17.
 * See META-INF/licenses/iris/NOTICE.txt.
 */
package dev.voxel.render;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.network.chat.Component;
import java.util.ArrayList;
import java.util.List;

/** Native scrolling, focus traversal and narration for the quality panel. */
final class MenuGrid extends ContainerObjectSelectionList<MenuGrid.Row> {
    private static final int ROW=24, GROUP=17;
    private final int span;
    private Component heading;
    private int cell;
    private Row last;

    MenuGrid(Minecraft client,int width,int top,int bottom) {
        super(client,width,Math.max(1,bottom-top),top,ROW);
        span=Math.min(404,width-32);
    }

    // Attach the caption to the first row, so it scrolls as a unit and
    // keyboard navigation only encounters focusable rows.
    void startGroup(Component title) {
        cell=0;
        heading=title;
    }

    void addCell(AbstractWidget button) {
        if (cell==0) {
            last=new Row(heading);
            addEntry(last,ROW+(heading==null ? 0 : GROUP));
            heading=null;
        }
        button.setWidth(span*(cell+1)/2-span*cell/2-4);
        last.widgets.add(button);
        cell=1-cell;
    }

    void clearRows() {
        clearEntries();
        last=null;
        startGroup(null);
        setScrollAmount(0);
    }

    @Override public int getRowWidth() { return span; }

    final class Row extends ContainerObjectSelectionList.Entry<Row> {
        final List<AbstractWidget> widgets=new ArrayList<>();
        final Component title;
        Row(Component title) { this.title=title; }
        @Override public List<AbstractWidget> children() { return widgets; }
        @Override public List<AbstractWidget> narratables() { return widgets; }

        @Override public void extractContent(GuiGraphicsExtractor gui,int mx,int my,boolean hovered,float delta) {
            int x=getContentX(),y=getContentY();
            if (title!=null) {
                var font=Minecraft.getInstance().font;
                int edge=x+font.width(title)+9;
                gui.text(font,title,x+2,y+4,0xffc3d9ee);
                if (edge<x+span-6) gui.fill(edge,y+8,x+span-6,y+9,0x608ba6bc);
                y+=GROUP;
            }
            for (int i=0;i<widgets.size();i++) {
                var button=widgets.get(i);
                button.setX(x+span*i/2);
                button.setY(y);
                button.extractRenderState(gui,mx,my,delta);
            }
        }
    }
}
