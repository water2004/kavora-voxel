package dev.kavora.shaders.vk;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;

import static dev.kavora.shaders.vk.PackSpec.Usage;

/** A draw reads named streams and addresses images by their primary binding.
 * Validation has no side effects. Only the image declaration assigns usages. */
final class GraphicsState {
    enum Topology { points, lines, lineStrip, triangles, triangleStrip, triangleFan }
    enum Cull { none, front, back }
    enum Front { clockwise, counterclockwise }
    enum Compare { never, less, equal, lessEqual, greater, notEqual, greaterEqual, always }
    enum Blend { replace, alpha, premultiplied, additive, multiply }
    enum Load { clear, load, discard }
    enum Rate { vertex, instance }
    enum VertexFormat {
        float1(4), float2(8), float3(12), float4(16), uint(4), uint2(8), uint3(12), uint4(16),
        unorm8x4(4), snorm8x4(4), half2(4), half4(8);
        final int bytes;
        VertexFormat(int bytes) { this.bytes=bytes; }
    }
    record Attribute(int location,int offset,VertexFormat format) {}
    record Stream(int buffer,int stride,int offset,Rate rate,Attribute[] attributes) {}

    static final class Color {
        int target=-1;
        Load load=Load.clear;
        double[] clear={0,0,0,0};
        Blend blend=Blend.replace;
        String mask="rgba";
    }
    static final class Depth {
        int target=-1;
        Load load=Load.clear;
        float clear=1;
        Compare compare=Compare.less;
        boolean write=true;
    }

    String[] viewport={};
    Topology topology=Topology.triangles;
    Cull cull=Cull.none;
    Front front=Front.counterclockwise;
    Color[] colors={};
    Depth depth;
    Stream[] streams={};

    boolean conflicts(PackSpec.Resources resources,int binding) {
        if (depth!=null && (depth.target==binding || resources.image(depth.target).sampled==binding)) return true;
        for (var c:colors) if (c.target==binding || resources.image(c.target).sampled==binding) return true;
        return false;
    }

    void validate(String name,PackSpec.Resources resources) throws IOException {
        if (viewport==null || viewport.length!=0 && viewport.length!=4)
            throw new IOException("Expected viewport [x,y,width,height] in "+name);
        if (topology==null || cull==null || front==null || colors==null || streams==null ||
                colors.length==0 && depth==null)
            throw new IOException("Incomplete graphics state in "+name);
        var seen=new HashSet<Integer>();
        for(var color:colors) {
            if (color==null) throw new IOException("Missing color attachment in "+name);
            var target=resources.image(color.target);
            if (color.load==null || color.blend==null || color.clear==null || color.clear.length!=4 || color.mask==null ||
                    !color.mask.matches("r?g?b?a?") || resources.presentation.resolved(color.target) || !seen.add(color.target) || !target.usage.contains(Usage.color)
                    || target.format.integer && color.blend!=Blend.replace)
                throw new IOException("Invalid color attachment "+color.target+" in "+name);
            for (double x:color.clear) {
                if (target.format.integer ? (x<0 || x>0xffffffffL || x!=Math.rint(x)) : !Float.isFinite((float)x))
                    throw new IOException("Invalid clear value for "+color.target+" in "+name);
            }
        }
        if (depth!=null && (depth.load==null || depth.compare==null || !(depth.clear>=0 && depth.clear<=1)
                || !resources.image(depth.target).usage.contains(Usage.depth)))
            throw new IOException("Invalid depth attachment in "+name);
        var locations=new HashSet<Integer>();
        for (var stream:streams) {
            if (stream.stride<=0 || stream.offset<0 || stream.rate==null || stream.attributes==null ||
                    (Arrays.stream(resources.buffers).noneMatch(b->b.binding()==stream.buffer && b.vertex()) &&
                     resources.imports.values().stream().noneMatch(b->b.binding()==stream.buffer && b.vertex())))
                throw new IOException("Invalid vertex stream "+stream.buffer+" in "+name);
            for(var a:stream.attributes) {
                if (a.format==null || a.offset<0 || a.offset>stream.stride-a.format.bytes ||
                        a.location<0 || !locations.add(a.location))
                    throw new IOException("Invalid vertex attribute "+a.location+" in "+name);
            }
        }
    }
}
