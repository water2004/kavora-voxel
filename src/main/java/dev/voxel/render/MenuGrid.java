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
import java.util.ArrayList;
import java.util.List;

/** Native scrolling, focus traversal and narration for the quality panel. */
final class MenuGrid extends ContainerObjectSelectionList<MenuGrid.Row> {
    private final int span,columns;
    private int cell;
    private Row last;

    MenuGrid(Minecraft client,int width,int top,int bottom,int columns) {
        super(client,width,Math.max(1,bottom-top),top,24);
        span=Math.min(404,width-32);
        this.columns=Math.min(columns,Math.max(1,span/100));
    }

    void addCell(AbstractWidget button) {
        if (cell==0) {
            last=new Row();
            addEntry(last);
        }
        if (button!=null) {
            int left=span*cell/columns;
            button.setWidth(span*(cell+1)/columns-left-4);
            last.widgets.add(button);
            last.offsets.add(left);
        }
        cell=(cell+1)%columns;
    }

    void clearRows() {
        clearEntries();
        last=null;
        cell=0;
        setScrollAmount(0);
    }

    @Override public int getRowWidth() { return span; }

    static final class Row extends ContainerObjectSelectionList.Entry<Row> {
        final List<AbstractWidget> widgets=new ArrayList<>();
        final List<Integer> offsets=new ArrayList<>();
        @Override public List<AbstractWidget> children() { return widgets; }
        @Override public List<AbstractWidget> narratables() { return widgets; }

        @Override public void extractContent(GuiGraphicsExtractor gui,int mx,int my,boolean hovered,float delta) {
            for (int i=0;i<widgets.size();i++) {
                var button=widgets.get(i);
                button.setX(getContentX()+offsets.get(i));
                button.setY(getContentY());
                button.extractRenderState(gui,mx,my,delta);
            }
        }
    }
}
