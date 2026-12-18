package dev.kavora.shaders.vk;

import java.nio.ByteBuffer;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import dev.kavora.shaders.vk.SceneSpec.Stage;
import dev.kavora.shaders.vk.Expressions.Value;

/** A compiled ordered frame. Host facts enter once at their actual boundary.
 * Pack state is committed only after the corresponding submission succeeds. */
public final class GraphPlan {
    public final PackSpec spec;
    public final Expressions vars=new Expressions();
    public final Value trace,shadowAngle,shadowEnabled;
    final Operation[] operations;
    final List<String> timeline;
    final Value enableBatch,primitiveCount;
    record Workspace(Value[] size,Value clear) {}
    final Map<String,Workspace> spaces=new java.util.LinkedHashMap<>();
    final Map<Integer,Value> bufferSizes=new java.util.LinkedHashMap<>();
    final Target[] targets;
    final SceneAccess sceneAccess;
    private final Assignment[] shared,frame;
    private final Value[] sceneParameters,parameters;
    private final List<State> states=new ArrayList<>();
    private int epoch;
    private boolean committed;

    private record Assignment(String name,Value value) {}
    private Assignment[] assignments(Map<String,String> map) {
        return map.entrySet().stream().map(e -> new Assignment(e.getKey(),vars.compile(e.getValue())))
                .toArray(Assignment[]::new);
    }
    private Assignment[] definitions(Map<String,String> map) {
        var ordered=new ArrayList<Assignment>();
        vars.definitions(map,(name,value)->ordered.add(new Assignment(name,value)));
        return ordered.toArray(Assignment[]::new);
    }
    private void apply(Assignment[] assignments) {
        for (var entry:assignments) vars.set(entry.name,entry.value.get());
    }

    private final class State {
        final String name,previous;
        final Value initial;
        final boolean early,stored;
        double value;
        State(String name,String expression) {
            this.name=name;
            previous="prev."+name;
            initial=vars.compile(expression);
            early=spec.params.shared.containsKey(name);
            stored=!early && !spec.params.variables.containsKey(name);
        }
        void restore(boolean reset) {
            double current=reset ? initial.get() : value;
            vars.set(previous,current);
            if (stored) vars.set(name,current);
        }
    }

    private void facts(String names) { for (String name:names.split(" ")) vars.declare(name); }

    public GraphPlan(PackSpec spec) {
        this.spec=spec;
        var p=spec.params;
        sceneAccess=new SceneAccess(spec);

        // Extraction: terrain mesh collection precedes the camera and queries.
        facts("daylight end nether regionPages worldPages");
        vars.set("regionPages",spec.region==null ? 0 : spec.region.pages());
        vars.set("worldPages",spec.sections==null ? 0 : spec.sections.pages());
        for(var option:spec.controls.options) {
            vars.declare(option.key());
            vars.set(option.key(),option.initial());
        }
        p.device.keySet().forEach(vars::declare);
        var acceleration=java.util.Arrays.stream(spec.steps).filter(x->x.kind==Pass.Kind.acceleration).findFirst();
        trace=vars.compile(acceleration.map(x->x.captureWhen==null?"1":x.captureWhen).orElse("0"));

        // Camera and game queries: available to every scene program and the graph.
        facts("w h outW outH debugView sunAngle rain eyeX eyeY eyeZ gameDelta wallDelta wallSeconds "+
                "travel advance sunTravel solarTurn rainChange seconds lastTime immersed temporal reconstruct trace horizon hasPrevious mediumChanged");
        p.queries.keySet().forEach(vars::declare);
        p.state.forEach((name,expr)->states.add(new State(name,expr)));
        for (var state:states) if (state.early) vars.declarePrevious(state.name);
        shared=definitions(p.shared);
        sceneParameters=vars.compile(p.sceneParameters);
        var shadow=spec.capture==null ? null : spec.capture.shadow;
        shadowAngle=vars.compile(shadow==null?"0":shadow.angle());
        shadowEnabled=vars.compile(shadow==null?"0":shadow.when());
        // All images (including early scene histories) have a stable extent
        // before capture. Geometry-dependent allocations are graph buffers.
        operations=new Operation[spec.steps.length];
        var workspaceSizes=new java.util.HashMap<String,Value[]>();
        if (spec.hasBatch()) spec.data.batch.spaces().forEach((key,space)->workspaceSizes.put(key,vars.compile(space.size())));
        enableBatch=vars.compile(spec.hasBatch()?spec.data.batch.when():"0");
        targets=java.util.Arrays.stream(spec.data.images).map(Target::new).toArray(Target[]::new);

        // After capture and sizing. The result of a ray build is only available
        // to subsequent operations, never to parameters or sizing expressions.
        facts("weatherColumns captured surface lab mobile exports fresh distantDirty regionChanges regionMoved voxelEpoch worldGeneration "+
                "actorDraws actorVertices actorTriangles handDraws handVertices handTriangles "+
                "stateCount geometryWords changedSections meshGeneration meshChanges meshQuads surfaceInstances terrainSlots terrainEpoch matrix");
        for (var state:states) if (!state.early) {
            vars.declarePrevious(state.name);
            if (state.stored) vars.declare(state.name);
        }
        for (var image:spec.data.images) if (image.valid!=null) vars.declare(image.valid);
        for (var input:spec.data.imports.values()) if (input.valid()!=null) vars.declare(input.valid());
        frame=definitions(p.variables);
        parameters=vars.compile(p.parameters);
        for (var b:spec.data.buffers) if (b.file()==null)
            bufferSizes.put(spec.slot(b.binding()),vars.compile(b.bytes()));
        primitiveCount=spec.primitives==null ? null : vars.compile(spec.primitives.count());
        if (spec.hasBatch()) spec.data.batch.spaces().forEach((key,space)->
                spaces.put(key,new Workspace(workspaceSizes.get(key),vars.compile(space.clear()))));
        var order=new ArrayList<String>();
        for (var pass:spec.steps) {
            if (pass.index!=0) for (var stage:spec.schedule.at(pass.index)) order.add("scene."+stage);
            operations[pass.index]=new Operation(pass);
            if (pass.kind==Pass.Kind.acceleration) vars.declare("rays");
            order.add(pass.name);
        }
        timeline=List.copyOf(order);
    }

