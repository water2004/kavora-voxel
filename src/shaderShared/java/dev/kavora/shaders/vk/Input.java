package dev.kavora.shaders.vk;

import dev.kavora.shaders.vk.PackSpec.Port;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/** Typed host endpoints. Names in the pack are local aliases, independent of these paths. */
public record Input(String path,Port port) {
    private static final Map<String,Input> fixed=new HashMap<>();
    private static Input define(String path,Port type) {
        var input=new Input(path,type);
        if (fixed.putIfAbsent(path,input)!=null) throw new IllegalStateException(path);
        return input;
    }

    public static final Input color=define("view.color",Port.sampler);
    public static final Input depth=define("view.depth",Port.sampler);
    public static final Input opaqueDepth=define("opaque.depth",Port.sampler);
    public static final Input opaqueColor=define("opaque.color",Port.sampler);
    public static final Input forwardColor=define("forward.color",Port.sampler);
    public static final Input forwardDepth=define("forward.depth",Port.sampler);
    public static final Input atlas=define("game.blocks",Port.sampler);
    public static final Input shadowView=define("shadow.view",Port.uniform);
    public static final Input actorDepth=define("shadow.depth",Port.sampler);
    public static final Input labIndex=define("game.labIndex",Port.sampler);
    public static final Input cells=define("world.cells",Port.buffer);
    public static final Input states=define("world.states",Port.buffer);
    public static final Input blockGeometry=define("world.geometry",Port.buffer);
    public static final Input region=define("world.region",Port.buffer);
    public static final Input precipitation=define("world.precipitation",Port.buffer);
    public static final Input mesh=define("terrain.mesh",Port.buffer);
    public static final Input meshChanges=define("terrain.changes",Port.buffer);
    public static final Input distant=define("terrain.octree",Port.buffer);
    public static final Input models=define("terrain.instances",Port.buffer);
    public static final Input actors=define("scene.actors",Port.buffer);
    public static final Input hands=define("scene.hands",Port.buffer);
    public static final Input handColor=define("hand.color",Port.sampler);
    public static final Input handDepth=define("hand.depth",Port.sampler);
    public static final Input lights=define("scene.lights",Port.buffer);
    public static final Input acceleration=define("ray.scene",Port.acceleration);
    public static final Input raySections=define("ray.sections",Port.buffer);
    public static final Input hdr=define("present.hdr",Port.storage);
    public static final Input frameDepth=define("present.depth",Port.storage);
    public static final Input motion=define("present.motion",Port.storage);
    public static final Input reactive=define("present.reactive",Port.storage);
    public static final Input camera=define("frame.camera",Port.uniform);

    public static final Input environment=define("frame.environment",Port.uniform);
    public static final Input weatherColumns=define("scene.precipitation",Port.buffer);
    public static final Input sceneParameters=define("pack.sceneParameters",Port.uniform);
    public static final Input parameters=define("pack.parameters",Port.uniform);

    boolean captured() {
        return this==opaqueColor || this==opaqueDepth || this==forwardColor || this==forwardDepth ||
                this==handColor || this==handDepth || this==actorDepth || this==labIndex || path.startsWith("attachment.");
    }

    static boolean standard(Input input) { return fixed.containsKey(input.path); }

    static Input resolve(String path,SceneSpec scene) throws IOException {
        var input=fixed.get(path);
        if (input!=null) return input;
        if (path.startsWith("attachment.") && scene!=null && scene.attachments.containsKey(path.substring("attachment.".length())))
            return new Input(path,Port.sampler);
        if (path.matches("texture:[a-z0-9_.-]+:[a-z0-9_./-]+") && !path.contains(".."))
            return new Input(path,Port.sampler);
        throw new IOException("Unknown resource "+path);
    }
}
