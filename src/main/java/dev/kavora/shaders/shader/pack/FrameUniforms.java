package dev.kavora.shaders.shader.pack;

import dev.kavora.shaders.terrain.SceneShaders;
import dev.kavora.shaders.shader.spi.ShaderFrame;
import dev.kavora.shaders.vk.GraphPlan;
import dev.kavora.shaders.vk.Input;
import dev.kavora.shaders.world.VoxelWorld;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.joml.Matrix4f;

/** One independently bound std140 block per requested service. */
final class FrameUniforms {
    final Map<Input,ByteBuffer> blocks=new LinkedHashMap<>();
    private final ByteBuffer camera,environment,shadow,scene;
    private final Matrix4f projection=new Matrix4f(),rotation=new Matrix4f();
    private final Matrix4f lastProjection=new Matrix4f(),lastRotation=new Matrix4f();
    private final org.joml.Vector3f optical=new org.joml.Vector3f(), lastOptical=new org.joml.Vector3f();
    private int originX,originY,originZ,lastX,lastY,lastZ;

    FrameUniforms(GraphPlan plan) {
        camera=block(plan,Input.camera,8*64+8*16);
        environment=block(plan,Input.environment,3*16);
        shadow=block(plan,Input.shadowView,64+16);
        block(plan,Input.parameters,plan.parameterBytes());
        scene=plan.sceneParameterBytes()==0 ? null : ByteBuffer.allocateDirect(plan.sceneParameterBytes()).order(ByteOrder.nativeOrder());
        if (plan.spec.reads(Input.sceneParameters)) blocks.put(Input.sceneParameters,scene);
    }

    private ByteBuffer block(GraphPlan plan,Input input,int bytes) {
        if (!plan.spec.reads(input)) return null;
        var data=ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
        blocks.put(input,data);
        return data;
    }

    private static void matrix(ByteBuffer buffer,Matrix4fc value) {
        value.get(buffer);
        buffer.position(buffer.position()+64);
    }

    void view(LevelRenderState state,ShaderFrame output,Matrix4fc inverse,Matrix4fc current,Matrix4fc previous,
              VoxelWorld world,Vec3 last,int frame,boolean valid,int terrainRadius) {
        if (camera==null) return;
        var c=state.cameraRenderState;
        var pos=c.pos;
        int ox=world==null?c.blockPos.getX():world.minX(), oy=world==null?c.blockPos.getY():world.minY();
        int oz=world==null?c.blockPos.getZ():world.minZ();
        camera.clear();
        matrix(camera,inverse);
        matrix(camera,current);
        matrix(camera,valid?previous:current);
        matrix(camera,output.projection());
        rotation.set(c.viewRotationMatrix);
        matrix(camera,rotation);
        var jitter=output.jitter();
        projection.set(output.projection());
        projection.m20(projection.m20()-2*jitter.x()/output.renderSize().width());
        projection.m21(projection.m21()-2*jitter.y()/output.renderSize().height());
        matrix(camera,projection);
        matrix(camera,valid?lastProjection:projection);
        matrix(camera,valid?lastRotation:rotation);
        originX=ox; originY=oy; originZ=oz;
        camera.putInt(valid?lastX:ox).putInt(valid?lastY:oy).putInt(valid?lastZ:oz)
                .putInt(output.temporal()==ShaderFrame.Temporal.LOADER?1:0);
        if (!valid) last=pos;
        camera.putInt(ox).putInt(oy).putInt(oz).putInt(frame);
        camera.putFloat((float)(pos.x-ox)).putFloat((float)(pos.y-oy)).putFloat((float)(pos.z-oz)).putInt(valid?1:0);
        camera.putFloat((float)(pos.x-last.x)).putFloat((float)(pos.y-last.y)).putFloat((float)(pos.z-last.z)).putFloat(terrainRadius);
        camera.putFloat(jitter.x()).putFloat(jitter.y()).putFloat(jitter.previousX()).putFloat(jitter.previousY());
        camera.putInt(output.renderSize().width()).putInt(output.renderSize().height())
              .putInt(output.displaySize().width()).putInt(output.displaySize().height());
        // Homogeneous image of the projection centre. Stays relative to
        // the camera even at the world border.
        optical.set(inverse.m20(),inverse.m21(),inverse.m22()).div(inverse.m23());
        var prior=valid?lastOptical:optical;
        camera.putFloat(optical.x).putFloat(optical.y).putFloat(optical.z).putInt(0);
        camera.putFloat(prior.x).putFloat(prior.y).putFloat(prior.z).putInt(0).flip();
    }

    void commit() {
        lastOptical.set(optical);
        lastProjection.set(projection);
        lastRotation.set(rotation);
        lastX=originX; lastY=originY; lastZ=originZ;
    }

    void environment(LevelRenderState state,ClientLevel level,boolean end,float angle,
                     double seconds,float elapsed,float rain,boolean edited) {
        if (environment==null) return;
        var dst=environment.clear();
        dst.putFloat(angle).putFloat(rain).putFloat(elapsed).putInt(edited?1:0);
        var flash=end ? level.endFlashState() : null;
        if (flash!=null) {
            double y=Math.toRadians(180-flash.getYAngle()), x=Math.toRadians(-90-flash.getXAngle());
            dst.putFloat((float)(Math.sin(y)*Math.sin(x))).putFloat((float)Math.cos(x))
               .putFloat((float)(Math.cos(y)*Math.sin(x))).putFloat(flash.getIntensity(state.worldPartialTicks));
        } else dst.putLong(0).putLong(0);
        Vec3 eye=state.cameraRenderState.pos;
        dst.putFloat((float)(eye.x%65536)).putFloat((float)eye.y).putFloat((float)(eye.z%65536)).putFloat((float)(seconds%65536));
        dst.flip();
    }

    void shadowView(dev.kavora.shaders.vk.SceneSpec.Shadow settings,Matrix4fc projection) {
        if (shadow==null) return;
        shadow.clear();
        if (projection!=null) matrix(shadow,projection);
        else while (shadow.position()<64) shadow.putLong(0);
        shadow.putFloat(settings.width()).putFloat(settings.depth())
              .putFloat(settings.width()/settings.resolution()).putInt(projection!=null?1:0).flip();
    }

    void scene(GraphPlan plan,boolean reset) {
        plan.beginScene(reset,scene==null ? null : scene.clear());
        if (scene!=null) SceneShaders.upload(scene.flip().duplicate());
    }
}
