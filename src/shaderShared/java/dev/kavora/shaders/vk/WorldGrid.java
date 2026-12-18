package dev.kavora.shaders.vk;

/** Dimensions in Minecraft sections. The backing pages form an XZY ring. */
public record WorldGrid(int x, int y, int z) {
    public WorldGrid {
        if (x<=0 || y<=0 || z<=0) throw new IllegalArgumentException("Positive section counts required");
        // Offsets into a captured cell stream use signed byte offsets on the upload path.
        Math.multiplyExact(Math.multiplyExact(x,z),Math.multiplyExact(y,4096*8));
    }

    public int columns() { return x*z; }
    public int pages() { return columns()*y; }
    public int maskWords() { return Math.ceilDiv(pages(), Integer.SIZE); }
    public int slot(int sx, int sy, int sz) {
        return Math.floorMod(sx,x)+x*(Math.floorMod(sz,z)+z*Math.floorMod(sy,y));
    }
    public int pageX(int p) { return p%x; }
    public int pageY(int p) { return p/columns(); }
    public int pageZ(int p) { return p/x%z; }
    public boolean contains(int dx,int dy,int dz) {
        return dx>=0 && dx<x && dy>=0 && dy<y && dz>=0 && dz<z;
    }
    public static int origin(int camera,int current,int sections) {
        int radius=sections*8;
        // Use hysteresis only where the camera will remain inside the window.
        if (sections>1 && Math.abs(camera-current-radius)<=9) return current;
        return (camera-radius+8)&~15;
    }
}
