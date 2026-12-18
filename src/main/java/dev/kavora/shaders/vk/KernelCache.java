package dev.kavora.shaders.vk;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import net.fabricmc.loader.api.FabricLoader;

import static dev.kavora.shaders.KavoraShaders.LOG;

/** Only cache locally compiled code. One replaceable entry per pass. A change
 * to a shared include, variant, format or compiler options invalidates the key. */
final class KernelCache {
    private final Path folder;
    private final MessageDigest sha;
    private final ShaderCompiler compiler;
    private boolean writable=true;
    private int hits;

    KernelCache(PackSpec pack,ShaderCompiler compiler) {
        this.compiler=compiler;
        folder=FabricLoader.getInstance().getGameDir().resolve(".cache/kavora/shaders").resolve(pack.id);
        try { sha=MessageDigest.getInstance("SHA-256"); }
        catch(NoSuchAlgorithmException e) { throw new AssertionError(e); }
        try { Files.createDirectories(folder); }
        catch(IOException e) { disable(e); }
    }

    int hits() { return hits; }
    private void disable(IOException e) {
        writable=false;
        LOG.warn("Shader cache unavailable at {}",folder,e);
    }

    byte[] compile(Pass pass,ShaderSources.Source source) {
        Path file=folder.resolve(pass.name+"."+source.stage()+".cache");
        byte[] key=sha.digest(("v2-vulkan12-perf-"+source.stage()+"\n"+source.text()).getBytes(StandardCharsets.UTF_8));
        if(writable && Files.isRegularFile(file)) {
            try {
                var bytes=Files.readAllBytes(file);
                if (bytes.length>=84 && bytes.length%4==0 && Arrays.equals(bytes,0,32,key,0,32)) {
                    byte[] code=Arrays.copyOfRange(bytes,64,bytes.length);
                    if (Arrays.equals(bytes,32,64,sha.digest(code),0,32)) {
                        hits++;
                        return code;
                    }
                }
            } catch(IOException e) { LOG.debug("Recompiling {}",pass.name,e); }
        }
        var code=compiler.compile(source);
        if(writable) {
            var data=ByteBuffer.allocate(64+code.length).put(key).put(sha.digest(code)).put(code);
            try {
                var tmp=Files.createTempFile(folder,"compiled-",".tmp");
                try {
                    Files.write(tmp,data.array());
                    Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
                } finally { Files.deleteIfExists(tmp); }
            } catch(IOException e) { disable(e); }
        }
        return code;
    }
}
