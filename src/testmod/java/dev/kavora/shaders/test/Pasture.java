package dev.kavora.shaders.test;

import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/** Actual entity and block entity geometry. Limit the scripted poses to the capture client. */
final class Pasture {
    private static final UUID COW = UUID.fromString("8d1a7b2a-d1e4-471c-93ca-dd66053609a0");
    private static final BlockPos CHEST = new BlockPos(2359, 88, 689);

    static void build(ServerLevel level) {
        level.setBlock(CHEST, Blocks.CHEST.defaultBlockState(), Block.UPDATE_CLIENTS);
        level.setBlock(CHEST.above(), Blocks.LANTERN.defaultBlockState(), Block.UPDATE_CLIENTS);
        if (level.getEntity(COW) != null) return;
        var cow = EntityTypes.COW.create(level, EntitySpawnReason.COMMAND);
        if (cow == null) throw new IllegalStateException("Cannot create test cow");
        cow.setUUID(COW);
        cow.setNoAi(true);
        cow.setPersistenceRequired();
        cow.snapTo(2362.5, 88, 687.5, 90, 0);
        if (!level.addFreshEntity(cow)) throw new IllegalStateException("Cannot spawn test cow");
    }

    static boolean ready(Level level) {
        return level.getBlockState(CHEST).is(Blocks.CHEST) && level.getEntity(COW) instanceof Cow;
    }

    static void pose(Minecraft mc, int frame) {
        if (!(mc.level.getEntity(COW) instanceof Cow cow)) return;
        float t = frame < 0 ? .5f : frame / 119f;
        float yaw = frame < 0 ? 121 : 90;
        cow.snapTo(2365.5 - 6*t, 88, 687.5, yaw, 0);
        cow.setOldPosAndRot();
        cow.yBodyRotO = cow.yBodyRot = yaw;
        cow.yHeadRotO = cow.yHeadRot = yaw + 33*(float)Math.sin(t*Math.PI);
        cow.walkAnimation.stop();
        if (frame >= 0) {
            float speed = .61f;
            float phase = 24*t + (1-mc.getDeltaTracker().getGameTimeDeltaPartialTick(false))*speed;
            cow.walkAnimation.update(phase-speed, 1, 1);
            cow.walkAnimation.setSpeed(speed);
            cow.walkAnimation.update(speed, 1, 1);
        }
    }
}
