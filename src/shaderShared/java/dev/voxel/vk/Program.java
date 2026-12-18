package dev.voxel.vk;

import java.io.IOException;
import java.util.Map;
import java.util.Set;

import static org.lwjgl.vulkan.VK12.*;

/** Backends link the stage set to a command. Scheduling sees only expressions
 * and whether empty work still has side effects such as attachment clears. */
final class Program {
    enum Stage {
        compute(VK_SHADER_STAGE_COMPUTE_BIT), vertex(VK_SHADER_STAGE_VERTEX_BIT), fragment(VK_SHADER_STAGE_FRAGMENT_BIT);
        final int flag;
        Stage(int flag) { this.flag=flag; }
    }

    record Binding(int index, int type, int stages, boolean writable) {}

    Map<Stage,String> stages=Map.of();
    GraphicsState graphics;

    void validate(String name,PackSpec.Resources resources,int dimensions) throws IOException {
        if (stages==null || stages.values().stream().anyMatch(s->s==null || s.isBlank()))
            throw new IOException("Invalid shader sources in "+name);
        var expected=graphics==null?Set.of(Stage.compute):Set.of(Stage.vertex,Stage.fragment);
        if (!stages.keySet().equals(expected) || dimensions<1 || dimensions>(graphics==null?3:2))
            throw new IOException("Invalid stages or work dimensions in "+name);
        if (graphics!=null) graphics.validate(name,resources);
    }

    boolean runsEmpty() { return graphics!=null; }
}
