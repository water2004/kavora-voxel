package dev.kavora.shaders.shader.pack;

import dev.kavora.shaders.mixin.ClientLevelAccess;
import dev.kavora.shaders.vk.GraphPlan;
import dev.kavora.shaders.vk.PackSpec;
import dev.kavora.shaders.world.BiomeCatalog;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import java.util.Map;
import java.util.function.ToDoubleBiFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.material.FogType;
import org.joml.Vector3fc;
import org.joml.Vector4fc;

/** Named host facts, evaluated only for aliases requested by the pack.
 * Pack expressions own smoothing, transitions and derived quantities. */
final class GameValues {
    private record Query(String alias,ToDoubleBiFunction<GameRenderer,ClientLevel> read) {}
    private final Query[] queries;
    private Vector3fc skyColor;

    GameValues(Map<String,String> names,PackSpec.BiomeRule[] rules) {
        var biomes=new BiomeCatalog(rules);
        queries=names.entrySet().stream().map(e -> new Query(e.getKey(),provider(e.getValue(),biomes))).toArray(Query[]::new);
    }

    void sample(GraphPlan plan,GameRenderer renderer,ClientLevel level) {
        skyColor=null;
        for (var query:queries) plan.vars.set(query.alias,query.read.applyAsDouble(renderer,level));
    }

    // Sky extraction may be skipped (e.g. underwater). Read the same interpolated
    // attribute as SkyRenderer once for all requested channels of this frame.
    private Vector3fc skyColor(GameRenderer renderer) {
        if (skyColor==null) skyColor=renderer.mainCamera().attributeProbe().getValue(
                EnvironmentAttributes.SKY_COLOR,renderer.gameRenderState().levelRenderState.worldPartialTicks);
        return skyColor;
    }

    // The extracted camera fog includes the current medium and status effects.
    private static Vector4fc fogColor(GameRenderer renderer) {
        return renderer.gameRenderState().levelRenderState.cameraRenderState.fogData.color;
    }

    private static int medium(FogType fog) {
        return switch (fog) {
            case NONE -> 0;
            case WATER -> 1;
            case LAVA -> 2;
            case POWDER_SNOW -> 3;
            case ATMOSPHERIC -> 4;
        };
    }

    // The selected stack, independent of whether the hand is currently rendered.
    // Return the block's own light level, without applying any pack lighting model.
    private static int blockLight(boolean off) {
        var player=Minecraft.getInstance().player;
        if (player==null) return 0;
        ItemStack stack=off?player.getOffhandItem():player.getMainHandItem();
        if (!(stack.getItem() instanceof BlockItem item)) return 0;
        var state=item.getBlock().defaultBlockState();
        var properties=stack.get(DataComponents.BLOCK_STATE);
        return (properties==null?state:properties.apply(state)).getLightEmission();
    }

    private ToDoubleBiFunction<GameRenderer,ClientLevel> provider(String name,BiomeCatalog biomes) {
        return switch(name) {
            case "weather.radius" -> (r,l) -> r.gameRenderState().levelRenderState.weatherRenderState.radius;
            case "options.particles" -> (r,l) -> switch (Minecraft.getInstance().options.particles().get()) {
                case MINIMAL -> 0;
                case DECREASED -> 1;
                case ALL -> 2;
            };
            case "camera.biome" -> (r,l) -> biomes.sample(l,r.gameRenderState().levelRenderState.cameraRenderState.blockPos);
            case "player.biome" -> (r,l) -> {
                var p=Minecraft.getInstance().player;
                return p==null?0:biomes.sample(l,p.blockPosition());
            };
            case "player.mainHand.blockLight" -> (r,l) -> blockLight(false);
            case "player.offHand.blockLight" -> (r,l) -> blockLight(true);
            case "camera.medium" -> (r,l) -> medium(r.gameRenderState().levelRenderState.cameraRenderState.fogType);
            case "camera.fogColor.r" -> (r,l) -> fogColor(r).x();
            case "camera.fogColor.g" -> (r,l) -> fogColor(r).y();
            case "camera.fogColor.b" -> (r,l) -> fogColor(r).z();
            case "camera.skyColor.r" -> (r,l) -> skyColor(r).x();
            case "camera.skyColor.g" -> (r,l) -> skyColor(r).y();
            case "camera.skyColor.b" -> (r,l) -> skyColor(r).z();
            case "camera.firstPerson" -> (r,l) -> r.gameRenderState().levelRenderState.cameraRenderState.isFirstPerson ? 1 : 0;
            case "camera.skyLight" -> (r,l) -> l.getBrightness(LightLayer.SKY,r.gameRenderState().levelRenderState.cameraRenderState.blockPos);
            case "camera.blockLight" -> (r,l) -> l.getBrightness(LightLayer.BLOCK,r.gameRenderState().levelRenderState.cameraRenderState.blockPos);
            case "biome.precipitation" -> (r,l) -> switch(l.getPrecipitationAt(r.gameRenderState().levelRenderState.cameraRenderState.blockPos)) {
                case NONE -> 0;
                case RAIN -> 1;
                case SNOW -> 2;
            };
            case "player.brightness" -> (r,l) -> r.gameRenderState().lightmapRenderState.brightness;
            case "player.nightVision" -> (r,l) -> {
                var player=Minecraft.getInstance().player;
                return player!=null && player.hasEffect(MobEffects.NIGHT_VISION)
                    ? GameRenderer.nightVisionScale(player,r.gameRenderState().levelRenderState.worldPartialTicks) : 0;
            };
            case "player.darkness" -> (r,l) -> r.gameRenderState().lightmapRenderState.darknessEffectScale;
            case "player.blindness" -> (r,l) -> {
                var player=Minecraft.getInstance().player;
                var effect=player==null ? null : player.getEffect(MobEffects.BLINDNESS);
                return effect==null ? 0 : effect.isInfiniteDuration() ? 1 : Math.clamp(effect.getDuration()/20.,0.,1.);
            };
            case "player.hurt" -> (r,l) -> r.gameRenderState().levelRenderState.cameraRenderState.entityRenderState.hurtTime;
            case "player.nausea" -> (r,l) -> r.gameRenderState().levelRenderState.playerRenderState.nauseaEffectIntensity;
            case "world.ticks" -> (r,l) -> r.gameRenderState().levelRenderState.gameTime;
            case "world.time" -> (r,l) -> l.getOverworldClockTime();
            case "world.moonPhase" -> (r,l) -> r.mainCamera().attributeProbe().getValue(
                    EnvironmentAttributes.MOON_PHASE, r.gameRenderState().levelRenderState.worldPartialTicks).index();
            case "world.moonAngle" -> (r,l) -> r.gameRenderState().levelRenderState.skyRenderState.moonAngle;
            case "world.thunder" -> (r,l) -> l.getThunderLevel(r.gameRenderState().levelRenderState.worldPartialTicks);
            case "world.lightningFlash" -> (r,l) -> ((ClientLevelAccess)l).voxel$skyFlashTime()>0 ? 1 : 0;
            default -> throw new IllegalArgumentException("Unknown game value "+name);
        };
    }
}
