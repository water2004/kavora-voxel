package dev.kavora.shaders;

import dev.kavora.shaders.shader.spi.PackAdapter;
import dev.kavora.shaders.shader.spi.PackAdapter.Compilation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import dev.kavora.shaders.settings.ShaderMenuButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** Delay the join itself, including its network handshake. UI events keep running. */
public final class ShaderLoadingScreen extends Screen {
    private final Compilation job;
    private final Screen parent;
    private final Runnable proceed, cancel;
    private final PackAdapter candidate;
    private boolean left, notified;
    private ShaderMenuButton back;

    private ShaderLoadingScreen(Screen parent, Runnable proceed, Runnable cancel, Compilation job, PackAdapter candidate) {
        super(Component.translatable("kv.prepare"));
        this.parent = parent;
        this.proceed = proceed;
        this.cancel = cancel;
        this.job = job;
        this.candidate=candidate;
    }

    public static void before(Screen parent, Runnable proceed, Runnable cancel) {
        var job = KavoraShaders.SHADERS.prepare();
        if (job == null || (job.done() && !job.failed())) {
            proceed.run();
            return;
        }
        Minecraft.getInstance().gui.setScreen(new ShaderLoadingScreen(parent, proceed, cancel, job,null));
    }

    public static void prepareReplacement(Screen parent,PackAdapter candidate,Runnable apply) {
        var job=candidate.preparePipelines();
        if (job==null || (job.done() && !job.failed())) {
            apply.run();
            return;
        }
        Minecraft.getInstance().gui.setScreen(new ShaderLoadingScreen(parent,apply,candidate::close,job,candidate));
    }

    @Override protected void init() {
        back = addRenderableWidget(new ShaderMenuButton(width/2-70, height/2+42, 140,
                CommonComponents.GUI_CANCEL, false, this::onClose));
        notified = false;
    }

    // Starting a local server may run a nested client tick and clear the
    // current screen. Resume after Fabric's screen tick callbacks unwind.
    void finishAtTickEnd() {
        if (left || !job.done()) return;
        if (!job.failed()) {
            leave(true);
        } else if (!notified && candidate==null) {
            notified = true;
            back.setX(width/2-144);
            addRenderableWidget(new ShaderMenuButton(width/2+4, height/2+42, 140,
                    Component.translatable("kv.fallback"), false, () -> leave(true)));
        }
    }

    @Override public void removed() {
        if (!left && candidate!=null) {
            left=true;
            candidate.close();
        }
        super.removed();
    }

    private void leave(boolean resume) {
        if (left) return;
        left = true;
        if (!resume && cancel != null) cancel.run();
        if (minecraft.gui.screen() == this) minecraft.gui.setScreen(parent);
        if (resume) proceed.run();
    }

    @Override public void onClose() { leave(false); }

    private Component status(Compilation.Progress p) {
        return Component.translatable("kv.progress", p.finished(), p.total(), p.stage().isEmpty()
                ? Component.empty() : (candidate==null?KavoraShaders.SHADERS.active():candidate).stage(p.stage()));
    }

    @Override public Component getNarrationMessage() {
        return CommonComponents.joinForNarration(title, status(job.progress()));
    }

    @Override public void extractRenderState(GuiGraphicsExtractor gui, int mouseX, int mouseY, float delta) {
        var p = job.progress();
        int w = Math.min(width-28, 288), x=(width-w)/2, y=height/2;
        int accent = job.failed() ? 0xffff8f77 : 0xff75dfcf;
        gui.centeredText(font, "Kavora Shaders", width/2, y-54, accent);
        gui.centeredText(font, job.failed() ? Component.translatable("kv.failed") : title, width/2, y-31, 0xffffffff);
        gui.fill(x, y-7, x+w, y-1, 0xff293b42);
        int filled = w*p.finished()/p.total();
        gui.fill(x, y-7, x+filled, y-1, accent);
        if (!job.done()) {
            // A single driver call can take seconds. Pulse the boundary
            // without claiming any work has finished before the call returns.
            double seconds = job.elapsedSeconds();
            gui.centeredText(font, Component.translatable("kv.elapsed", (int)seconds), width/2, y+24, 0xffbdcdd5);
            int glow = (int)(150 + 100*Math.sin(5.*seconds));
            gui.fill(x+filled, y-7, x+Math.min(w,filled+2), y-1, glow<<24 | 0xdffffa);
        }
        gui.centeredText(font, status(p), width/2, y+10, 0xffe1edf0);
        super.extractRenderState(gui, mouseX, mouseY, delta);
    }
}
