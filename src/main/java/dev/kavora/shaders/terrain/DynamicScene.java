package dev.kavora.shaders.terrain;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import dev.kavora.shaders.mixin.FeatureBufferAccess;
import dev.kavora.shaders.mixin.MotionDrawAccess;
import dev.kavora.shaders.vk.GraphPlan;
import dev.kavora.shaders.vk.Input;
import dev.kavora.shaders.vk.PackSpec;
import dev.kavora.shaders.vk.SceneSpec.Attribute;
import dev.kavora.shaders.vk.SceneSpec.Stage;
import dev.kavora.shaders.world.SceneStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.WeatherEffectRenderer.ColumnInstance;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher.PreparedFrame;
import net.minecraft.world.level.GameType;
import org.joml.Matrix4f;

/** Independent, opt-in scene streams. View models use the HUD projection and
 * are never implicitly merged into the world or into an acceleration structure. */
public final class DynamicScene implements AutoCloseable {
    private static DynamicScene active;
    private final ActorGeometry actors, hands;
    private final SceneStream columns;
    private final ModelTextures textures;
    private final NearbyActors nearby;
    private final Projection projection=new Projection();
    private final Matrix4f handVP=new Matrix4f();
    private final SubmitNodeStorage viewNodes=new SubmitNodeStorage();
    private AuxiliaryBuffer staging;
    private FeatureRenderDispatcher dispatcher;
    private PreparedFrame prepared;

    public DynamicScene(PackSpec spec) {
        columns=spec!=null && spec.reads(Input.weatherColumns)?new SceneStream():null;
        textures=new ModelTextures(spec==null?new String[0]:spec.modelTextures);
        actors=stream(spec,Input.actors,Stage.actor);
        nearby=spec!=null && spec.actorRadius>0?new NearbyActors(spec.actorRadius):null;
        hands=stream(spec,Input.hands,Stage.hand);
    }

    public void textureLimit(int count) { textures.limit=count; }
    public List<TextureViewAndSampler> textures() { return textures.views; }

    private ActorGeometry stream(PackSpec spec,Input input,Stage stage) {
        if (spec==null) return null;
        boolean mesh=spec.reads(input);
        var fields=spec.capture==null?List.<Attribute>of():spec.capture.attributes(stage);
        boolean capture=mesh || !fields.isEmpty() || (stage==Stage.hand && spec.capturesHand());
        return capture?new ActorGeometry(mesh,fields,textures):null;
    }

    static DrawAttributes attributes(Stage stage) {
        if (active==null) return null;
        var stream=stage==Stage.hand?active.hands:active.actors;
        return stream==null?null:stream.attributes;
    }

    public Map<Input,SceneStream> streams() {
        var inputs=new HashMap<Input,SceneStream>();
        if (actors!=null && actors.data!=null) inputs.put(Input.actors,actors.data);
        if (hands!=null && hands.data!=null) inputs.put(Input.hands,hands.data);
        if (columns!=null) inputs.put(Input.weatherColumns,columns);
        return inputs;
    }

    /** Export the extracted column geometry before gameplay or shader-specific fading. */
    public void precipitation(GraphPlan plan,WeatherRenderState state) {
        int count=state.rainColumns.size()+state.snowColumns.size();
        plan.vars.set("weatherColumns",count);
        if (columns==null) return;
        columns.reset();
        var data=columns.append(Math.addExact(16,Math.multiplyExact(count,32)));
        data.putInt(state.rainColumns.size()).putInt(state.snowColumns.size())
                .putInt(state.radius).putFloat(state.intensity);
        for (var group:List.of(state.rainColumns,state.snowColumns)) {
            for (ColumnInstance c:group) {
                data.putInt(c.x()).putInt(c.z()).putInt(c.bottomY()).putInt(c.topY())
                        .putFloat(c.uOffset()).putFloat(c.vOffset()).putInt(c.lightCoords()).putInt(0);
            }
        }
    }

    public void beginFrame(GameRenderer renderer) {
        if (actors==null && hands==null) return;
        active=this;
        textures.clear();
        textures.prepare();
        if (actors!=null) actors.begin();
        if (hands!=null) {
            hands.begin();
            var game=renderer.gameRenderState();
            var camera=game.levelRenderState.cameraRenderState;
            // Match GameRenderer.render3dHud. Arm bob and hurt are in the vertices.
            projection.setupPerspective(.05f,camera.depthFar,camera.hudFov,
                    game.windowRenderState.width,game.windowRenderState.height);
            if (hands.data!=null) projection.getMatrix(handVP).mul(camera.viewRotationMatrix).get(hands.data.append(64));
        }
    }

    public static void prepare(GameRenderer renderer,PoseStack bob) {
        if (active==null) return;
        if (active.nearby!=null || active.hands!=null) active.prepareAuxiliary(renderer,bob);
        if (active.actors!=null) active.actors.select(ActorGeometry.Phase.WORLD);
    }

