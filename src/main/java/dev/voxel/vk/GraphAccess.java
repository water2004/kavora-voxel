package dev.voxel.vk;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.lwjgl.util.spvc.SpvcReflectedResource;

import static org.lwjgl.util.spvc.Spv.*;
import static org.lwjgl.util.spvc.Spvc.*;
import static org.lwjgl.vulkan.VK13.*;

/** Link the active shader interfaces and the fixed-function accesses to logical
 * allocations. The mapping is invariant until the next pipeline reload. */
final class GraphAccess {
    record Use(int resource,long stages,long reads,long writes) {
        Use merge(Use other) {
            return new Use(resource,stages|other.stages,reads|other.reads,writes|other.writes);
        }
    }
    record Step(Use[] uses,boolean indirect) {}
    private record Key(int binding,String workspace) {}

    private final Map<Key,Integer> ids=new HashMap<>();
    private final Map<Integer,Integer> primary=new HashMap<>();
    private final PackSpec.Batch batch;
    private final Step[] steps;

    GraphAccess(PackSpec spec,GraphAccess previous) {
        // A hot reload retains the manifest and can reuse unmodified steps.
        if (previous!=null) ids.putAll(previous.ids);
        steps=new Step[spec.steps.length];
        batch=spec.data.batch;
        // Published histories are distinct allocations during the entire graph.
        // Only sampled and storage views of *current* have to be folded together.
        for (var t:spec.data.images) if (t.sampled>=0) primary.put(t.sampled,t.binding);
        for (var pass:spec.steps) if (pass.kind==Pass.Kind.batch) {
            var access=new Builder(pass);
            access.computeBuffer(batch.input());
            access.computeBuffer(batch.arena());
            access.finish();
        }
    }

    void reuse(int i,GraphAccess previous) { steps[i]=previous.steps[i]; }
    int size() { return ids.size(); }
    Step step(int pass) { return steps[pass]; }

    final class Builder {
        private final Pass pass;
        private final Map<Integer,Use> uses=new LinkedHashMap<>();
        boolean indirect;

        Builder(Pass pass) { this.pass=pass; }

        void add(int binding,long stages,long reads,long writes) {
            String space=null;
            if (batch!=null && (binding==batch.input() || binding==batch.arena())) {
                space=pass.workspace;
                if (space==null) throw new IllegalArgumentException(pass+" uses a batch buffer without a workspace");
            }
            var key=new Key(primary.getOrDefault(binding,binding),space);
            int id=ids.computeIfAbsent(key,k->ids.size());
            uses.merge(id,new Use(id,stages,reads,writes),Use::merge);
        }

        void computeBuffer(int binding) {
            add(binding,VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,VK_ACCESS_2_SHADER_STORAGE_READ_BIT,
                    VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT);
        }

        void shader(int binding,int type,int shader,long compiler,SpvcReflectedResource item) {
            long stage=switch(shader) {
                case VK_SHADER_STAGE_COMPUTE_BIT -> VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT;
                case VK_SHADER_STAGE_VERTEX_BIT -> VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT;
                case VK_SHADER_STAGE_FRAGMENT_BIT -> VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT;
                default -> throw new IllegalArgumentException("Unknown graph stage "+shader);
            };
            switch (type) {
                case VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER ->
                    add(binding,stage,VK_ACCESS_2_SHADER_SAMPLED_READ_BIT,0);
                case VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER -> {
                    boolean block=type==VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
                    boolean readOnly=decorated(compiler,item,block,SpvDecorationNonWritable);
                    boolean writeOnly=decorated(compiler,item,block,SpvDecorationNonReadable);
                    // Unqualified storage, including atomics, must allow both directions.
                    add(binding,stage,writeOnly?0:VK_ACCESS_2_SHADER_STORAGE_READ_BIT,
                            readOnly?0:VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT);
                }
                // Uniforms, model textures and the bound TLAS have no graph writer.
                // Host uploads and acceleration builds synchronize at their boundaries.
            }
        }

        void finish() { steps[pass.index]=new Step(uses.values().toArray(Use[]::new),indirect); }
    }

    private static boolean decorated(long compiler,SpvcReflectedResource item,boolean block,int flag) {
        if (spvc_compiler_has_decoration(compiler,item.id(),flag)) return true;
        if (!block) return false;
        // GLSL block qualifiers are usually emitted on members. One writable
        // member is sufficient to make the entire descriptor a potential writer.
        int type=item.base_type_id();
        int count=spvc_type_get_num_member_types(spvc_compiler_get_type_handle(compiler,type));
        for (int i=0;i<count;i++)
            if (!spvc_compiler_has_member_decoration(compiler,type,i,flag)) return false;
        return count>0;
    }
}
