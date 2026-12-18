package dev.kavora.shaders.settings;

import net.minecraft.network.chat.Component;
import java.math.BigDecimal;
import java.util.Locale;

/** Resource ingestion, geometry residency and output policy are owned by the host. */
public enum VideoOption {
    ENABLED(1,Unit.TOGGLE,false),
    LAB_PBR(1,Unit.TOGGLE,true),
    HORIZON(1,Unit.TOGGLE,true),
    LOD_DISTANCE(Unit.MAX_RADIUS,1,Unit.MAX_RADIUS,1,Unit.CHUNKS,false),
    MODELS(1,Unit.TOGGLE,true),
    MODEL_DETAIL(100,25,400,5,Unit.PCT,false),
    STREAM_US(600,100,5000,50,Unit.US,false),
    TERRAIN_MIB(128,32,Unit.BUFFER_MIB,32,Unit.MEM,true),
    MODEL_MIB(0,0,Unit.BUFFER_MIB,32,Unit.MEM,true),
    UPSCALER(0,0,3,1,Unit.MODE,false),
    SR_QUALITY(1,0,4,1,Unit.MODE,false),
    FRAME_GENERATION(0,0,2,1,Unit.MODE,false),
    FG_MULTIPLIER(2,2,Integer.MAX_VALUE,1,Unit.MODE,false),
    TAA(1,Unit.TOGGLE,false);

    enum Unit {
        TOGGLE, MODE, PCT, US, MEM, CHUNKS;
        static final int MAX_RADIUS=dev.kavora.shaders.world.DistantWindow.DIAMETER/2;
        // World buffer offsets are signed ints. WorldLayout checks device limits.
        static final int BUFFER_MIB = Math.ceilDiv(Integer.MAX_VALUE,1 << 20);
    }

    final int initial, min, max, step;
    final boolean restart;
    final String key;
    private final Unit unit;

    VideoOption(int initial, Unit unit, boolean restart) {
        this(initial,0,1,1,unit,restart);
    }

    VideoOption(int initial, int min, int max, int step, Unit unit, boolean restart) {
        this.initial = initial;
        this.min = min;
        this.max = max;
        this.step = step;
        this.restart = restart;
        this.unit = unit;
        key = name().toLowerCase(Locale.ROOT);
    }

    public boolean toggle() { return unit == Unit.TOGGLE; }
    Component label() { return Component.translatable("kv.option."+key); }
    Component hint() { return Component.translatable("kv.option."+key+".tip"); }
    Component format(int value) {
        return switch(unit) {
            case CHUNKS -> Component.translatable("options.chunks",value);
            case PCT -> Component.literal(value+"%");
            case US -> Component.literal(BigDecimal.valueOf(value,3).stripTrailingZeros().toPlainString()+" ms");
            case MEM -> value==0 ? Component.translatable("kv.auto") : Component.literal(value+" MiB");
            default -> throw new IllegalArgumentException("No slider for "+key);
        };
    }
}