    private void prepareAuxiliary(GameRenderer renderer,PoseStack bob) {
        var state=renderer.gameRenderState().levelRenderState;
        var matrices=RenderSystem.getModelViewStack();
        matrices.pushMatrix().mul(state.cameraRenderState.viewRotationMatrix);
        try {
            if (nearby!=null) {
                actors.select(ActorGeometry.Phase.SECONDARY);
                var nodes=nearby.collect(state,actors);
                if (nodes!=null) assemble(renderer,nodes);
            }
            if (hands!=null) {
                hands.select(ActorGeometry.Phase.HAND);
                prepareHands(renderer,bob);
                hands.finish();
            }
        } finally {
            matrices.popMatrix();
        }
    }

    // Secondary-only batches never need a sorted index buffer, GPU vertex
    // buffer or a second upload. Only our own dispatcher uses this staging.
    private static final class AuxiliaryBuffer extends StagedVertexBuffer {
        ActorGeometry secondary;

        AuxiliaryBuffer() { super(()->"Dynamic geometry",65536); }

        @Override public void upload() {
            if (secondary==null) {
                super.upload();
                return;
            }
            var staging=(FeatureBufferAccess.Staging)(Object)this;
            staging.voxel$finish();
            var draws=staging.voxel$draws();
            try {
                secondary.upload(draws);
            } finally {
                for (var draw:draws) ((MotionDrawAccess)draw).voxel$release();
            }
        }
    }

    private FeatureRenderDispatcher dispatcher(GameRenderer renderer) {
        if (dispatcher==null) {
            var client=Minecraft.getInstance();
            dispatcher=new FeatureRenderDispatcher(renderer.renderBuffers(),client.getModelManager(),
                    client.getAtlasManager(),client.font,renderer.gameRenderState());
            staging=new AuxiliaryBuffer();
            ((FeatureBufferAccess)dispatcher).voxel$staging(staging);
        }
        return dispatcher;
    }

    private void assemble(GameRenderer renderer,SubmitNodeStorage nodes) {
        var features=dispatcher(renderer);
        staging.secondary=actors;
        try {
            features.prepareFrame(nodes).close();
        } finally {
            staging.secondary=null;
        }
    }

    // Minecraft permits one live frame per dispatcher. Assemble once for
    // either the independent layer or the original render3dHud draw.
    private void prepareHands(GameRenderer renderer,PoseStack bob) {
        var client=Minecraft.getInstance();
        var game=renderer.gameRenderState();
        var level=game.levelRenderState;
        var camera=level.cameraRenderState;
        var player=level.playerRenderState;
        var state=player.firstPersonHandsAndItems;
        if (state==null || !player.hasPlayer || camera.isPanoramicMode
                || !game.optionsRenderState.cameraType.isFirstPerson() || camera.entityRenderState.isSleeping
                || game.guiRenderState.isHudHidden || client.gameMode.getPlayerMode()==GameType.SPECTATOR) return;
        if (player.avatarRenderState!=null) hands.push(ActorGeometry.Owner.entity(player.avatarRenderState));
        PoseStack pose=new PoseStack();
        pose.mulPose(camera.viewRotationMatrix.invert(new Matrix4f()));
        pose.mulPose(bob.last().pose());
        SceneCapture.INSTANCE.held.preparing(state,viewNodes);
        renderer.firstPersonHandsAndItemsRenderer.submitHandsWithItems(
                camera.cameraEntityPartialTicks,pose,viewNodes,player,state);
        prepared=dispatcher(renderer).prepareFrame(viewNodes);
    }

    public static boolean hasViewFrame() { return active!=null && active.prepared!=null; }

    public void renderHands(int width,int height) {
        ActorPass.INSTANCE.hands.capture(projection,prepared,width,height);
    }

    public static PreparedFrame takeViewFrame() {
        var frame=active.prepared;
        active.prepared=null;
        return frame;
    }

    public void finish(GraphPlan plan) {
        if (actors!=null) actors.finish();
        publish(plan,"actor",actors);
        publish(plan,"hand",hands);
    }

    private static void publish(GraphPlan plan,String name,ActorGeometry geometry) {
        plan.vars.set(name+"Draws",geometry==null?0:geometry.draws());
        plan.vars.set(name+"Vertices",geometry==null?0:geometry.vertices());
        plan.vars.set(name+"Triangles",geometry==null?0:geometry.triangles());
    }

    public void endFrame() {
        if (active!=this) return;
        active=null;
        textures.clear();
        if (actors!=null) actors.end();
        if (hands!=null) hands.end();
        if (prepared!=null) {
            prepared.close();
            prepared=null;
        }
        if (staging!=null) staging.endFrame();
    }

    @Override public void close() {
        endFrame();
        if (dispatcher!=null) {
            dispatcher.close();
            staging.close();
        }
    }
}
