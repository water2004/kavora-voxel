package dev.kavora.shaders.settings;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.kavora.shaders.KavoraShaders;
import dev.kavora.shaders.vk.DeviceProfile;
import net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint;
import net.caffeinemc.mods.sodium.api.config.ConfigState;
import net.caffeinemc.mods.sodium.api.config.StorageEventHandler;
import net.caffeinemc.mods.sodium.api.config.option.OptionFlag;
import net.caffeinemc.mods.sodium.api.config.option.Range;
import net.caffeinemc.mods.sodium.api.config.structure.ConfigBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.OptionBuilder;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import java.util.EnumSet;
import static dev.kavora.shaders.settings.VideoOption.*;

/** Sodium owns the renderer transaction. The external page delegates to the current shader. */
public final class SodiumOptions implements ConfigEntryPoint {
    private enum Upscaler { OFF, DLSS, FSR, XeSS }
    private enum Generator { OFF, DLSS, FSR }
    private enum Quality { NATIVE_AA, QUALITY, BALANCED, PERFORMANCE, ULTRA_PERFORMANCE }

    private VideoSettings pending;
    private final StorageEventHandler storage = () -> {
        if (pending != null) pending.save();
        pending = null;
    };

    private static Identifier id(VideoOption option) {
        return Identifier.fromNamespaceAndPath(KavoraShaders.ID,option.key);
    }

    private void stage(VideoOption option,int value) {
        pending = (pending == null ? VideoSettings.current() : pending).with(option,value);
    }

    private OptionBuilder control(ConfigBuilder builder,VideoOption option) {
        if (option.toggle()) {
            var b = builder.createBooleanOption(id(option)).setDefaultValue(option.initial != 0)
                    .setBinding(value -> stage(option,value ? 1 : 0),() -> VideoSettings.current().on(option))
                    .setStorageHandler(storage);
            if (option.restart) b.setFlags(OptionFlag.REQUIRES_GAME_RESTART);
            return b;
        }
        var b = builder.createIntegerOption(id(option)).setRange(new Range(option.min,option.max,option.step))
                .setDefaultValue(option.initial).setValueFormatter(option::format)
                .setBinding(value -> stage(option,value),() -> VideoSettings.current().get(option))
                .setStorageHandler(storage);
        if (option.restart) b.setFlags(OptionFlag.REQUIRES_GAME_RESTART);
        return b;
    }

    private static <E extends Enum<E>> EnumSet<E> available(VideoOption option,Class<E> type) {
        var result = EnumSet.allOf(type);
        var exports = KavoraShaders.SHADERS.exports();
        if (!(option == FRAME_GENERATION ? exports.interpolation() : exports.reconstruction())) {
            result.removeIf(v -> v.ordinal()!=0);
            return result;
        }
        var profile = DeviceProfile.of(RenderSystem.tryGetDevice());
        result.removeIf(v -> v.ordinal()!=0 && (profile == null || !profile.supports(v.ordinal(),option==FRAME_GENERATION)));
        return result;
    }

    private <E extends Enum<E>> OptionBuilder provider(ConfigBuilder builder,VideoOption option,Class<E> type) {
        var values = type.getEnumConstants();
        return builder.createEnumOption(id(option),type)
                .setDefaultValue(values[0])
                .setBinding(value -> stage(option,value.ordinal()),() -> {
                    E selected = values[VideoSettings.current().get(option)];
                    return available(option,type).contains(selected) ? selected : values[0];
                })
                .setAllowedValuesProvider(state -> available(option,type))
                .setEnabledProvider(state -> available(option,type).size()>1)
                .setElementNameProvider(value -> value.ordinal()==0
                        ? Component.translatable("options.off") : Component.literal(value.name()))
                .setStorageHandler(storage).setName(option.label()).setTooltip(option.hint());
    }

    private static int maxMultiplier(ConfigState state) {
        var device = DeviceProfile.of(RenderSystem.tryGetDevice());
        var generator = state.readEnumOption(id(FRAME_GENERATION),Generator.class);
        return device == null ? 1 : device.maxMultiplier(generator.ordinal());
    }

    @Override public void registerConfigLate(ConfigBuilder builder) {
        var mod = builder.registerOwnModOptions().setName("Kavora Shaders")
                .setColorTheme(builder.createColorTheme().setBaseThemeRGB(0x75dfcf));
        var world = builder.createOptionGroup();
        for (var option : new VideoOption[]{ENABLED,LAB_PBR,HORIZON,LOD_DISTANCE,MODELS,MODEL_DETAIL,STREAM_US,TERRAIN_MIB,MODEL_MIB}) {
            var b = control(builder,option);
            if (option==MODEL_MIB || option==MODEL_DETAIL) {
                b.setEnabledProvider(s -> s.readBooleanOption(id(HORIZON)) && s.readBooleanOption(id(MODELS)),id(HORIZON),id(MODELS));
            } else if (option==LOD_DISTANCE || option==MODELS || option==STREAM_US || option==TERRAIN_MIB) {
                b.setEnabledProvider(s -> s.readBooleanOption(id(HORIZON)),id(HORIZON));
            }
            world.addOption(b.setName(option.label()).setTooltip(option.hint()));
        }
        var output = builder.createOptionGroup();
        output.addOption(provider(builder,UPSCALER,Upscaler.class));
        output.addOption(builder.createEnumOption(id(SR_QUALITY),Quality.class).setDefaultValue(Quality.QUALITY)
                .setElementNameProvider(value -> Component.translatable("kv.quality."+value.ordinal()))
                .setBinding(v -> stage(SR_QUALITY,v.ordinal()),() -> Quality.values()[VideoSettings.current().get(SR_QUALITY)])
                .setStorageHandler(storage)
                .setEnabledProvider(s -> s.readEnumOption(id(UPSCALER),Upscaler.class)!=Upscaler.OFF,id(UPSCALER))
                .setName(SR_QUALITY.label()).setTooltip(SR_QUALITY.hint()));
        output.addOption(provider(builder,FRAME_GENERATION,Generator.class));
        output.addOption(builder.createIntegerOption(id(FG_MULTIPLIER))
                .setDefaultValue(FG_MULTIPLIER.initial)
                .setBinding(v -> stage(FG_MULTIPLIER,v),() -> VideoSettings.current().get(FG_MULTIPLIER))
                .setStorageHandler(storage)
                .setValidatorProvider(s -> new Range(FG_MULTIPLIER.min,Math.max(FG_MULTIPLIER.min,maxMultiplier(s)),1),id(FRAME_GENERATION))
                .setEnabledProvider(s -> maxMultiplier(s)>FG_MULTIPLIER.min,id(FRAME_GENERATION))
                .setControlHiddenWhenDisabled(false)
                .setValueFormatter(v -> Component.literal(v+"×"))
                .setName(FG_MULTIPLIER.label()).setTooltip(FG_MULTIPLIER.hint()));
        output.addOption(control(builder,TAA).setName(TAA.label()).setTooltip(TAA.hint())
                .setEnabledProvider(s -> KavoraShaders.SHADERS.exports().reconstruction()
                        && s.readEnumOption(id(UPSCALER),Upscaler.class)==Upscaler.OFF,id(UPSCALER)));
        mod.addPage(builder.createOptionPage().setName(Component.translatable("kv.page.video")).addOptionGroup(world));
        mod.addPage(builder.createOptionPage().setName(Component.translatable("kv.page.reconstruction")).addOptionGroup(output));
        mod.addPage(builder.createExternalPage().setName(Component.translatable("kv.link")).setScreenConsumer(KavoraShaders::openShaderOptions));
    }
}
