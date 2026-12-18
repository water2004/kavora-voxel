package dev.kavora.shaders.shader.pack;

import net.minecraft.network.chat.Component;
import java.util.Locale;
import java.math.BigDecimal;

final class ShaderOption {
    final PackControls owner;
    final dev.kavora.shaders.vk.PackSpec.Option spec;
    final int index;
    final dev.kavora.shaders.vk.Expressions.Value enabled;
    private enum Unit { TOGGLE, PCT, PX, EV, NUMBER }

    public final int initial, min, max, step;
    public final String key;
    private final Unit unit;

    ShaderOption(PackControls owner,dev.kavora.shaders.vk.PackSpec.Option spec,int index) {
        this.owner=owner;
        this.spec=spec;
        this.index=index;
        initial=spec.initial();
        min=spec.min();
        max=spec.max();
        step=spec.step();
        unit=Unit.valueOf(spec.unit());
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
            case EV -> Component.literal(String.format(Locale.ROOT, "%+.1f EV", value/10.));
            case NUMBER -> Component.literal(Integer.toString(value));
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
            return spec.accepts(value) ? value : null;
        } catch (NumberFormatException | ArithmeticException invalid) {
            return null;
        }
    }

}
