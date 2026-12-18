package dev.voxel.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import java.util.Arrays;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.KHRSynchronization2.vkCmdPipelineBarrier2KHR;

/**
 * Dependencies of the executed prefix, on one queue and in GENERAL layout.
 * The graph owns disjoint resource slots (including workspace ranges). There
 * are no ownership transfers or layout transitions between its operations.
 */
final class GraphSync {
    private final GraphAccess.Use[] writers;
    private final long[] readers,visibleStages,visibleAccess;
    private long srcStages,srcAccess,dstStages,dstAccess;
    private boolean pending;
    int executed,barriers,full;

    GraphSync(int resources) {
        writers=new GraphAccess.Use[resources];
        readers=new long[resources];
        visibleStages=new long[resources];
        visibleAccess=new long[resources];
    }

    void begin() {
        executed=barriers=full=0;
        boundary();
    }

    // A submission cut or an external renderer has established a full dependency.
    void boundary() {
        Arrays.fill(writers,null);
        Arrays.fill(readers,0);
        pending=false;
    }

    void flush(VkCommandBuffer cmd,MemoryStack stack) {
        if (!pending) return;
        VulkanCommandEncoder.memoryBarrier(cmd,stack);
        full++;
        boundary();
    }

    boolean dependencies(GraphAccess.Use[] uses) {
        srcStages=srcAccess=dstStages=dstAccess=0;
        for (var use:uses) {
            int id=use.resource();
            var writer=writers[id];
            boolean write=use.writes()!=0;
            if (writer!=null && (write || (use.stages() & ~visibleStages[id])!=0 ||
                    (use.reads() & ~visibleAccess[id])!=0)) {
                // RAW or WAW. A sampled read does not grant visibility to
                // vertex input, or even to a storage read in the same stage.
                srcStages|=writer.stages();
                srcAccess|=writer.writes();
                dstStages|=use.stages();
                dstAccess|=use.reads()|use.writes();
                visibleStages[id]=use.stages();
                visibleAccess[id]=use.reads();
            }
            if (write) {
                // WAR is an execution dependency against *all* prior readers.
                if (readers[id]!=0) {
                    srcStages|=readers[id];
                    dstStages|=use.stages();
                }
                readers[id]=visibleStages[id]=visibleAccess[id]=0;
                writers[id]=use;
            }
            if (use.reads()!=0) readers[id]|=use.stages();
        }
        return srcStages!=0;
    }

    void before(VkCommandBuffer cmd,GraphAccess.Step step) {
        executed++;
        if (step.indirect()) {
            // Physical pointers can alias resources outside the descriptor table.
            try (var stack=MemoryStack.stackPush()) { flush(cmd,stack); }
            return;
        }
        pending=true;
        if (!dependencies(step.uses())) return;
        // Merge edges ending at this operation. The execution scopes of N
        // separate image barriers would still stall the same pipeline stages.
        try (var s=MemoryStack.stackPush()) {
            var edge=VkMemoryBarrier2.calloc(1,s).sType$Default()
                    .srcStageMask(srcStages).srcAccessMask(srcAccess)
                    .dstStageMask(dstStages).dstAccessMask(dstAccess);
            vkCmdPipelineBarrier2KHR(cmd,VkDependencyInfo.calloc(s).sType$Default().pMemoryBarriers(edge));
            barriers++;
        }
    }

    void after(VkCommandBuffer cmd,GraphAccess.Step step) {
        if (step.indirect()) {
            try (var s=MemoryStack.stackPush()) { VulkanCommandEncoder.memoryBarrier(cmd,s); }
            full++;
        }
    }
}
