package dev.voxel.settings;

import dev.voxel.KavoraVoxel;
import net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint;
import net.caffeinemc.mods.sodium.api.config.StorageEventHandler;
import net.caffeinemc.mods.sodium.api.config.option.Range;
import net.caffeinemc.mods.sodium.api.config.structure.ConfigBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.OptionBuilder;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import static dev.voxel.settings.Option.*;

/** Sodium owns renderer activation and streaming resources. The link opens the quality menu. */
public final class SodiumOptions implements ConfigEntryPoint {
    private Settings pending;

    private static Identifier id(Option option) {
        return Identifier.fromNamespaceAndPath(KavoraVoxel.ID, option.key);
    }

    private void stage(Option option, int value) {
        pending = (pending == null ? Settings.saved() : pending).with(option, value);
    }

    @Override public void registerConfigLate(ConfigBuilder builder) {
        var mod = builder.registerOwnModOptions().setName("Kavora Voxel")
                .setColorTheme(builder.createColorTheme().setBaseThemeRGB(0x75dfcf));
        StorageEventHandler storage = () -> {
            if (pending != null) pending.save();
            pending = null;
        };
        var group = builder.createOptionGroup();
        for (Option o : Option.values()) {
            if (!o.video()) continue;
            OptionBuilder control;
            if (o.toggle()) {
                control = builder.createBooleanOption(id(o)).setDefaultValue(o.initial != 0)
                        .setBinding(value -> stage(o, value ? 1 : 0), () -> Settings.saved().on(o))
                        .setStorageHandler(storage);
            } else {
                control = builder.createIntegerOption(id(o)).setRange(new Range(o.min, o.max, o.step))
                        .setDefaultValue(o.initial).setValueFormatter(o::format)
                        .setBinding(value -> stage(o, value), () -> Settings.saved().get(o))
                        .setStorageHandler(storage);
            }
            if (o == MODEL_MIB) {
                control.setEnabledProvider(state -> state.readBooleanOption(id(HORIZON)) && state.readBooleanOption(id(MODELS)),
                        id(HORIZON), id(MODELS));
            } else if (o == MODELS || o == STREAM_US || o == TERRAIN_MIB) {
                control.setEnabledProvider(state -> state.readBooleanOption(id(HORIZON)), id(HORIZON));
            }
            group.addOption(control.setName(o.label()).setTooltip(o.hint()));
        }
        mod.addPage(builder.createOptionPage().setName(Page.VIDEO.title()).addOptionGroup(group));
        mod.addPage(builder.createExternalPage().setName(Component.translatable("kv.link"))
                .setScreenConsumer(SettingsScreen::open));
    }
}
