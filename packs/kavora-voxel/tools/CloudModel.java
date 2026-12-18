package dev.kavora.shaders.vk;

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

    private final Slot[] slots;
    private final Layer[] layers;
    final byte[] weights;

    CloudModel(java.nio.file.Path file) throws IOException {
        try (var stream = java.nio.file.Files.newInputStream(file)) {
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

    // The KVN exporter uses offsets in uvec4 units. Resolve layer
    // references here, leaving the runtime only resize-time arithmetic.
    BatchProgram program() {
        var vars=new java.util.LinkedHashMap<String,String>();
        vars.put("width","ceil((w+2)/64)*64");
        vars.put("height","ceil((h+2)/64)*64");
        vars.put("offset0",Integer.toString(weights.length/16));
        for (int i=0;i<slots.length;i++) {
            var s=slots[i];
            vars.put("offset"+(i+1),"offset"+i+"+(ceil(width/"+s.divisor+"/32)*32+2)*(height/"+s.divisor+"+2)*"+s.vectors);
        }
        var ops=java.util.Arrays.stream(Op.values()).map(op ->
                new BatchProgram.Kernel("inference/"+op.shader()+".comp",op.channels())).toArray(BatchProgram.Kernel[]::new);
        var jobs=new java.util.ArrayList<BatchProgram.Command>();
        for (int layer=0;layer<2;layer++) for (var job:layers) {
            var op=job.op;
            int div=slots[job.args[2]].divisor;
            String[] p=java.util.Arrays.stream(job.args).mapToObj(Integer::toString).toArray(String[]::new);
            p[0]="width/"+div;
            p[1]="height/"+div;
            for(int mask=job.references;mask!=0;mask&=mask-1) {
                int index=Integer.numberOfTrailingZeros(mask);
                p[index]="offset"+p[index];
            }
            if(op==Op.PREPARE || op==Op.FINISH) {
                p[3]="w"; p[4]="h"; p[5]="mode"; p[6]="(width-w)/2"; p[7]="(height-h)/2";
            }
            p[13]=Integer.toString(layer);
            String x=op==Op.FINISH ? "w" : p[0];
            String y=op==Op.FINISH ? "h" : p[1];
            String tile=op==Op.ATTENTION ? p[4] : "8";
            var groups=new String[]{x+"/"+(op.channels()!=0?"16":tile),y+"/"+(op.channels()!=0?"1":tile),
                    op==Op.ATTENTION?"2":"1"};
            jobs.add(new BatchProgram.Command(op.ordinal(),groups,p));
        }
        return new BatchProgram("textures/weights.bin",vars,"offset"+slots.length+"*16","4+56*w*h",
                ops,jobs.toArray(BatchProgram.Command[]::new));
    }
}
