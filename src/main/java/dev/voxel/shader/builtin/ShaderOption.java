package dev.voxel.shader.builtin;

import dev.voxel.settings.ConfigFile;
import net.minecraft.network.chat.Component;
import java.util.Locale;
import java.math.BigDecimal;

public enum ShaderOption implements ConfigFile.Key {
    FULL_CLOUDS(Page.QUALITY, 0, 0, 1, 1, Unit.TOGGLE),
    FULL_SKY(Page.QUALITY, 0, 0, 1, 1, Unit.TOGGLE),
    SHADOW_MODE(Page.QUALITY, 0, 0, 1, 1, Unit.TOGGLE),
    SHADOW_TEXELS(Page.QUALITY, 8, 2, 16, 1, Unit.PX),
    PARTICLES(Page.QUALITY, 1, 0, 1, 1, Unit.TOGGLE),
    SUN(Page.LIGHT, 100, 0, 250, 5, Unit.PCT),
    SKY_LIGHT(Page.LIGHT, 100, 0, 250, 5, Unit.PCT),
    LAMPS(Page.LIGHT, 100, 0, 300, 5, Unit.PCT),
    BOUNCE(Page.LIGHT, 100, 0, 200, 5, Unit.PCT),
    SHADOWS(Page.LIGHT, 100, 0, 100, 5, Unit.PCT),
    OCCLUSION(Page.LIGHT, 100, 0, 100, 5, Unit.PCT),
    EMISSIVE(Page.LIGHT, 100, 0, 250, 5, Unit.PCT),
    GLASS_TINT(Page.LIGHT, 100, 0, 150, 5, Unit.PCT),
    CLOUDS(Page.SKY, 1, 0, 1, 1, Unit.TOGGLE),
    CLOUD_RENDERING(Page.SKY, 1, 0, 1, 1, Unit.TOGGLE),
    COVER(Page.SKY, 100, 0, 200, 5, Unit.PCT),
    CLOUD_SHADOW(Page.SKY, 100, 0, 100, 5, Unit.PCT),
    GALAXY(Page.SKY, 100, 0, 300, 5, Unit.PCT),
    STARS(Page.SKY, 100, 0, 300, 5, Unit.PCT),
    FOG(Page.SKY, 100, 0, 250, 5, Unit.PCT),
    SHAFTS(Page.SKY, 100, 0, 250, 5, Unit.PCT),
    WAVES(Page.WATER, 100, 0, 250, 5, Unit.PCT),
    ABSORPTION(Page.WATER, 100, 5, 250, 5, Unit.PCT),
    CAUSTICS(Page.WATER, 100, 0, 200, 5, Unit.PCT),
    BEAMS(Page.WATER, 100, 0, 250, 5, Unit.PCT),
    WETNESS(Page.WATER, 100, 0, 150, 5, Unit.PCT),
    RIPPLES(Page.WATER, 100, 0, 200, 5, Unit.PCT),
    AUTO_EXPOSURE(Page.IMAGE, 1, 0, 1, 1, Unit.TOGGLE),
    EXPOSURE(Page.IMAGE, 0, -40, 40, 1, Unit.EV),
    BLOOM(Page.IMAGE, 100, 0, 250, 5, Unit.PCT),
    VIGNETTE(Page.IMAGE, 100, 0, 250, 5, Unit.PCT),
    SATURATION(Page.IMAGE, 100, 0, 200, 5, Unit.PCT),
    CONTRAST(Page.IMAGE, 100, 50, 150, 1, Unit.PCT),
    WARMTH(Page.IMAGE, 0, -100, 100, 5, Unit.PCT);

    public enum Page { QUALITY, LIGHT, SKY, WATER, IMAGE;
        public Component title() { return Component.translatable("kv.page." + name().toLowerCase(Locale.ROOT)); }
    }
    private enum Unit { TOGGLE, PCT, PX, EV }

    public final Page page;
    public final int initial, min, max, step;
    public final String key;
    private final ConfigFile.Field field;
    private final Unit unit;

    ShaderOption(Page page, int initial, int min, int max, int step, Unit unit) {
        this.page=page;
        this.initial=initial;
        this.min=min;
        this.max=max;
        this.step=step;
        this.unit=unit;
        this.key=name().toLowerCase(Locale.ROOT);
        this.field=new ConfigFile.Field(key,initial,min,max,toggle());
    }

    public ConfigFile.Field field() { return field; }
    public boolean toggle() { return unit == Unit.TOGGLE; }
    public Component label() { return Component.translatable("kv.option." + key); }
    public Component hint() {
        return Component.translatable("kv.option." + key + ".tip");
    }

    public Component format(int value) {
        if(this==SHADOW_MODE) return Component.translatable(value==0 ? "kv.shadow.soft" : "kv.shadow.ray");
        if(this==CLOUD_RENDERING) return Component.translatable(value==0 ? "kv.cloud.standard" : "kv.cloud.detailed");
        return switch (unit) {
            case TOGGLE -> Component.translatable(value == 0 ? "options.off" : "options.on");
            case PCT -> Component.literal(value + "%");
            case PX -> Component.literal(value + " px");
            case EV -> Component.literal(String.format(Locale.ROOT, "%+.1f EV", value/10.));
        };
    }

    private int decimalPlaces() {
        return unit == Unit.EV ? 1 : 0;
    }

    String input(int value) {
        return BigDecimal.valueOf(value, decimalPlaces()).stripTrailingZeros().toPlainString();
    }

    Integer parse(String text) {
        if (text.indexOf('e') >= 0 || text.indexOf('E') >= 0) return null;
        try {
            int value = new BigDecimal(text.strip()).movePointRight(decimalPlaces()).intValueExact();
            return value >= min && value <= max ? value : null;
        } catch (NumberFormatException | ArithmeticException invalid) {
            return null;
        }
    }

    public boolean available(ShaderSettings value) {
        return switch (this) {
            case FULL_CLOUDS, COVER, CLOUD_SHADOW, CLOUD_RENDERING -> value.on(CLOUDS);
            case SHAFTS -> value.get(FOG) > 0;
            default -> true;
        };
    }
}
