package dev.voxel.vk;

import java.nio.ByteBuffer;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import dev.voxel.vk.SceneSpec.Stage;
import dev.voxel.vk.Expressions.Value;

/** A pack instance. Persistent state, cached work and dimensions belong to this
 * instance, never to a Vulkan device or to a global registry of shader names. */
public final class GraphPlan {
    public final PackSpec spec;
    public final Expressions vars = new Expressions();
    public final Value sun, trace, wetness;
    final Operation[] operations;
    final List<String> timeline;
    private final java.util.EnumSet<Stage> interleaved=java.util.EnumSet.noneOf(Stage.class);
    public boolean interleaves(Stage stage) { return interleaved.contains(stage); }
    final Value enableBatch,primitiveCount;
    final Map<Integer,Value> bufferSizes=new java.util.LinkedHashMap<>();
    final Target[] targets;
    final SceneAccess sceneAccess;
    private final Assignment[] reset, frame, dispatch;
    private final Value[] sceneParameters,parameters;
    private int epoch;

    private record Assignment(String name, Value value) {}
    private Assignment[] assignments(Map<String,String> map) {
        return map.entrySet().stream().map(e -> new Assignment(e.getKey(),vars.compile(e.getValue())))
                .toArray(Assignment[]::new);
    }
    private void apply(Assignment[] assignments) {
        for (var entry:assignments) vars.set(entry.name,entry.value.get());
    }
    public GraphPlan(PackSpec spec) {
        this.spec=spec;
        // Compile scene expressions before declaring anything produced by capture or the graph.
        for (var name:("w h outW outH debugView daylight end nether sunAngle rain sunY lightAngle eyeX eyeY eyeZ gameDelta wallDelta wallSeconds moisture " +
                "travel advance sunTravel rainChange seconds lastTime immersed temporal reconstruct trace horizon regionPages worldPages").split(" "))
            vars.declare(name);
        vars.set("regionPages",spec.region==null ? 0 : spec.region.pages());
        vars.set("worldPages",spec.sections==null ? 0 : spec.sections.pages());
        for(var option:spec.controls.options) {
            vars.declare(option.key());
            vars.set(option.key(),option.initial());
        }
        var p=spec.params;
        p.queries.keySet().forEach(vars::declare);
        p.device.keySet().forEach(vars::declare);
        sceneParameters=vars.compile(p.sceneParameters);
        sceneAccess=new SceneAccess(spec);
        // Histories visible during solid draws must be sized before any capture exists.
        for (var image:spec.data.images) if (sceneAccess.history(image)) vars.compile(image.size);
        for (var name:("continuous weatherColumns captured surface lab mobile exports fresh distantDirty regionChanges regionMoved voxelEpoch worldGeneration " +
                "actorDraws actorVertices actorTriangles handDraws handVertices handTriangles "+
                "stateCount geometryWords changedSections meshGeneration meshChanges meshQuads surfaceInstances terrainSlots terrainEpoch matrix rays").split(" "))
            vars.declare(name);
        sun=vars.compile(p.sun);
        trace=vars.compile(p.trace);
        wetness=vars.compile(p.wetness);
        p.state.keySet().forEach(vars::declare);
        reset=assignments(p.state);
        for (String key:p.variables.keySet()) if (!p.state.containsKey(key)) vars.declare(key);
        frame=assignments(p.variables);
        parameters=vars.compile(p.parameters);
        enableBatch=vars.compile(spec.hasBatch()?spec.data.batch.when():"0");
        for (String key:p.dispatch.keySet()) if (!p.state.containsKey(key)) vars.declare(key);
        dispatch=assignments(p.dispatch);
        for (var b:spec.data.buffers) if (b.file()==null)
            bufferSizes.put(spec.slot(b.binding()),vars.compile(b.bytes()));
        primitiveCount=spec.primitives==null ? null : vars.compile(spec.primitives.count());
        // Insert scene draws once, at compile time. Profiling and recording use
        // the same order. A graph with no early passes keeps the original draws.
        var order=new ArrayList<String>();
        operations=new Operation[spec.steps.length];
        var last=spec.steps[0].phase;
        for (var pass:spec.steps) {
            var draws=new ArrayList<Stage>();
            if (last==Pass.Phase.beforeTranslucent && pass.phase!=last) draws.add(Stage.translucent);
            if (last!=Pass.Phase.composite && pass.phase==Pass.Phase.composite && spec.handLayer()) draws.add(Stage.hand);
            interleaved.addAll(draws);
            for (var stage:draws) order.add("scene."+stage);
            operations[pass.index]=new Operation(pass,draws.toArray(Stage[]::new));
            order.add(pass.name);
            last=pass.phase;
        }
        timeline=List.copyOf(order);
        targets=java.util.Arrays.stream(spec.data.images).map(Target::new).toArray(Target[]::new);
        apply(reset);
    }

