package dev.voxel.vk;

import java.nio.ByteBuffer;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import dev.voxel.vk.Expressions.Value;

/** Sizes, dispatch conditions and per-producer history for the Voxel frame. */
public final class GraphPlan {
    public final RenderLayout spec;
    public final Expressions vars=new Expressions();
    public final FrameState frame;
    final Operation[] operations;
    final List<String> timeline;
    final Value enableBatch;
    record Workspace(Value[] size,Value clear) {}
    final Map<String,Workspace> spaces=new java.util.LinkedHashMap<>();
    final Map<Integer,Value> bufferSizes=new java.util.LinkedHashMap<>();
    final Target[] targets;
    private final Operation ridge;
    private int epoch;

    private void facts(String names) { for (String name:names.split(" ")) vars.declare(name); }

    public GraphPlan(RenderLayout spec) {
        this.spec=spec;
        frame=new FrameState(spec.controls);
        facts("w h outW outH daylight end nether regionPages worldPages trace horizon cw ch sw sh px py sunY lightAngle ridgeAngle");
        facts("cloudScroll cloudRelight cloudW cloudH");
        facts("stride updateMap radius weatherWidth particleRadius weatherColumns lab exports fresh distantDirty regionChanges "+
              "regionMoved voxelEpoch worldGeneration actorTriangles stateCount geometryWords changedSections surfaceInstances terrainEpoch matrix rays");
        vars.set("regionPages",spec.region.pages());
        vars.set("worldPages",spec.sections.pages());
        for (var option:spec.controls.options) {
            vars.declare(option.key());
            vars.set(option.key(),option.initial());
        }
        operations=new Operation[spec.steps.length];
        var workspaceSizes=new java.util.HashMap<String,Value[]>();
        if (spec.hasBatch()) spec.data.batch.spaces().forEach((key,space)->workspaceSizes.put(key,vars.compile(space.size())));
        enableBatch=vars.compile(spec.hasBatch()?spec.data.batch.when():"0");
        targets=java.util.Arrays.stream(spec.data.images).map(Target::new).toArray(Target[]::new);

        for (var b:spec.data.buffers) if (b.file()==null)
            bufferSizes.put(spec.slot(b.binding()),vars.compile(b.bytes()));
        if (spec.hasBatch()) spec.data.batch.spaces().forEach((key,space)->
                spaces.put(key,new Workspace(workspaceSizes.get(key),vars.compile(space.clear()))));
        var order=new ArrayList<String>();
        for (var pass:spec.steps) {
            operations[pass.index]=new Operation(pass);
            order.add(pass.name);
        }
        timeline=List.copyOf(order);
        ridge=operation("ridge");
    }

    Operation operation(String name) {
        for (var op:operations) if (op.pass.name.equals(name)) return op;
        throw new IllegalArgumentException("Unknown operation "+name);
    }

    void prepare(boolean fresh,boolean dirty,boolean matrix,ByteBuffer destination) {
        for (var op:operations) {
            op.executed=false;
            if (fresh) op.invalidate();
        }
        boolean rayHistory=false;
        for (var t:targets) if ("rayHistory".equals(t.image.valid)) rayHistory=t.published;
        if (dirty) epoch++;
        vars.set("fresh",fresh);
        vars.set("distantDirty",dirty);
        vars.set("terrainEpoch",epoch);
        vars.set("matrix",matrix);
        vars.set("rays",false);
        frame.write(vars,destination,fresh,matrix,rayHistory);
    }

    void commit() {
        if (ridge.executed) vars.set("ridgeAngle",vars.get("lightAngle"));
        frame.commit();
    }

    final class Target {
        final RenderLayout.Image image;
        final Value[] size;
        final Value when;
        final Pass publisher;
        boolean published;
        int w,h,d;
        Target(RenderLayout.Image image) {
            this.image=image;
            publisher=image.publish==null?null:java.util.Arrays.stream(spec.steps)
                    .filter(pass->pass.name.equals(image.publish)).findFirst().orElseThrow();
            size=vars.compile(image.size);
            when=vars.compile(image.when);
        }
        boolean update(boolean reconstruct) {
            boolean on=when.test() && !(spec.data.presentation.resolved(image.binding) && reconstruct);
            int x=on?size[0].size():0, y=on?size[1].size():0, z=on&&size.length==3?size[2].size():1;
            boolean dirty=x!=w || y!=h || z!=d;
            if (dirty && publisher!=null) { operations[publisher.index].invalidate(); published=false; }
            w=x; h=y; d=z;
            return dirty;
        }
    }

    final class Operation {
        final Pass pass;
        final Value when, checkpoint;
        final Value[] work,keys;
        private final int[] counts = {1,1,1};
        final double[] previous;
        private boolean valid;
        boolean executed;
        Operation(Pass pass) {
            this.pass=pass;
            when=vars.compile(pass.when);
            checkpoint=vars.compile(pass.checkpoint);
            work=vars.compile(pass.work);
            keys=pass.changes==null ? new Value[0] : vars.compile(pass.changes);
            previous=new double[keys.length];
        }
        boolean scheduled(boolean available) {
            if (!available || !when.test()) {
                if (!pass.once) valid=false;
                return false;
            }
            boolean changed=!valid || (!pass.once && keys.length==0);
            for (int i=0;i<keys.length;i++) {
                double next=keys[i].get();
                changed |= previous[i]!=next;
                previous[i]=next;
            }
            if (!changed) return false;
            // An empty work list (e.g. changedSections) does not run the
            // pass or commit its state. Image extents still have to be positive.
            for (int i=0;i<work.length;i++) {
                double count=work[i].get();
                // Empty draws still perform their attachment clears.
                if (count==0 && pass.program.runsEmpty()) {
                    counts[i]=0;
                    continue;
                }
                if (count==0) {
                    if (spec.data.presentation.boundary(pass))
                        throw new IllegalArgumentException("Empty resolve workload in "+pass.name);
                    valid=false;
                    return false;
                }
                if (!(count>0 && count<=Integer.MAX_VALUE))
                    throw new IllegalArgumentException("Invalid work count " + count + " for " + pass.name);
                counts[i]=(int)Math.ceil(count);
            }
            return true;
        }
        int count(int axis) { return counts[axis]; }
        int lab() { return (int)vars.get("lab"); }
        void invalidate() { valid=false; }
        void completed() { valid=executed=true; }
    }
}
