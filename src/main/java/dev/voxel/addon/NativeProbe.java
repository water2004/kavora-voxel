package dev.voxel.addon;

import java.io.IOException;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import static java.lang.foreign.ValueLayout.*;

/** FFM owns the module and temporary arguments. No per-frame lookups, JNI,
 * global DLL search paths or device ownership on the SDK side. */
final class NativeProbe {
    private static final FunctionDescriptor PROBE = FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT);
    private final MethodHandle probe;
    private final SymbolLookup library;
    private final Arena scope;
    private final MemorySegment host;

    record Host(long instance, long gpu, long device, long getDeviceProc, int apiVersion,
                Set<String> instanceExtensions, Set<String> deviceExtensions) {}

    NativeProbe(Arena scope, NativePack pack, Host handles) throws IOException {
        this.scope = scope;
        library = SymbolLookup.libraryLookup(pack.library(), scope);
        var symbol = library.find("kv_probe_v1").orElseThrow(() -> new IOException("Missing kv_probe_v1 ABI"));
        probe = Linker.nativeLinker().downcallHandle(symbol, PROBE);
        host = marshal(scope, pack, handles);
    }

    static MemorySegment marshal(Arena scope, NativePack pack, Host handles) {
        var directory = scope.allocateFrom(pack.library().getParent().toString(),
                NativePack.platform().startsWith("windows-") ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_8);
        // Host in native/probe.hpp starts with borrowed pointers, then uint64_t apiVersion.
        MemorySegment[] fields = {
                MemorySegment.ofAddress(handles.instance), MemorySegment.ofAddress(handles.gpu),
                MemorySegment.ofAddress(handles.device), MemorySegment.ofAddress(handles.getDeviceProc),
                directory, names(scope, handles.instanceExtensions), names(scope, handles.deviceExtensions) };
        long versionOffset = fields.length * ADDRESS.byteSize();
        var host = scope.allocate(versionOffset + Long.BYTES, Long.BYTES);
        for (int i = 0; i < fields.length; i++) host.setAtIndex(ADDRESS, i, fields[i]);
        host.set(JAVA_LONG, versionOffset, Integer.toUnsignedLong(handles.apiVersion));
        return host;
    }

    private static MemorySegment names(Arena scope, Set<String> names) {
        return names == null ? MemorySegment.NULL : scope.allocateFrom("\n" + String.join("\n", names) + "\n");
    }

    // The base ABI produces exactly one intermediate. Indexed generation
    // requires both a device-specific count and an indexed dispatch.
    int maxGenerated() {
        var query = library.find("kv_max_generated_v1");
        if (query.isEmpty() || library.find("kv_interpolate_v1").isEmpty()) return 1;
        try {
            var limit = Linker.nativeLinker().downcallHandle(query.get(), FunctionDescriptor.of(JAVA_INT, ADDRESS));
            int count = (int)limit.invokeExact(host);
            return count >= 0 && count < Integer.MAX_VALUE ? count : 0;
        } catch (Error fatal) {
            throw fatal;
        } catch (Throwable e) {
            dev.voxel.KavoraVoxel.LOG.warn("Could not query indexed frame generation",e);
            return 1;
        }
    }

    AddonSupport.Result inspect(int effect) throws IOException {
        int result;
        MemorySegment text;
        try {
            int size = 512;
            do {
                text = scope.allocate(size);
                result = (int)probe.invokeExact(host, effect, text, size);
                if (result < 0 && -result <= size) throw new IOException("Invalid native response size");
                size = -result;
            } while (result < 0);
        } catch (Error fatal) {
            throw fatal;
        } catch (Throwable e) {
            throw new IOException("Native SDK query failed", e);
        }
        var state = switch (result) {
            case 0 -> AddonSupport.Status.FOUND;
            case 1 -> AddonSupport.Status.UNSUPPORTED;
            case 2 -> AddonSupport.Status.REQUIRES_EXTENSIONS;
            case 3 -> AddonSupport.Status.UNAVAILABLE;
            case 5 -> AddonSupport.Status.REQUESTED;
            default -> AddonSupport.Status.ERROR;
        };
        return new AddonSupport.Result(state, text.getString(0));
    }
}