    Operation operation(String name) {
        for (var op:operations) if (op.pass.name.equals(name)) return op;
        throw new IllegalArgumentException("Unknown operation "+name);
    }

    public int sceneParameterBytes() { return sceneParameters.length*Float.BYTES; }
    public int parameterBytes() { return parameters.length*Float.BYTES; }
    public void beginScene(boolean reset,ByteBuffer destination) {
        if (reset) committed=false;
        for (var state:states) if (state.early) state.restore(!committed);
        apply(shared);
        for (Value value:sceneParameters) destination.putFloat((float)value.get());
    }

    void prepare(boolean fresh,boolean dirty,boolean matrix,ByteBuffer destination) {
        fresh|=!committed;
        for (var op:operations) {
            op.executed=false;
            if (fresh) op.invalidate();
        }
        for (var state:states) if (!state.early) state.restore(fresh);
        for (var t:targets) if (t.image.valid!=null) vars.set(t.image.valid,t.published);
        if (dirty) epoch++;
        vars.set("fresh",fresh);
        vars.set("distantDirty",dirty);
        vars.set("terrainEpoch",epoch);
        vars.set("matrix",matrix);
        if (spec.reads(Input.acceleration)) vars.set("rays",false);
        apply(frame);
        if (destination!=null) {
            destination.clear();
            for (Value v:parameters) destination.putFloat((float)v.get());
            destination.flip();
        }
    }

    void commit() {
        for (var state:states) state.value=vars.get(state.name);
        committed=true;
    }

    final class Target {
        final PackSpec.Image image;
        final Value[] size;
        final Value when;
        final Pass publisher;
        boolean published;
        int w,h,d;
        Target(PackSpec.Image image) {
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
        final Value[] work,keys,constants,viewport;
        private final int[] counts = {1,1,1};
        final double[] previous;
        private final Assignment[] store;
        private boolean valid;
        boolean executed;
        Operation(Pass pass) {
            this.pass=pass;
            when=vars.compile(pass.when);
            checkpoint=vars.compile(pass.checkpoint);
            work=vars.compile(pass.work);
            viewport=pass.program!=null && pass.program.graphics!=null ?
                    vars.compile(pass.program.graphics.viewport) : new Value[0];
            constants=vars.compile(java.util.Arrays.stream(pass.push).map(Pass.Constant::value).toArray(String[]::new));
            keys=pass.changes==null ? new Value[0] : vars.compile(pass.changes);
            previous=new double[keys.length];
            for (String key:pass.store.keySet()) if (!spec.params.state.containsKey(key) || spec.params.shared.containsKey(key) || spec.params.variables.containsKey(key))
                throw new IllegalArgumentException("Pass store requires an independent state slot: " + key);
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