    public int sceneParameterBytes() { return sceneParameters.length*Float.BYTES; }
    public void sceneParameters(ByteBuffer out) {
        for (Value value:sceneParameters) out.putFloat((float)value.get());
    }

    public int parameterBytes() { return parameters.length*4; }
    public void update(ByteBuffer destination) {
        apply(frame);
        for (Value v:parameters) destination.putFloat((float)v.get());
    }

    void prepare(boolean fresh,boolean dirty,boolean matrix) {
        for (var op:operations) op.executed=false;
        if(fresh) {
            apply(reset);
            for (var op:operations) op.valid=false;
        }
        if (dirty) epoch++;
        vars.set("fresh",fresh);
        vars.set("distantDirty",dirty);
        vars.set("terrainEpoch",epoch);
        vars.set("matrix",matrix);
        vars.set("rays",false);
        apply(dispatch);
    }

    final class Target {
        final PackSpec.Image image;
        final Value[] size;
        final Value when;
        final Operation publisher;
        int w,h,d;
        Target(PackSpec.Image image) {
            this.image=image;
            publisher=image.publish==null?null:java.util.Arrays.stream(operations)
                    .filter(op -> op.pass.name.equals(image.publish)).findFirst().orElseThrow();
            size=vars.compile(image.size);
            when=vars.compile(image.when);
        }
        boolean update(boolean reconstruct) {
            boolean on=when.test() && !(image.resolved && reconstruct);
            int x=on?size[0].size():0, y=on?size[1].size():0, z=on&&size.length==3?size[2].size():1;
            boolean dirty=x!=w || y!=h || z!=d;
            if (dirty && publisher!=null) publisher.valid=false;
            w=x; h=y; d=z;
            return dirty;
        }
    }

    final class Operation {
        final Pass pass;
        final Stage[] draws;
        final Value when, checkpoint;
        final Value[] work,keys,constants,viewport;
        private final int[] counts = {1,1,1};
        final double[] previous;
        private final Assignment[] store;
        private boolean valid;
        boolean executed;
        Operation(Pass pass,Stage[] draws) {
            this.pass=pass;
            this.draws=draws;
            when=vars.compile(pass.when);
            checkpoint=vars.compile(pass.checkpoint);
            work=vars.compile(pass.work);
            viewport=pass.program!=null && pass.program.graphics!=null ?
                    vars.compile(pass.program.graphics.viewport) : new Value[0];
            constants=vars.compile(java.util.Arrays.stream(pass.push).map(Pass.Constant::value).toArray(String[]::new));
            keys=pass.changes==null ? new Value[0] : vars.compile(pass.changes);
            previous=new double[keys.length];
            for (String key:pass.store.keySet()) if (!spec.params.state.containsKey(key))
                throw new IllegalArgumentException("Undeclared state " + key);
            store=assignments(pass.store);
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
                    valid=false;
                    return false;
                }
                if (!(count>0 && count<=Integer.MAX_VALUE))
                    throw new IllegalArgumentException("Invalid work count " + count + " for " + pass.name);
                counts[i]=(int)Math.ceil(count);
            }
            return true;
        }
        int coordinate(int index) {
            double x=viewport[index].get();
            if (x!=(int)x || x<0 || (index>=2 && x==0))
                throw new IllegalArgumentException("Invalid viewport coordinate "+x+" in "+pass);
            return (int)x;
        }
        int count(int axis) { return counts[axis]; }
        void push(ByteBuffer out) {
            for (int i=0;i<constants.length;i++) {
                double n=constants[i].get();
                var type=pass.push[i].type();
                if (type==Pass.Scalar.f32 && Float.isFinite((float)n)) out.putFloat((float)n);
                else if (type==Pass.Scalar.i32 && n==(int)n) out.putInt((int)n);
                else if (type==Pass.Scalar.u32 && n==(long)n && n>=0 && n<=0xffffffffL) out.putInt((int)(long)n);
                else throw new IllegalArgumentException("Invalid "+type+" constant "+i+" in "+pass);
            }
            out.flip();
        }
        void invalidate() { valid=false; }
        void completed() { valid=executed=true; apply(store); }
    }
}
