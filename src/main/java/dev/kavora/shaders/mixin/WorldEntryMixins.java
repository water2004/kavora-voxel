package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.realmsclient.RealmsMainScreen;
import com.mojang.realmsclient.dto.RealmsServer;
import dev.kavora.shaders.ShaderLoadingScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldOpenFlows;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.TransferState;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.HolderLookup;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldOptions;
import org.spongepowered.asm.mixin.Mixin;
import java.util.function.Function;

@Mixin(WorldOpenFlows.class)
abstract class OpenWorldMixin {
    @WrapMethod(method="openWorld")
    private void voxel$open(String name, Runnable failure, Operation<Void> open) {
        ShaderLoadingScreen.before(Minecraft.getInstance().gui.screen(), () -> open.call(name, failure), failure);
    }

    @WrapMethod(method="createFreshLevel")
    private void voxel$fresh(String name, LevelSettings settings, WorldOptions options,
            Function<HolderLookup.Provider, WorldDimensions> dimensions, Screen parent, Operation<Void> create) {
        ShaderLoadingScreen.before(parent, () -> create.call(name, settings, options, dimensions, parent), null);
    }
}

@Mixin(CreateWorldScreen.class)
abstract class NewWorldMixin {
    @WrapMethod(method="onCreate")
    private void voxel$newWorld(Operation<Void> create) {
        ShaderLoadingScreen.before((Screen)(Object)this, () -> create.call(), null);
    }
}

@Mixin(ConnectScreen.class)
abstract class ConnectMixin {
    @WrapMethod(method="startConnecting")
    private static void voxel$connect(Screen parent, Minecraft mc, ServerAddress address, ServerData server,
                                      boolean quickPlay, TransferState transfer, Operation<Void> connect) {
        ShaderLoadingScreen.before(parent, () -> connect.call(parent, mc, address, server, quickPlay, transfer), null);
    }
}

@Mixin(RealmsMainScreen.class)
abstract class RealmMixin {
    @WrapMethod(method="play(Lcom/mojang/realmsclient/dto/RealmsServer;Lnet/minecraft/client/gui/screens/Screen;Z)V")
    private static void voxel$realm(RealmsServer realm, Screen parent, boolean confirmed, Operation<Void> play) {
        if (realm == null) play.call(null, parent, confirmed);
        else ShaderLoadingScreen.before(parent, () -> play.call(realm, parent, confirmed), null);
    }
}
