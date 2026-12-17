package dev.voxel.shader.pack;

import dev.voxel.Daylight;
import dev.voxel.shader.spi.ShaderFrame;
import dev.voxel.vk.GraphPlan;
import dev.voxel.vk.Input;
import dev.voxel.world.VoxelWorld;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.WeatherEffectRenderer.ColumnInstance;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;

/** One independently bound std140 block per requested service. */
final class FrameUniforms {
    final Map<Input,ByteBuffer> blocks=new LinkedHashMap<>();
    private final ByteBuffer camera,environment,weather,parameters,shadow;

    FrameUniforms(GraphPlan plan) {
        camera=block(plan,Input.camera,5*64+5*16);
        environment=block(plan,Input.environment,6*16);
        shadow=block(plan,Input.shadowView,64+16);
        weather=block(plan,Input.weather,11*16);
        parameters=block(plan,Input.parameters,plan.parameterBytes());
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
        matrix(camera,previous);
        matrix(camera,output.projection());
        matrix(camera,c.viewRotationMatrix);
        camera.putInt(ox).putInt(oy).putInt(oz).putInt(frame);
        camera.putFloat((float)(pos.x-ox)).putFloat((float)(pos.y-oy)).putFloat((float)(pos.z-oz)).putInt(valid?1:0);
        camera.putFloat((float)(pos.x-last.x)).putFloat((float)(pos.y-last.y)).putFloat((float)(pos.z-last.z)).putFloat(terrainRadius);
        var jitter=output.jitter();
        camera.putFloat(jitter.x()).putFloat(jitter.y()).putFloat(jitter.previousX()).putFloat(jitter.previousY());
        camera.putInt(output.renderSize().width()).putInt(output.renderSize().height())
              .putInt(output.displaySize().width()).putInt(output.displaySize().height()).flip();
    }

    void environment(LevelRenderState state,ClientLevel level,boolean end,Daylight light,float angle,float turn,
                     double seconds,float elapsed,float delta,float rain,float wetness,boolean continuous,
                     boolean edited) {
        if (environment==null) return;
        var dst=environment.clear();
        dst.putFloat(light.x()).putFloat(light.y()).putFloat(Daylight.RADIUS).putFloat(rain);
        dst.putFloat(light.lightX()).putFloat(light.lightY()).putFloat(light.moon()?1:0).putFloat(light.weight());
        var flash=end ? level.endFlashState() : null;
        if (flash!=null) {
            double y=Math.toRadians(180-flash.getYAngle()), x=Math.toRadians(-90-flash.getXAngle());
            dst.putFloat((float)(Math.sin(y)*Math.sin(x))).putFloat((float)Math.cos(x))
               .putFloat((float)(Math.cos(y)*Math.sin(x))).putFloat(flash.getIntensity(state.worldPartialTicks));
        } else dst.putLong(0).putLong(0);
        Vec3 eye=state.cameraRenderState.pos;
        dst.putFloat((float)(eye.x%65536)).putFloat((float)eye.y).putFloat((float)(eye.z%65536)).putFloat((float)(seconds%65536));
        dst.putFloat(elapsed).putFloat(delta).putFloat(turn).putFloat(wetness);
        dst.putInt(continuous?1:0).putInt(edited?1:0).putFloat(angle).putFloat(0).flip();
    }

    void shadowView(dev.voxel.vk.SceneSpec.Shadow settings,Matrix4fc projection) {
        if (shadow==null) return;
        shadow.clear();
        if (projection!=null) matrix(shadow,projection);
        else while (shadow.position()<64) shadow.putLong(0);
        shadow.putFloat(settings.width()).putFloat(settings.depth())
              .putFloat(settings.width()/settings.resolution()).putInt(projection!=null?1:0).flip();
    }

    void update(GraphPlan plan,LevelRenderState state,boolean precipitation) {
        plan.update(parameters==null ? null : parameters.clear());
        if (parameters!=null) parameters.flip();
        if (weather==null) return;
        weather.clear();
        while (weather.hasRemaining()) weather.putLong(0);
        weather.flip();
        if (precipitation) {
            for (var c:state.weatherRenderState.rainColumns) mark(state.cameraRenderState.blockPos,c,0);
            for (var c:state.weatherRenderState.snowColumns) mark(state.cameraRenderState.blockPos,c,4);
        }
    }

    private void mark(BlockPos eye,ColumnInstance c,int offset) {
        int x=c.x()-eye.getX()+10,z=c.z()-eye.getZ()+10;
        if (x<0 || z<0 || x>20 || z>20) return;
        int row=offset+8*z;
        weather.putInt(row,weather.getInt(row)|(1<<x));
    }
}
