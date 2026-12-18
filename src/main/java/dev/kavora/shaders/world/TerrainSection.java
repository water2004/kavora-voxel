package dev.kavora.shaders.world;

import java.io.*;
import java.util.Arrays;

/**
 * One immutable 16³ section. The root and successive groups of eight
 * siblings are in breadth-first order. Any prefix ending at a level is
 * a drawable tree. Children are ordered X, Z, Y from least significant bit.
 * A zero child link means a homogeneous cube, including empty space.
 */
final class TerrainSection {
    static final int SOLID=2, WATER=3, LEAVES=4, GLASS=5, PARTIAL=6, EMISSIVE=7;
    static final int OPAQUE=256, FLUID=512;
    static final int LIGHT=1<<29, LIQUID=1<<30;
    static final int ID=8191; // up to 4096 distinct states plus air
    private static final int MAX_NODES=1+8+64+512+4096;
    final String[] names;
    final int[] flags;
    final int[] nodes;
    final int[] lengths;
    final int weight;

    private TerrainSection(String[] names, int[] flags, int[] nodes, int[] lengths) {
        this.names=names;
        this.flags=flags;
        this.nodes=nodes;
        this.lengths=lengths;
        int bytes=144+nodes.length*4;
        for (int i=1; i<names.length; i++) bytes+=80+2*names[i].length();
        weight=bytes;
    }

    static int kind(int flags) { return (flags>>4)&15; }
    static int child(int node) { return (node>>>13)&1023; }

    int at(int x,int y,int z) {
        int node=nodes[0];
        for (int bit=3; child(node)!=0; bit--) {
            int octant=((x>>bit)&1) | (((z>>bit)&1)<<1) | (((y>>bit)&1)<<2);
            node=nodes[child(node)*8-7+octant];
        }
        return node&ID;
    }

    // Scratch is reused for every populated section of a packet.
    static final class Builder {
        final int[] cells=new int[4096];
        final int[] flags=new int[4097];
        private final int[] tree=new int[MAX_NODES], order=new int[MAX_NODES];
        private int next;

        TerrainSection build(String[] names) {
            next=1;
            fill(0,0,0,0,16);
            int[] lengths=new int[5];
            int first=0, end=1, tail=1;
            order[0]=0;
            for (int level=4; level>=0; level--) {
                lengths[level]=end;
                for (int i=first; i<end; i++) {
                    int node=tree[order[i]];
                    int group=child(node);
                    if (group!=0) {
                        node=(node&~(1023<<13)) | ((tail+7)>>3)<<13;
                        for (int k=0; k<8; k++) order[tail++]=(group*8-7)+k;
                    }
                    order[i]=node;
                }
                first=end;
                end=tail;
            }
            return new TerrainSection(names,Arrays.copyOf(flags,names.length),
                    Arrays.copyOf(order,tail),lengths);
        }

        private void fill(int index,int x,int y,int z,int size) {
            if (size==1) {
                int id=cells[(y<<8)|(z<<4)|x];
                tree[index]=id | (kind(flags[id])==EMISSIVE ? LIGHT : 0)
                        | ((flags[id]&FLUID)!=0 ? LIQUID : 0);
                return;
            }
            int half=size>>1, start=next;
            next+=8;
            int lo=size, hi=-1, tags=0;
            boolean uniform=true;
            for (int i=0; i<8; i++) {
                int dy=(i>>2)*half;
                fill(start+i,x+(i&1)*half,y+dy,z+((i>>1)&1)*half,half);
                int sub=tree[start+i];
                tags|=sub&(LIGHT|LIQUID);
                uniform &= sub==tree[start] && child(sub)==0;
                if (sub==0) continue;
                lo=Math.min(lo,dy+((sub>>>23)&7));
                hi=Math.max(hi,dy+((sub>>>26)&7));
            }
            if (uniform) {
                next=start;
                int id=tree[start]&ID;
                tree[index]=id==0 ? 0 : id | tags | (Math.min(8,size)-1)<<26;
                return;
            }
            // Prefer the most frequent occupied state, with exposed top
            // children breaking ties. Never choose air for a nonempty node.
            int best=0, score=-1;
            for (int i=7; i>=0; i--) {
                int id=tree[start+i]&ID;
                if (id==0) continue;
                int votes=(flags[id]&255)==0 ? 0 : 8;
                for (int j=0; j<8; j++) if ((tree[start+j]&ID)==id) votes++;
                if (votes>score) { score=votes; best=id; }
            }
            // Inclusive local vertical bounds retain thin floors within a
            // coarser cell. Root traversal always descends a mixed root.
            int bounds=size==16 ? 0 : (lo<<23)|(hi<<26);
            tree[index]=tags | best | ((start+7)>>3)<<13 | bounds;
        }
    }

    void write(DataOutputStream out) throws IOException {
        out.writeShort(names.length-1);
        for (int i=1; i<names.length; i++) {
            out.writeUTF(names[i]);
            out.writeShort(flags[i]);
        }
        out.writeShort(nodes.length);
        for (int node : nodes) out.writeInt(node);
    }

    static TerrainSection read(DataInputStream in) throws IOException {
        int size=in.readUnsignedShort();
        if (size<1 || size>4096) throw new IOException("Bad section palette");
        String[] names=new String[size+1];
        int[] flags=new int[size+1];
        for (int i=1; i<=size; i++) {
            names[i]=in.readUTF();
            flags[i]=in.readUnsignedShort();
        }
        int n=in.readUnsignedShort();
        if (n<1 || n>MAX_NODES) throw new IOException("Bad tree length");
        int[] nodes=new int[n], lengths=new int[5];
        int first=0, end=1, tail=1;
        for (int level=4; level>=0; level--) {
            lengths[level]=end;
            for (int i=first; i<end; i++) {
                int node=in.readInt();
                if ((node&ID)>size) throw new IOException("Invalid voxel state");
                if (child(node)!=0) {
                    if (level==0 || child(node)*8-7!=tail || tail+8>n)
                        throw new IOException("Invalid child pointer");
                    tail+=8;
                }
                nodes[i]=node;
            }
            first=end;
            end=tail;
        }
        if (tail!=n) throw new IOException("Unreachable terrain nodes");
        return new TerrainSection(names,flags,nodes,lengths);
    }
}
