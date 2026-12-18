package dev.kavora.shaders.world;

import dev.kavora.shaders.vk.WorldGrid;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.nio.ByteOrder;
import java.util.BitSet;

/** Larger optional window of section replacements. Retain only membership,
 * not a second world snapshot. Shared near pages reference the exact version
 * presented to Sodium. Recycled slots are withdrawn before deferred arrivals. */
final class RegionUpdates {
    private final WorldGrid grid;
    private final BlockCatalog states;
    private final BiomeCatalog biomes;
    private final SceneStream stream;
    private final BitSet pending=new BitSet(), edits=new BitSet(), present=new BitSet(), dirty=new BitSet();
    private final int[] offsets;
    private final int[] ids=new int[4096];
    private int minX,minY,minZ,cursor;
    private boolean first=true;
    private int count;

    RegionUpdates(WorldInputs inputs,BlockCatalog states,BiomeCatalog biomes) {
        grid=inputs.regionGrid;
        stream=inputs.region;
        this.states=states;
        this.biomes=biomes;
        offsets=new int[grid.pages()];
        // A dimension switch can reuse the previous pack's GPU allocation.
        dirty.set(0,grid.pages());
    }

    int count() { return count; }
    boolean ready() { return pending.isEmpty() && edits.isEmpty(); }

    void edit(int x,int y,int z) {
        if (grid.contains(x-minX,y-minY,z-minZ)) edits.set(grid.slot(x,y,z));
    }

    void chunk(int x,int z,boolean loaded) {
        if (first || x<minX || z<minZ || x>=minX+grid.x() || z>=minZ+grid.z()) return;
        for (int y=minY;y<minY+grid.y();y++) {
            int p=grid.slot(x,y,z);
            pending.set(p,loaded);
            if (!loaded) {
                edits.clear(p);
                withdraw(p);
            }
        }
    }

    private void withdraw(int p) {
        if (present.get(p)) {
            present.clear(p);
            offsets[p]=0;
            dirty.set(p);
        }
    }

    void move(int cx,int cy,int cz) {
        int a=cx-grid.x()/2,b=cy-grid.y()/2,c=cz-grid.z()/2;
        if (!first && a==minX && b==minY && c==minZ) return;
        for (int z=c;z<c+grid.z();z++) for (int x=a;x<a+grid.x();x++) {
            boolean same=!first && x>=minX && x<minX+grid.x() && z>=minZ && z<minZ+grid.z();
            if (same && b==minY) continue;
            for (int y=b;y<b+grid.y();y++) {
                if (same && y>=minY && y<minY+grid.y()) continue;
                int p=grid.slot(x,y,z);
                withdraw(p);
                pending.set(p);
                edits.clear(p);
            }
        }
        minX=a;
        minY=b;
        minZ=c;
        first=false;
    }

    void local(int x,int y,int z,int page,boolean loaded) {
        if (!grid.contains(x-minX,y-minY,z-minZ)) return;
        int p=grid.slot(x,y,z);
        pending.clear(p);
        edits.clear(p);
        if (!loaded) {
            withdraw(p);
            return;
        }
        present.set(p);
        dirty.set(p);
        offsets[p]=~page; // negative references address the resident grid
    }

    private void capture(ClientLevel level,int p) {
        int x=minX+Math.floorMod(grid.pageX(p)-minX,grid.x());
        int y=minY+Math.floorMod(grid.pageY(p)-minY,grid.y());
        int z=minZ+Math.floorMod(grid.pageZ(p)-minZ,grid.z());
        int index=level.getSectionIndexFromSectionY(y);
        var chunk=level.getChunkSource().getChunk(x,z,ChunkStatus.FULL,false);
        if (index<0 || index>=level.getSectionsCount() || chunk==null) {
            withdraw(p);
            return;
        }
        var section=chunk.getSection(index);
        int start=stream.bytes()/4;
        var first=section.getBlockState(0,0,0);
        boolean uniform=!section.maybeHas(state->state!=first);
        var out=stream.append(8+BiomeCatalog.BYTES+(uniform?0:4096*4));
        out.putInt(uniform?1:0).putInt(states.handle(first));
        biomes.write(level,section,out);
        if (!uniform) {
            BlockState last=first;
            int id=states.handle(first);
            for (int i=0;i<4096;i++) {
                var state=section.getBlockState(i&15,i>>8,i>>4&15);
                if (state!=last) {
                    id=states.handle(state);
                    last=state;
                }
                ids[i]=id;
            }
            out.asIntBuffer().put(ids);
        }
        offsets[p]=start;
        dirty.set(p);
        present.set(p);
    }

    void flush(ClientLevel level) {
        stream.reset();
        stream.append(16);
        // Amortize arrivals. Local changes and departures are always published
        // this frame. The time slice affects queue latency, never spatial extent.
        long until=System.nanoTime()+650_000;
        while (!ready()) {
            int p=edits.nextSetBit(0);
            if (p>=0) edits.clear(p);
            else {
                p=pending.nextSetBit(cursor);
                if (p<0) p=pending.nextSetBit(0);
                cursor=p+1;
            }
            pending.clear(p);
            capture(level,p);
            if (System.nanoTime()>=until) break;
        }
        count=dirty.cardinality();
        var table=stream.append(Math.multiplyExact(count,8));
        for (int p=dirty.nextSetBit(0);p>=0;p=dirty.nextSetBit(p+1))
            table.putInt(p).putInt(offsets[p]);
        stream.tail(0).order(ByteOrder.nativeOrder()).putInt(count).putInt(minX).putInt(minY).putInt(minZ);
        dirty.clear();
    }
}
