package dev.voxel.shader.pack;

import dev.voxel.settings.ConfigFile;
import net.minecraft.network.chat.Component;
import java.util.Locale;
import java.math.BigDecimal;

final class ShaderOption implements ConfigFile.Key {
    final PackControls owner;
    final dev.voxel.vk.PackSpec.Option spec;
    final int index;
    final dev.voxel.vk.Expressions.Value enabled;
    private enum Unit { TOGGLE, PCT, PX, EV }

    public final String page;
    public final int initial, min, max, step;
    public final String key;
    private final ConfigFile.Field field;
    private final Unit unit;

    ShaderOption(PackControls owner,dev.voxel.vk.PackSpec.Option spec,int index) {
        this.owner=owner;
        this.spec=spec;
        this.index=index;
        page=spec.page();
        initial=spec.initial();
        min=spec.min();
        max=spec.max();
        step=spec.step();
        unit=Unit.valueOf(spec.unit());
        key=spec.key();
        field=new ConfigFile.Field(key,initial,min,max,toggle());
        enabled=owner.values.compile(spec.enabled()==null?"1":spec.enabled());
        if (spec.labels()!=null && spec.labels().length!=max-min+1)
            throw new IllegalArgumentException("Invalid labels for "+key);
    }

    public ConfigFile.Field field() { return field; }
    public boolean toggle() { return unit == Unit.TOGGLE; }
    public Component label() { return owner.text("kv.option."+key,key); }
    public Component hint() {
        return owner.text("kv.option."+key+".tip","");
    }

    public Component format(int value) {
        if (spec.labels()!=null) {
            String label=spec.labels()[value-min];
            return owner.text(label,label);
        }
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

}
