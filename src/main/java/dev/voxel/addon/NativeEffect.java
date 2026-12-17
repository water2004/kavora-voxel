package dev.voxel.addon;

import java.io.IOException;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.lwjgl.vulkan.VkDevice;
import static java.lang.foreign.ValueLayout.*;

/** A single SDK context. The caller retires it on the queue's completion fence.
 * No downcall may retain a pointer to the per-frame arguments. */
public final class NativeEffect implements AutoCloseable {
    private final Arena scope = Arena.ofShared();
    private final MethodHandle activate, record, interpolate, destroy;
    private final MemorySegment session, frame;
    public final int width, height;
    public final String name;
    private final ByteBuffer packet;
    private long sequence;

    public NativeEffect(VkDevice device, long commands, int provider, boolean generation, int quality,
                        int w, int h, int renderWidth, int renderHeight) throws IOException {
        name = AddonSupport.provider(provider) + (generation ? " FG" : " SR");
        try {
            var pack = AddonSupport.pack(AddonSupport.provider(provider));
            var lib = SymbolLookup.libraryLookup(pack.library(), scope);
            var gpu = device.getPhysicalDevice();
            var host = NativeProbe.marshal(scope, pack, new NativeProbe.Host(gpu.getInstance().address(),
                    gpu.address(), device.address(), device.getCapabilities().vkGetDeviceProcAddr,
                    gpu.getInstance().getCapabilities().apiVersion, null, null));
            var linker = Linker.nativeLinker();
            var create = linker.downcallHandle(lib.findOrThrow("kv_prepare_v1"),
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_LONG, ADDRESS));
            activate = linker.downcallHandle(lib.findOrThrow("kv_activate_v1"),
                    FunctionDescriptor.of(JAVA_INT, ADDRESS));
            record = linker.downcallHandle(lib.findOrThrow("kv_record_v1"),
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
            interpolate = generation ? lib.find("kv_interpolate_v1").map(symbol -> linker.downcallHandle(symbol,
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT))).orElse(null) : null;
            destroy = linker.downcallHandle(lib.findOrThrow("kv_destroy_v1"),
                    FunctionDescriptor.ofVoid(ADDRESS));
            var cfg = scope.allocateFrom(JAVA_INT, generation ? 2 : 1, quality, w, h, renderWidth, renderHeight);
            var result = scope.allocate(ADDRESS);
            frame = scope.allocate(432, 8);
            packet = frame.asByteBuffer().order(ByteOrder.nativeOrder());
            check((int)create.invokeExact(host, cfg, commands, result), "create");
            session = result.get(ADDRESS, 0);
            width = cfg.getAtIndex(JAVA_INT, 4);
            height = cfg.getAtIndex(JAVA_INT, 5);
            if (width <= 0 || height <= 0 || width > w || height > h) {
                destroy.invokeExact(session);
                throw new IOException("Invalid " + name + " input extent " + width + "x" + height);
            }
        } catch (Throwable failure) {
            scope.close();
            if (failure instanceof VirtualMachineError e) throw e;
            throw new IOException(name + " initialization failed", failure);
        }
    }

    public void activate() throws IOException {
        try {
            check((int)activate.invokeExact(session), "activate");
        } catch (Throwable failure) {
            if (failure instanceof Error error) throw error;
            throw new IOException(name + " activation failed",failure);
        }
    }

    public ByteBuffer begin(long commandBuffer, boolean reset) {
        return packet.clear().putLong(commandBuffer).putLong(++sequence).putInt(reset || sequence == 1 ? 1 : 0);
    }

    /** All indices of a pair share one packet and one real-frame sequence number. */
    public void dispatch(int count, int index) throws IOException {
        if (packet.position() != frame.byteSize()) throw new IllegalStateException("Invalid native frame layout");
        try {
            if (count == 1) check((int)record.invokeExact(session, frame), "dispatch");
            else {
                if (interpolate == null) throw new IOException("No indexed interpolation entry point");
                check((int)interpolate.invokeExact(session, frame, count, index), "interpolation");
            }
        } catch (Throwable failure) {
            if (failure instanceof Error error) throw error;
            throw new IOException(name + " recording failed", failure);
        }
    }

    private void check(int result, String operation) throws IOException {
        if (result != 0) throw new IOException(name + " " + operation + " returned 0x" + Integer.toHexString(result));
    }

    @Override public void close() {
        try {
            destroy.invokeExact(session);
        } catch (Throwable failure) {
            throw new IllegalStateException("Failed to release " + name, failure);
        } finally {
            scope.close();
        }
    }
}
