package dev.kavora.shaders.vk;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;

/** Offline only. Neither this tool nor the model reader ships in the client. */
public final class BuildAssets {
    public static void main(String[] args) throws IOException {
        Path root=Path.of(args[0]), out=Path.of(args[1]);
        Path textures=Files.createDirectories(out.resolve("textures"));
        Files.write(textures.resolve("shadow.rg8"),ShadowNoise.generate());
        CloudFields.generate(root,textures);
        var model=new CloudModel(root.resolve("sky/clouds/transport.bin"));
        Files.write(textures.resolve("weights.bin"),model.weights);
        var program=model.program();
        program.plan(1279,719,0);
        Files.writeString(Files.createDirectories(out.resolve("graph")).resolve("inference.json"),
                new com.google.gson.Gson().toJson(program));
        CompileShaders.validate(PackSpec.manifest(root),program);
    }
}
