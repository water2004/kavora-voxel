package dev.kavora.shaders.vk;

import dev.kavora.shaders.vk.PackSpec.Format;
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

    // A storage descriptor can link successfully while imageStore uses the wrong texel layout.
    private void checkImage(long compiler,SpvcReflectedResource item,int binding) {
        int dimensions=2;
        Format expected=switch(spec.source(binding)) {
            case "present.hdr" -> Format.rgba16f;
            case "present.depth" -> Format.r32f;
            case "present.motion" -> Format.rg16f;
            case "present.reactive" -> Format.r8;
            default -> null;
        };
        if (expected==null) {
            for (var image:spec.data.images) if (image.binding==binding || image.previous==binding) {
                expected=image.format;
                dimensions=image.size.length;
                break;
            }
        }
        if (expected==null) throw new IllegalArgumentException(pass+" has no image layout for binding "+binding);
        long type=spvc_compiler_get_type_handle(compiler,item.type_id());
        if (spvc_type_get_image_dimension(type)!=(dimensions==2?SpvDim2D:SpvDim3D)
                || spvc_type_get_image_arrayed(type) || spvc_type_get_image_multisampled(type))
            throw new IllegalArgumentException(pass+" binding "+binding+" requires a single-sample "+dimensions+"D image");
        int code=spvc_type_get_image_storage_format(type);
        if (code==SpvImageFormatUnknown) return; // No explicit layout qualifier to compare.
        Format actual=switch(code) {
            case SpvImageFormatR8 -> Format.r8;
            case SpvImageFormatRg8 -> Format.rg8;
            case SpvImageFormatRgba8 -> Format.rgba8;
            case SpvImageFormatRg16 -> Format.rg16;
            case SpvImageFormatRgba16 -> Format.rgba16;
            case SpvImageFormatR16f -> Format.r16f;
            case SpvImageFormatRg16f -> Format.rg16f;
            case SpvImageFormatRgba16f -> Format.rgba16f;
            case SpvImageFormatR32f -> Format.r32f;
            case SpvImageFormatRgba32f -> Format.rgba32f;
            case SpvImageFormatR32ui -> Format.r32ui;
            case SpvImageFormatRg32ui -> Format.rg32ui;
            case SpvImageFormatRgba16ui -> Format.rgba16ui;
            case SpvImageFormatRgba32ui -> Format.rgba32ui;
            default -> null;
        };
        if (actual!=expected) throw new IllegalArgumentException(pass+" binding "+binding+" expects "+expected+
                ", shader declares "+(actual!=null?actual:"SPIR-V image format "+code));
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
                    if (set==0) {
                        boolean image=type==SPVC_RESOURCE_TYPE_STORAGE_IMAGE;
                        add(new Binding(binding,vkType,stage,image &&
                                !spvc_compiler_has_decoration(compiler,item.id(),SpvDecorationNonWritable)));
                        if (image) checkImage(compiler,item,binding);
                    } else if (set==1 && binding==0 && allowIndexed && vkType==VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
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
