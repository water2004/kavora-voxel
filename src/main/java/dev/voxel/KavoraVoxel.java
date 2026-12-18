package dev.voxel;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.voxel.settings.VideoOption;
import dev.voxel.settings.VideoSettings;
import dev.voxel.frame.RenderCoordinator;
import dev.voxel.render.VoxelRenderer;
import net.minecraft.client.gui.screens.Screen;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class KavoraVoxel implements ClientModInitializer {
    public static final String ID = "kavora-voxel";
    public static final Logger LOG = LoggerFactory.getLogger("Kavora Voxel");

    public static final VoxelRenderer RENDERER = new VoxelRenderer();
    public static final RenderCoordinator SHADERS = new RenderCoordinator(RENDERER);

    public static void openShaderOptions(Screen parent) { RENDERER.openOptions(parent); }

    @Override
    public void onInitializeClient() {
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
            var info = RenderSystem.getDevice().getDeviceInfo();
            var sodium = FabricLoader.getInstance().getModContainer("sodium").orElseThrow();
            LOG.info("RenderPearl {} on {} | Sodium {}", info.backendName(), info.name(), sodium.getMetadata().getVersion());
        });
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            if (!(screen instanceof OptionsScreen)) return;
            var widgets = Screens.getWidgets(screen);
            var done = widgets.stream().filter(w -> CommonComponents.GUI_DONE.equals(w.getMessage())).findFirst();
            if (done.isEmpty()) return;
            var button = done.get();
            int half = Math.min(150, (width-16)/2);
            button.setX(width/2+4);
            button.setWidth(half);
            widgets.add(Button.builder(Component.literal("Kavora Voxel"), b -> openShaderOptions(screen))
                    .bounds(width/2-half-4, button.getY(), half, button.getHeight()).build());
        });
        var category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(ID, "rendering"));
        var toggle = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.kavora-voxel.toggle",
                InputConstants.Type.KEYBOARD, InputConstants.KEY_K, category));
        var options = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.kavora-voxel.quality",
                InputConstants.Type.KEYBOARD, InputConstants.KEY_I, category));
        var reload = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.kavora-voxel.reload",
                InputConstants.Type.KEYBOARD, InputConstants.KEY_R, category));
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.gui.screen() instanceof ShaderLoadingScreen loading) loading.finishAtTickEnd();
            while (options.consumeClick()) {
                if (client.level!=null && client.gui.screen()==null) openShaderOptions(null);
            }
            while (reload.consumeClick()) {
                if (client.level!=null && client.gui.screen()==null && VideoSettings.current().on(VideoOption.ENABLED))
                    RENDERER.reload();
            }
            while (toggle.consumeClick()) {
                if (client.level == null || client.gui.screen() != null) continue;
                var settings = VideoSettings.current();
                boolean enable = !settings.on(VideoOption.ENABLED);
                if (settings.with(VideoOption.ENABLED, enable ? 1 : 0).save() && enable)
                    ShaderLoadingScreen.before(null, () -> {}, () -> settings.save());
            }
        });
    }
}
