package dev.voxel.shader.pack;

import dev.voxel.settings.ShaderMenuButton;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** A failed or cancelled candidate never replaces the running pack. */
final class PackScreen extends Screen {
    private final Screen parent;
    private final PackRenderer renderer;
    private final PackCatalog catalog;
    private int page;
    private String failure;

    PackScreen(Screen parent,PackRenderer renderer,PackCatalog catalog) {
        super(Component.translatable("kv.packs"));
        this.parent=parent;
        this.renderer=renderer;
        this.catalog=catalog;
    }

    @Override protected void init() {
        int x=width/2;
        int rows=Math.max(1,(height-148)/24);
        int pages=Math.ceilDiv(catalog.entries.size()+1,rows);
        page=Math.clamp(page,0,pages-1);
        for(int n=0;n<rows;n++) {
            int i=page*rows+n;
            if(i>catalog.entries.size()) break;
            var e=i==0?null:catalog.entries.get(i-1);
            String id=e==null?PackCatalog.OFF:e.id();
            var name=e==null?Component.translatable("options.off"):Component.literal(e.name());
            if (id.equals(catalog.selected)) name=Component.literal("✓ ").append(name);
            var select=addRenderableWidget(new ShaderMenuButton(x-134,46+n*24,268,name,false,()->{
                select(id);
            }));
            if (e!=null) {
                select.active=catalog.entries.stream().filter(other->other.id().equals(id)).count()==1;
                select.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(e.path().getFileName().toString())));
            }
        }
        if (pages>1) {
            addRenderableWidget(new ShaderMenuButton(x-134,height-96,40,Component.literal("<"),false,
                    ()->{ page--; rebuildWidgets(); })).active=page>0;
            addRenderableWidget(new ShaderMenuButton(x+94,height-96,40,Component.literal(">"),false,
                    ()->{ page++; rebuildWidgets(); })).active=page+1<pages;
        }
        addRenderableWidget(new ShaderMenuButton(x-134,height-50,132,Component.translatable("kv.effects"),true,
                ()->minecraft.gui.setScreen(new SettingsScreen(this,renderer,catalog.controls)))).active=
                catalog.controls!=null && !catalog.controls.options.isEmpty();
        addRenderableWidget(new ShaderMenuButton(x+2,height-50,132,CommonComponents.GUI_DONE,false,this::onClose));
    }
    private void select(String id) {
        var candidate=new PackRenderer(id);
        if (!candidate.installed() && !id.equals(PackCatalog.OFF)) {
            candidate.close();
            failure="kv.failed";
            return;
        }
        dev.voxel.ShaderLoadingScreen.prepareReplacement(this,candidate,()->{
            if (!catalog.choose(id)) {
                candidate.close();
                failure="kv.error";
                return;
            }
            dev.voxel.KavoraVoxel.SHADERS.replace(candidate);
            onClose();
        });
    }

    @Override public void onClose() { minecraft.gui.setScreen(parent); }
    @Override public void extractRenderState(GuiGraphicsExtractor gui,int mx,int my,float delta) {
        gui.centeredText(font,title,width/2,12,0xffffffff);
        var current=catalog.plan==null?Component.translatable("options.off"):Component.literal(catalog.plan.spec.name);
        gui.centeredText(font,Component.translatable("kv.packs.active",current),width/2,28,0xffc2d9ee);
        String key=failure!=null?failure:catalog.entries.isEmpty()?"kv.packs.empty":"kv.packs.choose";
        gui.centeredText(font,Component.translatable(key),width/2,height-67,failure!=null?0xffff9f8a:0xffb4bdc6);
        super.extractRenderState(gui,mx,my,delta);
    }
}
