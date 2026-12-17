package dev.voxel.terrain;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.device.GpuDevice;
import dev.voxel.mixin.MotionBuilderAccess;
import dev.voxel.mixin.MotionDrawAccess;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import net.minecraft.client.renderer.StagedVertexBuffer.Draw;
import net.minecraft.client.renderer.StagedVertexBuffer.ExecuteInfo;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer.Submit;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.system.MemoryUtil;

/** Tracks vanilla and Sodium model submissions before their transient vertex
 * slices are consumed. All state belongs to the render thread. */
public final class ActorMotion {
    public interface Identity {
        UUID voxel$uuid();
        void voxel$uuid(UUID value);
    }
    public record BlockOwner(long position, Object type) {}
    private record Layer(Object owner, Object model, Object type) {}
    private record Key(Layer layer, int occurrence) {}
    private record Range(Key key, int offset, int length) {}
    private static final int STRIDE = 36, LIMIT = 4 * 1024 * 1024;
    public static final ActorMotion INSTANCE = new ActorMotion();
    private final MotionHistory history = new MotionHistory();
    private final Map<Layer, Integer> counts = new HashMap<>();
    private final IdentityHashMap<Submit<?>, Key> owners = new IdentityHashMap<>();
    private final IdentityHashMap<Draw, List<Range>> ranges = new IdentityHashMap<>();
    private Object world, owner;
    private Vec3 eye;
    private Key model;
    private Draw drawing;
    private MotionBuilderAccess builder;
    private int offset, start;
    private final IdentityHashMap<GpuBuffer, GpuBufferSlice> streams = new IdentityHashMap<>();
    private int usedBytes;
    private boolean active;

    private ActorMotion() {}

    /** Call before LevelRenderer.submitFeatures. Pass null for a skipped render or a reset. */
    public void begin(Object level, Vec3 camera) {
        boolean continuous = !active && level != null && level == world && eye != null && eye.distanceToSqr(camera) < 16;
        end();
        world = level;
        Vec3 delta = continuous ? camera.subtract(eye) : Vec3.ZERO;
        history.begin(continuous, (float)delta.x, (float)delta.y, (float)delta.z);
        eye = camera;
        active = level != null;
    }

    public boolean active() { return active; }

    public Object push(Object token) {
        Object old = owner;
        owner = token;
        return old;
    }

    public void associate(Submit<?> submit) {
        if (!active || owner == null || submit.renderType().format() != DefaultVertexFormat.ENTITY
                || !DrawInputs.surface(submit.renderType().pipeline())
                || ActorPass.blended(submit.renderType().pipeline())) return;
        Layer layer = new Layer(owner, submit.model(), submit.renderType());
        owners.put(submit, new Key(layer, counts.merge(layer, 1, Integer::sum)));
    }

    public void startModel(Submit<?> submit) {
        model = owners.get(submit);
        drawing = null;
        builder = null;
    }

    public void bind(Draw draw, VertexConsumer consumer) {
        if (model == null) return;
        if (drawing != null || !(consumer instanceof MotionBuilderAccess b)
                || !(draw instanceof MotionDrawAccess d) || d.voxel$format() != DefaultVertexFormat.ENTITY) {
            model = null;
            return;
        }
        drawing = draw;
        builder = b;
        start = builder.voxel$count();
        offset = d.voxel$vertexCount() + start;
    }

    public void finishModel() {
        if (model != null && builder != null) {
            int n = builder.voxel$count() - start;
            if (n > 0 && (n & 3) == 0) {
                ranges.computeIfAbsent(drawing, k -> new ArrayList<>()).add(new Range(model, offset, n));
            }
        }
        drawing = null;
        builder = null;
        model = null;
    }

    public void upload(GpuDevice device, List<Draw> draws, GpuBuffer vbo, int vertexBytes) {
        if (!active || ranges.isEmpty()
                || DefaultVertexFormat.ENTITY.getVertexSize() != STRIDE) return;
        int bytes = (vertexBytes / STRIDE) * 8;
        if (bytes <= 0 || bytes > LIMIT - usedBytes) return;
        boolean relevant = false;
        for (Draw draw : draws) if (ranges.containsKey(draw)) {
            relevant = true;
            break;
        }
        if (!relevant) return;
        // Keep the auxiliary base vertex identical to the game's draw, even
        // when the same VBO contains multiple vertex formats. RenderPearl
        // retires this allocation with the commands that consume it.
        var upload = device.createCommandEncoder().transientMemory();
        try (var mapped = upload.allocateStaging(bytes, 8, GpuBuffer.USAGE_VERTEX)) {
            usedBytes += bytes;
            if (matchDraws(draws, mapped.data().order(ByteOrder.nativeOrder())))
                streams.put(vbo, mapped.slice());
        }
    }

    private boolean matchDraws(List<Draw> draws, ByteBuffer scratch) {
        int bytes = scratch.remaining();
        MemoryUtil.memSet(scratch, 0);
        boolean any = false;
        for (Draw draw : draws) {
            var spans = ranges.remove(draw);
            if (spans == null) continue;
            var d = (MotionDrawAccess) draw;
            if (d.voxel$vertexOffset() % STRIDE != 0) continue;
            int base = d.voxel$vertexOffset() / STRIDE;
            if (base+d.voxel$vertexCount() > bytes/8) continue;
            int sliceStart = 0, next = 0;
            for (var result : d.voxel$slices()) {
                var vertices = result.byteBuffer().order(ByteOrder.nativeOrder());
                int sliceEnd = sliceStart + result.size()/STRIDE;
                while (next < spans.size() && spans.get(next).offset() < sliceEnd) {
                    Range span = spans.get(next++);
                    if (span.offset() < sliceStart || span.offset()+span.length() > sliceEnd) continue;
                    any |= history.match(span.key(), vertices, span.offset()-sliceStart, span.length(), scratch, base+span.offset());
                }
                sliceStart = sliceEnd;
            }
        }
        return any;
    }

    public GpuBufferSlice stream(ExecuteInfo info) {
        return streams.get(info.vertexBuffer());
    }

    public void end() {
        streams.clear();
        usedBytes = 0;
        owner = model = null;
        drawing = null;
        builder = null;
        owners.clear();
        ranges.clear();
        counts.clear();
        active = false;
    }
}
