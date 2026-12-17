package dev.voxel.vk;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Fixed topology, packed weights, and a tensor arena sized to the current view. */
final class CloudModel {
    enum Op {
        PREPARE, CONV16, CONV32, CONV48, CONV64, TRANSFORM, ATTENTION, FINISH;

        int channels() {
            return switch (this) {
                case CONV16 -> 16;
                case CONV32 -> 32;
                case CONV48 -> 48;
                case CONV64 -> 64;
                default -> 0;
            };
        }
        String shader() {
            return channels()==0 ? name().toLowerCase(Locale.ROOT) : "convolve";
        }
    }

    private record Slot(int divisor, int vectors) {}
    private record Layer(Op op, int references, int[] args) {}
    record Job(Op op, int x, int y, int z, int[] args) {}
    record Plan(long arenaBytes, long inputBytes, Job[] jobs) {}

    private final Slot[] slots;
    private final Layer[] layers;
    final byte[] weights;

    CloudModel() throws IOException {
        try (var stream = CloudModel.class.getResourceAsStream("/sky/clouds/transport.bin")) {
            if (stream==null) throw new IOException("Missing cloud model");
            var data=ByteBuffer.wrap(stream.readAllBytes()).order(ByteOrder.LITTLE_ENDIAN);
            if (data.getInt()!=0x324e564b) throw new IOException("Invalid cloud model header");
            slots=new Slot[data.getInt()];
            layers=new Layer[data.getInt()];
            weights=new byte[data.getInt()];
            for (int i=0;i<slots.length;i++) slots[i]=new Slot(data.getInt(),data.getInt());
            byte[] name=new byte[16];
            for (int i=0;i<layers.length;i++) {
                data.get(name);
                var op=Op.valueOf(new String(name,StandardCharsets.US_ASCII).trim().toUpperCase(Locale.ROOT));
                int mask=data.getInt();
                int[] args=new int[16];
                for (int j=0;j<args.length;j++) args[j]=data.getInt();
                layers[i]=new Layer(op,mask,args);
            }
            data.get(weights);
            if (data.hasRemaining() || (weights.length&15)!=0) throw new IOException("Invalid cloud weights");
        }
    }

    Plan plan(int width, int height, boolean panorama) {
        // One prediction per input ray. Keep one convolution tap of
        // context even if the grid already fits all six reductions.
        final int alignment=1<<6;
        int w=Math.ceilDiv(width+2,alignment)*alignment;
        int h=Math.ceilDiv(height+2,alignment)*alignment;
        // Each uvec4 stores eight channels. One texel of zero padding
        // surrounds every feature map, including the last strided load.
        long cursor=weights.length/16;
        int[] offsets=new int[slots.length];
        for(int i=0;i<slots.length;i++) {
            Slot s=slots[i];
            offsets[i]=Math.toIntExact(cursor);
            long pitch=Math.ceilDiv(w/s.divisor,32)*32L+2;
            cursor+=pitch*(h/s.divisor+2)*s.vectors;
        }
        Job[] jobs=new Job[layers.length];
        for(int i=0;i<layers.length;i++) {
            Layer layer=layers[i];
            int[] p=layer.args.clone();
            int div=slots[p[2]].divisor;
            p[0]=w/div;
            p[1]=h/div;
            for(int mask=layer.references;mask!=0;mask&=mask-1) {
                int index=Integer.numberOfTrailingZeros(mask);
                p[index]=offsets[p[index]];
            }
            Op op=layer.op;
            if(op==Op.PREPARE || op==Op.FINISH) {
                p[3]=width; p[4]=height; p[5]=panorama ? 1 : 0;
                p[6]=(w-width)/2; p[7]=(h-height)/2;
            }
            int x=op==Op.FINISH ? width : p[0];
            int y=op==Op.FINISH ? height : p[1];
            int tile=op==Op.ATTENTION ? p[4] : 8;
            boolean conv=op.channels()!=0;
            jobs[i]=new Job(op,Math.ceilDiv(x,conv ? 16 : tile),Math.ceilDiv(y,conv ? 1 : tile),
                             op==Op.ATTENTION ? 2 : 1,p);
        }
        // A shared visibility mask, twelve FP16 features and two FP16
        // outputs per layer. The two projections have separate lifetimes.
        return new Plan(cursor*16,4+2L*28*width*height,jobs);
    }
}
