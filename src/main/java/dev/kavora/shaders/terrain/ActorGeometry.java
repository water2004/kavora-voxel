package dev.kavora.shaders.terrain;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import dev.kavora.shaders.mixin.MotionBuilderAccess;
import dev.kavora.shaders.mixin.MotionDrawAccess;
import dev.kavora.shaders.mixin.RenderTypeAccess;
import dev.kavora.shaders.vk.SceneSpec.Attribute;
import dev.kavora.shaders.world.SceneStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.renderer.StagedVertexBuffer.Draw;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.*;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.Item;

/** Render-thread snapshot of submitted surfaces, after model animation and batching.
 * A render type, a draw and an object are three different identities. */
public final class ActorGeometry {
    private static final int DRAW_BYTES=64, VERTEX_BYTES=36;
    final SceneStream data;
    final DrawAttributes attributes;
    private final ModelTextures textures;
    private final ByteBuffer scratch=ByteBuffer.allocate(DRAW_BYTES).order(ByteOrder.nativeOrder());
    private final SceneStream records=new SceneStream();
    enum Phase { WORLD, SECONDARY, HAND }
    private Phase phase;
    private static ActorGeometry current;
    private final IdentityHashMap<SubmitNode,Owner> owners=new IdentityHashMap<>();
    private final IdentityHashMap<Draw,List<Part>> batches=new IdentityHashMap<>();
    private final IdentityHashMap<VertexFormat,Layout> layouts=new IdentityHashMap<>();
    private Owner owner;
    private SubmitNode node;
    private int draws, vertices, triangles;

    ActorGeometry(boolean snapshot,List<Attribute> fields,ModelTextures textures) {
        data=snapshot ? new SceneStream() : null;
        this.textures=textures;
        attributes=fields.isEmpty()?null:new DrawAttributes(fields);
    }

    public int draws() { return draws; }
    public int vertices() { return vertices; }
    public int triangles() { return triangles; }

    public record Owner(int kind,int type,long lo,long hi,int item,int context) {
        private static final Owner NONE=new Owner(0,0,0,0,0,0);
        public static Owner entity(EntityRenderState state) {
            UUID uuid=((ActorMotion.Identity)state).voxel$uuid();
            return new Owner(1,state.entityType==null?0:id(BuiltInRegistries.ENTITY_TYPE.getKey(state.entityType)),
                    uuid==null?0:uuid.getLeastSignificantBits(),uuid==null?0:uuid.getMostSignificantBits(),0,0);
        }
        public static Owner block(BlockEntityRenderState state) {
            return new Owner(2,state.blockEntityType==null?0:id(BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(state.blockEntityType)),
                    state.blockPos.asLong(),0,0,0);
        }
        public Owner withItem(Item item,ItemDisplayContext display) {
            return new Owner(kind,type,lo,hi,id(BuiltInRegistries.ITEM.getKey(item)),display.getId());
        }
    }

    public interface ItemState { void voxel$item(Item item,ItemDisplayContext display); }

    public static ActorGeometry current() { return current; }

    static boolean auxiliary() { return current!=null && current.phase!=Phase.WORLD; }

    void begin() {
        clear();
        draws=vertices=triangles=0;
        records.reset();
        if (attributes!=null) attributes.clear();
        if (data!=null) {
            data.reset();
            data.append(16).putLong(0).putLong(0);
        }
    }

    void select(Phase phase) {
        current=this;
        clear();
        this.phase=phase;
    }

    public void finish() {
        end();
        if (data==null) return;
        if (draws!=0) data.append(records.bytes()).put(records.tail(0));
        data.tail(0).order(ByteOrder.nativeOrder()).putInt(draws).putInt(vertices).putInt(triangles).putInt(vertices*(VERTEX_BYTES/4));
    }

    public void end() {
        if (current==this) current=null;
        clear();
    }

    private void clear() {
        owner=Owner.NONE;
        node=null;
        owners.clear();
        batches.clear();
    }

    public Owner push(Owner next) {
        Owner before=owner;
        owner=next;
        return before;
    }
    public Owner owner() { return owner; }

    public void associate(SubmitNode submit) { owners.put(submit,owner); }
    public void writing(SubmitNode submit) { node=submit; }

    // Vertex offsets are in the final draw, across every restart of the shared
    // builder. A material switch can return to a previously started draw.
    private record Part(SubmitNode node,RenderType type,int first,PreparedRenderType material) {}
    public void bind(Draw draw,VertexConsumer consumer,RenderType type,PreparedRenderType material) {
        // Independent feature renderers can still use the game's batched
        // surface path without exposing per-node provenance.
        if ((data==null && attributes==null) || !(consumer instanceof MotionBuilderAccess b)) return;
        if (data!=null) textures.request(material);
        var parts=batches.computeIfAbsent(draw,k->new ArrayList<>());
        int first=((MotionDrawAccess)draw).voxel$vertexCount()+b.voxel$count();
        if (!parts.isEmpty()) {
            var last=parts.getLast();
            if (last.node==node && last.type==type && b.voxel$count()!=0) return;
            if (first==last.first) parts.removeLast();
        }
        parts.add(new Part(node,type,first,material));
    }

    private static int id(Identifier id) { return id==null?0:id.toString().hashCode(); }

    private static int feature(SubmitNode node) {
        return switch (node) {
            case ModelFeatureRenderer.Submit<?> m -> 1;
            case BlockModelFeatureRenderer.Submit b -> 2;
            case ItemFeatureRenderer.Submit i -> 3;
            case CustomFeatureRenderer.Submit c -> 4;
            case MovingBlockFeatureRenderer.Submit m -> 5;
            case null, default -> 0;
        };
    }

