package dev.kavora.shaders.frame;

import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import java.nio.ByteBuffer;

/** Camera metadata shared by all providers. Jitter is the offset of the
 * projected image, in top-left coordinates. Motion excludes this offset. */
final class FrameCamera {
    private final Matrix4f projection = new Matrix4f(), inverse = new Matrix4f();
    private final Matrix4f clipToPrev = new Matrix4f(), prevToClip = new Matrix4f();
    private final Matrix4f view = new Matrix4f(), last = new Matrix4f(), current = new Matrix4f();
    private Vec3 eye = Vec3.ZERO;
    float x, y, previousX, previousY;
    private float elapsed, far;
    private net.minecraft.world.level.material.FogType medium;
    boolean reset;

    static float halton(int index, int base) {
        float f = 1, sample = 0;
        while (index > 0) {
            f /= base;
            sample += f*(index%base);
            index /= base;
        }
        return sample-.5f;
    }

    void capture(CameraRenderState camera, Matrix4fc jittered, int w, int h, float dt, boolean valid) {
        elapsed = dt*1000;
        far = camera.depthFar;
        // Provider-only discontinuity policy. Shader histories use raw frame facts.
        reset = !valid || camera.pos.distanceToSqr(eye)>=16 || camera.fogType!=medium;
        medium=camera.fogType;
        view.set(camera.viewRotationMatrix);
        projection.set(jittered).m20(jittered.m20()-2*x/w).m21(jittered.m21()-2*y/h);
        projection.invert(inverse);
        current.set(projection).mul(view);
        var pos = camera.pos;
        if (reset) clipToPrev.identity();
        else {
            current.invert(prevToClip);
            clipToPrev.set(last).translate((float)(pos.x-eye.x),(float)(pos.y-eye.y),(float)(pos.z-eye.z)).mul(prevToClip);
        }
        clipToPrev.invert(prevToClip);
        eye = pos;
        last.set(current);
    }

    void write(ByteBuffer b) {
        b.putFloat(elapsed).putFloat(-x).putFloat(y).putFloat(.05f).putFloat(far)
            .putFloat((float)(2*Math.atan(1/projection.m11())))
            .putFloat((float)eye.x).putFloat((float)eye.y).putFloat((float)eye.z)
            .putFloat(view.m01()).putFloat(view.m11()).putFloat(view.m21())
            .putFloat(view.m00()).putFloat(view.m10()).putFloat(view.m20())
            .putFloat(-view.m02()).putFloat(-view.m12()).putFloat(-view.m22());
        projection.get(92,b);
        inverse.get(156,b);
        clipToPrev.get(220,b);
        prevToClip.get(284,b);
        b.position(352);
    }
}
