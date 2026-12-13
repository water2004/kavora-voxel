package dev.voxel;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class VoxelRenderer implements ClientModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("VoxelRenderer");

    @Override
    public void onInitializeClient() {
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
            var info = RenderSystem.getDevice().getDeviceInfo();
            var sodium = FabricLoader.getInstance().getModContainer("sodium")
                    .map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse("absent");
            LOG.info("RenderPearl {} on {} | Sodium {}", info.backendName(), info.name(), sodium);
        });
    }
}
