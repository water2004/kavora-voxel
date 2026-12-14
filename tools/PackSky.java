import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.Inflater;
import static java.lang.Math.*;

/**
 * Offline only. Run "java tools/PackSky.java <NASA EXR directory>" at the project root.
 * See src/main/resources/sky/NOTICE.txt for exact inputs. No network or build-time dependency.
 */
class PackSky {
    static final int W = 8192, H = W / 2, ROWS = 1024, FACE = 160;
    static final Path OUT = Path.of("src/main/resources/sky");

    public static void main(String[] args) throws Exception {
        Path source = Path.of(args[0]);
        Files.createDirectories(OUT);
        band(read(source, "milkyway", "d319113f35e45f7f66f2844f088639cc07cda74a5049299a6098d41e2ade3d28"));
        stars(read(source, "hiptyc", "2c60e46b90e213b3165dcacb348e2c66e5842741abcac0c24102ae772bc53e0c"));
    }

    // These two specific files are BGR half, scanline ZIP, 16 rows per chunk.
    // Decode the original samples directly. Avoid a display transfer function or a third-party build tool.
    static float[][] read(Path folder, String name, String hash) throws Exception {
        var bytes = Files.readAllBytes(folder.resolve(name + "_2020_8k_gal.exr"));
        var actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        if (!actual.equals(hash)) throw new IOException(name + " SHA-256 mismatch: " + actual);
        var file = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        file.position(8);
        while (file.get() != 0) {
            while (file.get() != 0) {} // attribute name
            while (file.get() != 0) {} // type
            int n = file.getInt();
            file.position(file.position() + n);
        }
        var offsets = file.asLongBuffer();
        var rgb = new float[3][W*H];
        byte[] temp = new byte[16*3*W*2];
        byte[] rows = new byte[temp.length];
        try (Inflater z = new Inflater()) {
            for (int chunk = 0; chunk < H/16; chunk++) {
                file.position(toIntExact(offsets.get(chunk)));
                int y = file.getInt(), size = file.getInt();
                if (size == rows.length) file.get(rows);
                else {
                    z.reset();
                    z.setInput(bytes, file.position(), size);
                    if (z.inflate(temp) != temp.length) throw new IOException("Invalid EXR chunk");
                    for (int i = 1; i < temp.length; i++) temp[i] += (byte)(temp[i-1] - 128);
                    for (int i = 0; i < temp.length/2; i++) {
                        rows[2*i] = temp[i];
                        rows[2*i+1] = temp[i+temp.length/2];
                    }
                }
                var data = ByteBuffer.wrap(rows).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
                for (int row = y; row < y+16; row++) for (int c = 2; c >= 0; c--)
                    for (int x = 0; x < W; x++) rgb[c][row*W+x] = Float.float16ToFloat(data.get());
            }
        }
        return rgb;
    }

    static int unorm(double x) { return (int)round(255*clamp(x, 0, 1)); }

    // Encode intensity and a warm/cool coordinate. Retain native longitude and
    // latitude spacing across ±22.5 degrees. Construct each mip in linear RGB.
    static void band(float[][] rgb) throws IOException {
        int w = W, h = ROWS;
        for (float[] data : rgb) System.arraycopy(data, (H-h)/2*w, data, 0, w*h);
        try (var out = new BufferedOutputStream(Files.newOutputStream(OUT.resolve("galaxy.rg8")))) {
            for (int level = 0; level < 6; level++) {
                for (int i = 0; i < w*h; i++) {
                    double r = rgb[0][i], g = rgb[1][i], b = rgb[2][i];
                    double l = .2126*r + .7152*g + .0722*b;
                    out.write(unorm(sqrt(l*2.)));
                    out.write(unorm(.28 + .45*(r-b)/max(.0001,l)));
                }
                for (float[] data : rgb) for (int y = 0; y < h; y+=2) for (int x = 0; x < w; x+=2) {
                    int i = y*w+x;
                    data[(y/2)*(w/2)+x/2] = .25f*(data[i]+data[i+1]+data[i+w]+data[i+w+1]);
                }
                w /= 2;
                h /= 2;
            }
        }
    }

    // Fit local maxima in the foreground layer to subtexel points. The
    // centres of very bright stars saturate, so include the wings for flux.
    static void stars(float[][] rgb) throws IOException {
        int side = FACE + 2;
        var cells = new byte[6*side*side*4];
        float[] light = rgb[1];
        int points = 0;
        for (int y = 1; y < H-1; y++) {
            double lat = PI*(.5-(y+.5)/H);
            candidate: for (int x = 0; x < W; x++) {
                int p = y*W+x;
                double peak = light[p];
                if (peak < .063) continue;
                double flux = 0, dx = 0, dy = 0, tint = 0;
                for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                    int q = (y+j)*W + ((x+i)&(W-1));
                    double v = light[q];
                    if (v > peak || (v == peak && q < p)) continue candidate;
                    flux += v;
                    dx += i*v;
                    dy += j*v;
                    tint += rgb[0][q] - rgb[2][q];
                }
                double phi = 2*PI*((x+.5+dx/flux)/W-.5);
                double theta = lat - (dy/flux)*(PI/H);
                double[] d = {cos(phi)*cos(theta), sin(theta), sin(phi)*cos(theta)};
                int brightness = unorm(sqrt((peak + .5*(flux-peak))/5.));
                int colour = unorm(.5 + .33*tint/flux);
                // Dominant-axis projections with a one-cell guard across each
                // cube edge. Each cell keeps only its brightest source.
                for (int axis = 0; axis < 3; axis++) {
                    double scale = abs(d[axis]);
                    if (scale < .55) continue;
                    double u = (1+d[(axis+1)%3]/scale)*FACE/2+1;
                    double v = (1+d[(axis+2)%3]/scale)*FACE/2+1;
                    if (u < 0 || u >= side || v < 0 || v >= side) continue;
                    int face = 2*axis+(d[axis] < 0 ? 1 : 0);
                    int i = 4*((face*side+(int)v)*side+(int)u);
                    if (brightness <= Byte.toUnsignedInt(cells[i+2])) continue;
                    cells[i] = (byte)unorm(u-(int)u);
                    cells[i+1] = (byte)unorm(v-(int)v);
                    cells[i+2] = (byte)brightness;
                    cells[i+3] = (byte)colour;
                }
                points++;
            }
        }
        Files.write(OUT.resolve("stars.rgba8"), cells);
        System.out.println("Foreground candidates: " + points);
    }
}
