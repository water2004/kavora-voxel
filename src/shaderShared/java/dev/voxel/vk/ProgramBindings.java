package dev.voxel.vk;

import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.spvc.SpvcReflectedResource;
import static org.lwjgl.util.spvc.Spv.*;
import static org.lwjgl.util.spvc.Spvc.*;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR;
import static org.lwjgl.vulkan.VK12.*;

/** The offline checker and live pipelines link the same optimized SPIR-V. */
final class ProgramBindings {
    record Binding(int index,int type,int stages,boolean writable) {}
    private final PackSpec spec;
    private final Pass pass;
    private final boolean allowIndexed;
    private final LinkedHashMap<Integer,Binding> used=new LinkedHashMap<>();
    boolean indexed;

    ProgramBindings(PackSpec spec,Pass pass,boolean allowIndexed) {
        this.spec=spec;
        this.pass=pass;
        this.allowIndexed=allowIndexed;
    }

    private void add(Binding b) {
        SceneAccess.checkRead(spec,pass,b.index);
        var graphics=pass.program.graphics;
        if (graphics!=null && graphics.conflicts(spec.data,b.index))
            throw new IllegalArgumentException(pass+" accesses an active attachment at "+b.index);
        var expected=spec.port(b.index);
        if (expected==null || descriptor(expected)!=b.type)
            throw new IllegalArgumentException(pass+" has incompatible binding "+b.index+", declared "+expected);
        used.merge(b.index,b,(a,next)->new Binding(a.index,a.type,a.stages|next.stages,a.writable || next.writable));
    }

    Binding[] finish() {
        java.util.function.IntPredicate writes=binding -> used.containsKey(binding) && used.get(binding).writable;
        SceneAccess.checkWrites(spec,pass,writes);
        spec.data.presentation.checkProgram(spec,pass,used::containsKey,writes);
        return used.values().toArray(Binding[]::new);
    }

    void read(ByteBuffer code,int stage) {
        try (var stack=MemoryStack.stackPush()) {
            reflect(stack,code,stage);
        }
    }

    private static int descriptor(PackSpec.Port port) {
        return switch(port) {
            case sampler -> VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
            case storage -> VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
            case uniform -> VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
            case buffer -> VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
            case acceleration -> VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR;
        };
    }

    private void reflect(MemoryStack s,ByteBuffer code,int stage) {
        var ptr = s.mallocPointer(1);
        var count = s.mallocPointer(1);
        reflectCheck(spvc_context_create(ptr));
        long context = ptr.get(0);
        try {
            var words = code.asIntBuffer();
            reflectCheck(spvc_context_parse_spirv(context, words, words.remaining(), ptr));
            reflectCheck(spvc_context_create_compiler(context, SPVC_BACKEND_NONE, ptr.get(0), SPVC_CAPTURE_MODE_TAKE_OWNERSHIP, ptr));
            long compiler = ptr.get(0);
            reflectCheck(spvc_compiler_create_shader_resources(compiler, ptr));
            long list = ptr.get(0);
            for (int type : new int[]{SPVC_RESOURCE_TYPE_UNIFORM_BUFFER, SPVC_RESOURCE_TYPE_STORAGE_BUFFER,
                    SPVC_RESOURCE_TYPE_SAMPLED_IMAGE, SPVC_RESOURCE_TYPE_STORAGE_IMAGE, SPVC_RESOURCE_TYPE_ACCELERATION_STRUCTURE}) {
                int vkType = switch (type) {
                    case SPVC_RESOURCE_TYPE_UNIFORM_BUFFER -> VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
                    case SPVC_RESOURCE_TYPE_STORAGE_BUFFER -> VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
                    case SPVC_RESOURCE_TYPE_ACCELERATION_STRUCTURE -> VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR;
                    case SPVC_RESOURCE_TYPE_SAMPLED_IMAGE -> VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
                    default -> VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
                };
                reflectCheck(spvc_resources_get_resource_list_for_type(list, type, ptr, count));
                if (count.get(0) == 0) continue;
                for (var item : SpvcReflectedResource.create(ptr.get(0), (int)count.get(0))) {
                    int set=spvc_compiler_get_decoration(compiler,item.id(),SpvDecorationDescriptorSet);
                    int binding=spvc_compiler_get_decoration(compiler,item.id(),SpvDecorationBinding);
                    if (set==0) add(new Binding(binding,vkType,stage,type==SPVC_RESOURCE_TYPE_STORAGE_IMAGE &&
                            !spvc_compiler_has_decoration(compiler,item.id(),SpvDecorationNonWritable)));
                    else if (set==1 && binding==0 && allowIndexed && vkType==VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        indexed=true;
                    else throw new IllegalArgumentException("Unexpected descriptor set "+set+" binding "+binding);
                }
            }
        } finally {
            spvc_context_destroy(context);
        }
    }

    private static void reflectCheck(int result) {
        if (result != SPVC_SUCCESS) throw new IllegalStateException("SPIRV-Cross reflection failed " + result);
    }
}
