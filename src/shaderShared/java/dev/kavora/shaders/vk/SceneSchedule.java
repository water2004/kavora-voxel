package dev.kavora.shaders.vk;

import dev.kavora.shaders.vk.SceneSpec.Stage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Positions between ordered passes. Position zero draws before opening the
 * graph command buffer. A scene boundary cannot itself be conditional. */
final class SceneSchedule {
    private final Map<Stage,Integer> positions;
    private final Map<Integer,List<Stage>> draws=new java.util.HashMap<>();
    private final int complete;

    SceneSchedule(PackSpec spec,Map<Stage,Integer> positions) throws IOException {
        this.positions=new EnumMap<>(Stage.class);
        this.positions.putAll(positions);
        int last=0;
        var declared=positions.keySet().iterator();
        for (var stage:Stage.values()) {
            boolean needed=stage.scheduled && spec.capture!=null && (stage!=Stage.hand || spec.capturesHand());
            if (needed!=positions.containsKey(stage))
                throw new IOException((needed?"Missing":"Unexpected")+" scene draw "+stage);
            if (!needed) continue;
            int at=positions.get(stage);
            if (declared.next()!=stage || at<last || at>=spec.steps.length) throw new IOException("Invalid scene order at "+stage);
            draws.computeIfAbsent(at,k->new ArrayList<>()).add(stage);
            last=at;
        }
        complete=last;
    }

    int position(Stage stage) { return positions.getOrDefault(stage,0); }
    boolean available(Stage stage,int pass) { return position(stage)<=pass; }
    boolean complete(int pass) { return pass>=complete; }
    List<Stage> at(int pass) { return draws.getOrDefault(pass,List.of()); }
}