    private record Layout(int stride,int position,int color,int uv,int overlay,int light,int normal) {
        private static int offset(VertexFormat format,String name,GpuFormat expected) {
            var element=format.getElement(name);
            return element!=null && element.format()==expected?element.offset():-1;
        }
        Layout(VertexFormat f) {
            this(f.getVertexSize(),offset(f,"Position",GpuFormat.RGB32_FLOAT),offset(f,"Color",GpuFormat.RGBA8_UNORM),
                    offset(f,"UV0",GpuFormat.RG32_FLOAT),offset(f,"UV1",GpuFormat.RG16_SINT),
                    offset(f,"UV2",GpuFormat.RG16_SINT),offset(f,"Normal",GpuFormat.RGBA8_SNORM));
        }
        boolean packed() {
            return stride==VERTEX_BYTES && position==0 && color==12 && uv==16
                    && overlay==24 && light==28 && normal==32;
        }
        int mask() {
            return (color>=0?1:0)|(uv>=0?2:0)|(overlay>=0?4:0)|(light>=0?8:0)|(normal>=0?16:0);
        }
        void copy(ByteBuffer out,ByteBuffer src,int offset,int count) {
            for (int i=0,at=offset*stride;i<count;i++,at+=stride) {
                out.putLong(src.getLong(at+position)).putInt(src.getInt(at+position+8));
                out.putInt(color<0?-1:src.getInt(at+color)).putLong(uv<0?0:src.getLong(at+uv))
                        .putInt(overlay<0?0:src.getInt(at+overlay)).putInt(light<0?0:src.getInt(at+light))
                        .putInt(normal<0?0:src.getInt(at+normal));
            }
        }
    }

    // One staged buffer per prepared feature frame. Read before the game frees
    // its slices. The fast path copies the original entity vertex bytes intact.
    public void upload(List<Draw> order) {
        if (data!=null) textures.prepare();
        for (var draw:order) emit(draw,null);
    }

    public void upload(GpuDevice device,List<Draw> order,GpuBuffer vbo) {
        if (batches.isEmpty()) return;
        if (attributes==null) upload(order);
        else {
            if (data!=null) textures.prepare();
            attributes.upload(device,order,vbo,this::emit);
        }
    }

    private void emit(Draw draw,ByteBuffer stream) {
        var parts=batches.remove(draw);
        if (parts==null) return;
        var d=(MotionDrawAccess)draw;
        var layout=layouts.computeIfAbsent(d.voxel$format(),Layout::new);
        if (layout.position<0) return;
        int offset=0,next=0;
        for (var slice:d.voxel$slices()) {
            var src=slice.byteBuffer().order(ByteOrder.nativeOrder());
            int end=offset+slice.size()/layout.stride;
            while (next<parts.size() && parts.get(next).first<end) {
                var part=parts.get(next++);
                int stop=next<parts.size()?parts.get(next).first:d.voxel$vertexCount();
                int count=stop-part.first;
                if (stop>end || part.first<offset || !describe(part,count,layout.mask())) continue;
                if (stream!=null) attributes.fill(stream,part.first,count,draws,scratch);
                if (data!=null) {
                    var payload=data.append(Math.multiplyExact(count,VERTEX_BYTES));
                    if (layout.packed()) payload.put(src.slice((part.first-offset)*VERTEX_BYTES,count*VERTEX_BYTES));
                    else layout.copy(payload,src,part.first-offset,count);
                }
            }
            offset=end;
        }
    }

    private boolean describe(Part part,int count,int attributes) {
        var type=part.type;
        int topology=switch (type.primitiveTopology()) {
            case TRIANGLES -> 1;
            case QUADS -> 2;
            case TRIANGLE_STRIP -> 3;
            case TRIANGLE_FAN -> 4;
            default -> 0;
        };
        if (topology==0 || count<3 || (topology==1 && count%3!=0) || (topology==2 && count%4!=0)) return false;
        var source=owners.getOrDefault(part.node,Owner.NONE);
        var p=type.pipeline();
        var setup=((RenderTypeAccess)type).voxel$setup();
        var base=((RenderTypeAccess.Setup)(Object)setup).voxel$bindings().get("Sampler0");
        var texture=base instanceof RenderTypeAccess.Binding binding?binding.voxel$location():null;
        String cutoff=p.getShaderDefines().values().get("ALPHA_CUTOUT");
        float alpha=0;
        if (cutoff!=null) {
            try { alpha=Float.parseFloat(cutoff); } catch (NumberFormatException ignored) { alpha=-1; }
        }
        int flags=(type.hasBlending()?1:0)|(p.isCull()?2:0)|(type.isOutline()?4:0)
                |(cutoff!=null?8:0)|(phase==Phase.SECONDARY?16:0)|(feature(part.node)<<8)|(attributes<<16);
        var out=scratch.clear();
        out.putInt(vertices).putInt(count).putInt(triangles).putInt(topology);
        out.putInt(source.kind).putInt(source.type).putInt(source.item).putInt(source.context);
        out.putLong(source.lo).putLong(source.hi);
        out.putInt(id(texture)).putInt(id(p.getLocation())).putInt(flags).putFloat(alpha);
        if (data!=null) {
            var record=records.append(DRAW_BYTES+textures.bytes()).put(out.flip());
            textures.write(record,part.material);
        }
        draws++;
        vertices+=count;
        triangles+=topology==1?count/3:topology==2?count/2:count-2;
        return true;
    }
}
