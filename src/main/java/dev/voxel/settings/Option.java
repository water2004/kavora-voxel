package dev.voxel.settings;

import net.minecraft.network.chat.Component;
import java.util.Locale;
import java.math.BigDecimal;

public enum Option {
    ENABLED(Page.VIDEO, 1, 0, 1, 1, Unit.TOGGLE),
    HORIZON(Page.VIDEO, 1, 0, 1, 1, Unit.TOGGLE, true),
    MODELS(Page.VIDEO, 1, 0, 1, 1, Unit.TOGGLE, true),
    STREAM_US(Page.VIDEO, 600, 100, 5000, 50, Unit.US),
    TERRAIN_MIB(Page.VIDEO, 128, 32, Unit.BUFFER_MIB, 32, Unit.MEM, true),
    MODEL_MIB(Page.VIDEO, 0, 0, Unit.BUFFER_MIB, 32, Unit.MEM, true),

    UPSCALER(Page.RECONSTRUCTION, 0, 0, 3, 1, Unit.CHOICE),
    SR_QUALITY(Page.RECONSTRUCTION, 1, 0, 4, 1, Unit.CHOICE),
    FRAME_GENERATION(Page.RECONSTRUCTION, 0, 0, 2, 1, Unit.CHOICE),
    TAA(Page.RECONSTRUCTION, 1, 0, 1, 1, Unit.TOGGLE),
    LAB_PBR(Page.QUALITY, 1, 0, 1, 1, Unit.TOGGLE, true),
    FULL_CLOUDS(Page.QUALITY, 0, 0, 1, 1, Unit.TOGGLE),
    FULL_SKY(Page.QUALITY, 0, 0, 1, 1, Unit.TOGGLE),
    SHADOW_MODE(Page.QUALITY, 0, 0, 1, 1, Unit.TOGGLE),
    SHADOW_TEXELS(Page.QUALITY, 8, 2, 16, 1, Unit.PX),
    PARTICLES(Page.QUALITY, 1, 0, 1, 1, Unit.TOGGLE),
    MODEL_DETAIL(Page.QUALITY, 100, 25, 400, 5, Unit.PCT),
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

    public enum Page { VIDEO, QUALITY, RECONSTRUCTION, LIGHT, SKY, WATER, IMAGE;
        public Component title() { return Component.translatable("kv.page." + name().toLowerCase(Locale.ROOT)); }
    }
    enum Unit {
        TOGGLE, CHOICE, PCT, PX, US, MEM, EV;
        // The world buffer uses signed int byte offsets. The final allocation
        // also accounts for other regions and the device's descriptor range.
        static final int BUFFER_MIB = Math.ceilDiv(Integer.MAX_VALUE, 1 << 20);
    }

    public final Page page;
    public final int initial, min, max, step;
    public final String key;
    public final boolean restart;
    private final Unit unit;

    Option(Page page, int initial, int min, int max, int step, Unit unit) {
        this(page, initial, min, max, step, unit, false);
    }

    Option(Page page, int initial, int min, int max, int step, Unit unit, boolean restart) {
        this.page=page;
        this.initial=initial;
        this.min=min;
        this.max=max;
        this.step=step;
        this.unit=unit;
        this.restart=restart;
        this.key=name().toLowerCase(Locale.ROOT);
    }

    public boolean video() { return page == Page.VIDEO; }
    boolean choice() { return unit == Unit.CHOICE; }

    private boolean supported(int id) {
        if (id == 0 || this == SR_QUALITY) return true;
        var profile = dev.voxel.vk.DeviceProfile.of(com.mojang.blaze3d.systems.RenderSystem.tryGetDevice());
        return profile != null && profile.supports(id, this == FRAME_GENERATION);
    }

    int cycle(int value, int direction) {
        do value = Math.floorMod(value + direction, max+1);
        while (!supported(value));
        return value;
    }

    public boolean toggle() { return unit == Unit.TOGGLE; }
    public Component label() { return Component.translatable("kv.option." + key); }
    public Component hint() {
        var text=Component.translatable("kv.option." + key + ".tip");
        if (restart) text.append("\n").append(Component.translatable("kv.restart").withColor(0xffbf70));
        return text;
    }

    public Component format(int value) {
        if(this==SHADOW_MODE) return Component.translatable(value==0 ? "kv.shadow.soft" : "kv.shadow.ray");
        if(this==CLOUD_RENDERING) return Component.translatable(value==0 ? "kv.cloud.standard" : "kv.cloud.detailed");
        return switch (unit) {
            case CHOICE -> this == SR_QUALITY ? Component.translatable("kv.quality." + value)
                    : value == 0 ? Component.translatable("options.off")
                    : Component.literal(switch(value) { case 1 -> "DLSS"; case 2 -> "FSR"; default -> "XeSS"; });
            case TOGGLE -> Component.translatable(value == 0 ? "options.off" : "options.on");
            case PCT -> Component.literal(value + "%");
            case PX -> Component.literal(value + " px");
            case US -> Component.literal(input(value)+" ms");
            case MEM -> value==0 ? Component.translatable("kv.auto") : Component.literal(value+" MiB");
            case EV -> Component.literal(String.format(Locale.ROOT, "%+.1f EV", value/10.));
        };
    }

    private int decimalPlaces() {
        return switch (unit) { case EV -> 1; case US -> 3; default -> 0; };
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

    public boolean available(Settings value) {
        return switch (this) {
            case UPSCALER, FRAME_GENERATION -> value.get(this) != 0 || cycle(0, 1) != 0;
            case SR_QUALITY -> value.get(UPSCALER) != 0 && UPSCALER.supported(value.get(UPSCALER));
            case TAA -> value.get(UPSCALER) == 0 || !UPSCALER.supported(value.get(UPSCALER));
            case MODEL_DETAIL -> value.on(HORIZON) && value.on(MODELS);
            case FULL_CLOUDS, COVER, CLOUD_SHADOW, CLOUD_RENDERING -> value.on(CLOUDS);
            case SHAFTS -> value.get(FOG) > 0;
            default -> true;
        };
    }
}
