package dev.voxel.render;

import dev.voxel.vk.RenderLayout.Unit;
import net.minecraft.network.chat.Component;
import java.util.Locale;
import java.math.BigDecimal;

final class ShaderOption {
    final QualityControls owner;
    final dev.voxel.vk.RenderLayout.Option spec;
    final int index;
    final dev.voxel.vk.Expressions.Value enabled;

    public final int initial, min, max, step;
    public final String key;
    private final Unit unit;

    ShaderOption(QualityControls owner,dev.voxel.vk.RenderLayout.Option spec,int index) {
        this.owner=owner;
        this.spec=spec;
        this.index=index;
        initial=spec.initial();
        min=spec.min();
        max=spec.max();
        step=spec.step();
        unit=spec.unit();
        key=spec.key();
        enabled=owner.values.compile(spec.enabled()==null?"1":spec.enabled());
    }

    public boolean toggle() { return unit == Unit.TOGGLE; }
    boolean cycle() { return toggle() || spec.choices()!=null; }
    int advance(int value,int direction) {
        if (toggle()) return 1-value;
        if (!cycle()) return Math.clamp((long)value+direction*(long)step,min,max);
        var choices=spec.choices();
        return choices[Math.floorMod(spec.indexOf(value)+direction,choices.length)];
    }
    public Component label() { return owner.text("kv.option."+key,key); }
    public Component hint() {
        return owner.text("kv.option."+key+".tip","");
    }

    public Component format(int value) {
        if (spec.labels()!=null) {
            String label=spec.labels()[spec.indexOf(value)];
            return owner.text(label,label);
        }
        return switch (unit) {
            case TOGGLE -> Component.translatable(value == 0 ? "options.off" : "options.on");
            case PCT -> Component.literal(value + "%");
            case PX -> Component.literal(value + " px");
            case EV -> Component.literal(String.format(Locale.ROOT, "%+.1f EV", unit.value(value)));
            case SECONDS -> Component.literal(input(value)+" s");
            case BLOCKS -> Component.translatable("kv.blocks",value);
            case NUMBER -> Component.literal(Integer.toString(value));
        };
    }

    private int decimalPlaces() {
        return unit == Unit.EV || unit == Unit.SECONDS ? 1 : 0;
    }

    String input(int value) {
        return BigDecimal.valueOf(value, decimalPlaces()).stripTrailingZeros().toPlainString();
    }

    Integer parse(String text) {
        if (text.indexOf('e') >= 0 || text.indexOf('E') >= 0) return null;
        try {
            int value = new BigDecimal(text.strip()).movePointRight(decimalPlaces()).intValueExact();
            return spec.accepts(value) ? value : null;
        } catch (NumberFormatException | ArithmeticException invalid) {
            return null;
        }
    }

}
