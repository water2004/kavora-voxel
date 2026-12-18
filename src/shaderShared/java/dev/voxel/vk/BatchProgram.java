package dev.voxel.vk;

import java.util.Map;

/** A reusable, fixed-layout compute batch. Push constants and workgroups
 * are evaluated at resize time. CloudModel expands the layer schedule at build time. */
record BatchProgram(String data, Map<String,String> variables, String arenaBytes, String inputBytes,
                    Kernel[] kernels, Command[] commands) {
    record Kernel(String shader, int channels) {}
    record Command(int kernel, String[] groups, String[] args) {}
    record Job(int kernel, int x, int y, int z, int[] args) {}
    record Plan(long arenaBytes, long inputBytes, Job[] jobs) {}

    Plan plan(int width,int height,int mode) {
        var e=new Expressions();
        for (String name:new String[]{"w","h","mode"}) e.declare(name);
        e.set("w",width);
        e.set("h",height);
        e.set("mode",mode);
        variables.forEach((key,expr)-> {
            var v=e.compile(expr);
            e.declare(key);
            e.set(key,v.get());
        });
        var jobs=new Job[commands.length];
        for (int i=0;i<commands.length;i++) {
            var c=commands[i];
            if (c.kernel<0 || c.kernel>=kernels.length || c.args.length!=16 || c.groups.length!=3)
                throw new IllegalArgumentException("Invalid compute batch command " + i);
            var sizes=e.compile(c.groups);
            int[] args=new int[16];
            for(int k=0;k<args.length;k++) args[k]=(int)e.compile(c.args[k]).get();
            jobs[i]=new Job(c.kernel,sizes[0].size(),sizes[1].size(),sizes[2].size(),args);
        }
        return new Plan((long)e.compile(arenaBytes).get(),(long)e.compile(inputBytes).get(),jobs);
    }
}
