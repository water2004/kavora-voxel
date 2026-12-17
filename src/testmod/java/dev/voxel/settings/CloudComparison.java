package dev.voxel.settings;

import dev.voxel.shader.builtin.ShaderSettings;
import dev.voxel.shader.builtin.ShaderOption;

import dev.voxel.shader.builtin.HybridRenderer;

/** Exercise the same preview path as the settings screen, without a config write. */
public final class CloudComparison {
    public static final String MODE=System.getProperty("voxel.cloudCompare","");

    public static String sample(String scene,int frame,int span) {
        int step=frame%span;
        boolean fixed=MODE.equals("standard") || MODE.equals("detailed");
        boolean detailed=fixed ? MODE.equals("detailed") : (frame/span&1)!=0;
        String variant=detailed ? "detailed" : "standard";
        if(frame==0 || !fixed && step==0) {
            ShaderSettings.preview(ShaderSettings.saved().with(ShaderOption.CLOUDS,1)
                    .with(ShaderOption.FULL_CLOUDS,Boolean.getBoolean("voxel.fullClouds") ? 1 : 0)
                    .with(ShaderOption.CLOUD_RENDERING,detailed ? 1 : 0));
            System.setProperty("voxel.scene",scene+"-"+variant);
        }
        if(MODE.equals("moving")) HybridRenderer.INSTANCE.setCaptureOffset(step/60f);
        return !fixed && frame<2*span && step==span-1 ? scene+"-"+variant+".png" : null;
    }
}
