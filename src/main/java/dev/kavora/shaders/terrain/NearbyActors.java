package dev.kavora.shaders.terrain;

import com.mojang.blaze3d.vertex.PoseStack;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.HashSet;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.SectionPos;
import net.minecraft.world.phys.Vec3;

/** Optional secondary-only submissions from the loaded world. Never append
 * these to the game's visible list, alter its frustum or issue raster draws. */
final class NearbyActors {
    private final double radius;
    private final HashSet<UUID> visible=new HashSet<>();
    private final LongOpenHashSet blocks=new LongOpenHashSet();
    private final SubmitNodeStorage nodes=new SubmitNodeStorage();
    private final PoseStack pose=new PoseStack();

    NearbyActors(double radius) { this.radius=radius; }

    SubmitNodeStorage collect(LevelRenderState game,ActorGeometry geometry) {
        var client=Minecraft.getInstance();
        boolean submitted=entities(client,game,geometry);
        submitted|=blocks(client,game,geometry);
        return submitted?nodes:null;
    }

    private boolean entities(Minecraft client,LevelRenderState game,ActorGeometry geometry) {
        visible.clear();
        for (var state:game.entityRenderStates) visible.add(((ActorMotion.Identity)state).voxel$uuid());
        var dispatcher=client.getEntityRenderDispatcher();
        var camera=game.cameraRenderState;
        Vec3 eye=camera.pos;
        boolean added=false;
        var ticks=client.level.tickRateManager();
        for (var entity:client.level.entitiesForRendering()) {
            if (entity==client.getCameraEntity() || entity.isRemoved() || entity.isSpectator()
                    || entity.getBoundingBox().distanceToSqr(eye)>radius*radius || visible.contains(entity.getUUID())) continue;
            float partial=client.getDeltaTracker().getGameTimeDeltaPartialTick(!ticks.isEntityFrozen(entity));
            var state=dispatcher.extractEntity(entity,partial);
            geometry.push(ActorGeometry.Owner.entity(state));
            dispatcher.submit(state,camera,state.x-eye.x,state.y-eye.y,state.z-eye.z,pose,nodes);
            added=true;
        }
        return added;
    }

    private boolean blocks(Minecraft client,LevelRenderState game,ActorGeometry geometry) {
        blocks.clear();
        for (var state:game.blockEntityRenderStates) blocks.add(state.blockPos.asLong());
        var dispatcher=client.getBlockEntityRenderDispatcher();
        var camera=game.cameraRenderState;
        Vec3 eye=camera.pos;
        int cx=SectionPos.blockToSectionCoord(camera.blockPos.getX());
        int cz=SectionPos.blockToSectionCoord(camera.blockPos.getZ());
        int extent=Math.min(client.options.getEffectiveRenderDistance(),(int)Math.ceil(radius/16));
        var chunks=client.level.getChunkSource();
        boolean added=false;
        for (int z=cz-extent;z<=cz+extent;z++) for (int x=cx-extent;x<=cx+extent;x++) {
            var chunk=chunks.getChunkNow(x,z);
            if (chunk==null) continue;
            for (var block:chunk.getBlockEntities().values()) {
                var pos=block.getBlockPos();
                if (block.isRemoved() || pos.distToCenterSqr(eye)>radius*radius || blocks.contains(pos.asLong())) continue;
                var state=dispatcher.tryExtractRenderState(block,game.worldPartialTicks,null,false);
                if (state==null) continue;
                geometry.push(ActorGeometry.Owner.block(state));
                pose.pushPose();
                pose.translate(pos.getX()-eye.x,pos.getY()-eye.y,pos.getZ()-eye.z);
                dispatcher.submit(state,pose,nodes,camera);
                pose.popPose();
                added=true;
            }
        }
        return added;
    }
}
