package dev.kavora.shaders.shader.pack;

import org.lwjgl.sdl.SDL_DialogFileCallback;
import org.lwjgl.sdl.SDL_DialogFileFilter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.lwjgl.sdl.SDLDialog.*;
import static org.lwjgl.sdl.SDLError.SDL_GetError;
import static org.lwjgl.system.MemoryUtil.*;

/** One modal picker per game window. SDL may deliver its result on a native thread. */
final class SettingsDialog {
    private SettingsDialog() {}
    private static final AtomicReference<CompletableFuture<Path>> pending=new AtomicReference<>();
    private static final SDL_DialogFileCallback callback=SDL_DialogFileCallback.create((user,files,index)->{
        var result=pending.getAndSet(null);
        if (result==null) return;
        try {
            if (files==NULL) throw new IOException(SDL_GetError());
            long first=memGetAddress(files);
            result.complete(first==NULL ? null : Path.of(memUTF8(first)));
        } catch (IOException | RuntimeException e) { result.completeExceptionally(e); }
    });

    static CompletableFuture<Path> choose(long window,Path folder,boolean exporting) {
        var result=new CompletableFuture<Path>();
        if (!pending.compareAndSet(null,result))
            return CompletableFuture.failedFuture(new IOException("Another file picker is open"));
        var name=memUTF8("Kavora");
        var extension=memUTF8("json");
        var filter=SDL_DialogFileFilter.calloc(1).name(name).pattern(extension);
        result.whenComplete((value,error)->{
            filter.free();
            memFree(extension);
            memFree(name);
        });
        try {
            if (exporting) SDL_ShowSaveFileDialog(callback,NULL,window,filter,folder.resolve("preset.kavora.json").toString());
            else SDL_ShowOpenFileDialog(callback,NULL,window,filter,folder+java.io.File.separator,false);
        } catch (RuntimeException e) {
            pending.compareAndSet(result,null);
            result.completeExceptionally(e);
        }
        return result;
    }

    static Path exportPath(Path file,Path settings) throws IOException {
        var path=file.toAbsolutePath().normalize();
        String suffix=".kavora.json";
        String lower=path.toString().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".kavora.settings.json")) suffix=".settings.json";
        if (!lower.endsWith(suffix)) {
            path=path.resolveSibling(path.getFileName()+suffix);
            if (Files.exists(path)) throw new IOException("Select the existing file to confirm replacement");
        }
        String name=path.getFileName().toString();
        var sibling=path.resolveSibling(name.substring(0,name.length()-suffix.length()));
        if (path.equals(settings) || Files.exists(sibling) && Files.isSameFile(settings.getParent(),path.getParent()))
            throw new IOException("Use Apply for live settings");
        return path;
    }
}
