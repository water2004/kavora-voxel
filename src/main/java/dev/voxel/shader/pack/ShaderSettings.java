package dev.voxel.shader.pack;

import java.util.Arrays;
import java.util.Map;

final class ShaderSettings {
    final PackControls owner;
    private final int[] values;

    ShaderSettings(PackControls owner,int[] values) { this.owner=owner; this.values=values; }
    int get(ShaderOption option) { return values[option.index]; }
    boolean same(ShaderSettings other) { return Arrays.equals(values,other.values); }

    ShaderSettings with(ShaderOption option,int value) {
        if (get(option)==value) return this;
        int[] next=values.clone();
        next[option.index]=Math.clamp(value,option.min,option.max);
        return new ShaderSettings(owner,next);
    }

    ShaderSettings with(Map<String,Integer> changes) {
        var next=this;
        for(var e:changes.entrySet()) next=next.with(owner.options.get(e.getKey()),e.getValue());
        return next;
    }

    boolean save() {
        if (!same(owner.saved) && !owner.file.save(values)) return false;
        owner.saved=this;
        owner.preview(this);
        return true;
    }
}
