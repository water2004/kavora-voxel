package dev.voxel.shader.pack;

import dev.voxel.vk.GraphPlan;
import java.util.Map;
import java.util.function.ToDoubleBiFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.material.FogType;

/** Named host facts, evaluated only for aliases requested by the pack.
 * Pack expressions own smoothing, transitions and derived quantities. */
final class GameValues {
    private record Query(String alias,ToDoubleBiFunction<GameRenderer,ClientLevel> read) {}
    private final Query[] queries;

    GameValues(Map<String,String> names) {
        queries=names.entrySet().stream().map(e -> new Query(e.getKey(),provider(e.getValue()))).toArray(Query[]::new);
    }

    void sample(GraphPlan plan,GameRenderer renderer,ClientLevel level) {
        for (var query:queries) plan.vars.set(query.alias,query.read.applyAsDouble(renderer,level));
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

    private static ToDoubleBiFunction<GameRenderer,ClientLevel> provider(String name) {
        return switch(name) {
            case "camera.medium" -> (r,l) -> medium(r.gameRenderState().levelRenderState.cameraRenderState.fogType);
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
            case "world.moonAngle" -> (r,l) -> r.gameRenderState().levelRenderState.skyRenderState.moonAngle;
            case "world.thunder" -> (r,l) -> l.getThunderLevel(r.gameRenderState().levelRenderState.worldPartialTicks);
            default -> throw new IllegalArgumentException("Unknown game value "+name);
        };
    }
}
