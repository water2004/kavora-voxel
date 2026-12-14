import java.nio.file.*;
import java.awt.image.BufferedImage;
import static java.lang.Math.*;
import javax.imageio.ImageIO;

/** Optional diagnostic resource pack for the capture client. G covers
 *  10, 229, all eight assigned metals and custom F0. A exercises the
 *  discontinuity between full emission and the ignored RGB sentinel.
 *  No game pixels are included. Run with Java 25 from the repository root. */
public final class LabProbe {
    public static void main(String[] args) throws Exception {
        Path out=Path.of("run/resourcepacks/voxel-lab-check");
        if (Files.exists(out)) throw new FileAlreadyExistsException(out.toString());
        var path=Files.createDirectories(out.resolve("assets/minecraft/textures/block"));
        Files.writeString(out.resolve("pack.mcmeta"),"{\"pack\":{\"description\":\"Voxel LabPBR numeric probe\",\"min_format\":97,\"max_format\":[97,1]}}");
        String blocks="spruce_planks deepslate_tiles spruce_log glass light_blue_stained_glass orange_stained_glass "
                +"dark_oak_planks lantern oak_leaves stone sand stripped_dark_oak_log birch_planks";
        for (String name : blocks.split(" ")) {
            for(boolean spec : new boolean[]{true,false}) {
                if (name.equals("spruce_log")&&spec || name.equals("dark_oak_planks")&&!spec) continue;
                boolean anim=name.equals("lantern");
                int w=spec ? 256 : name.equals("spruce_planks")?1024:512;
                if(anim) w=64;
                var img=new BufferedImage(w,w*(anim?2:1),BufferedImage.TYPE_INT_ARGB);
                for(int y=0;y<img.getHeight();++y) for(int x=0;x<w;++x) {
                    double u=(x+.5)/w,v=(y+.5)/w;
                    double du=sin(2*PI*4*u),dv=sin(2*PI*4*v);
                    int nx=(int)round(127.5+du*51.),ny=(int)round(127.5+dv*51.);
                    int ao=(int)round(255.-120.*du*du*dv*dv),height=(int)round(230.+12.5*(cos(8*PI*u)+cos(8*PI*v)));
                    if (name.contains("leaves")) {height=255;nx=128;ny=128;}
                    int r=(int)(u*256),g= v<.5 ? (u<.5?10:229) : v<.75 ? 230+(int)(u*8):255;
                    int b=v<.25 ? (int)(u*65):v<.5?65+(int)(190*u):0;
                    int a=v>=.875?(u<.25?0:u<.5?127:u<.75?254:255):0;
                    if(name.contains("leaves")) {g=10;b=255;a=255;r=54;}
                    if(name.contains("glass")) {g=24;a=255;r=215;}
                    if(anim) {a=y>=w?254:0;g=231;r=240;}
                    img.setRGB(x,y,spec?a<<24|r<<16|g<<8|b:height<<24|nx<<16|ny<<8|ao);
                }
                String file=name+(spec?"_s":"_n")+".png";
                ImageIO.write(img,"PNG",path.resolve(file).toFile());
                if(anim) Files.writeString(path.resolve(file+".mcmeta"),"{\"animation\":{\"frametime\":20}}");
            }
        }
        // DARK / TORCH / REMOVED. A small flame on a transparent sprite
        // must still illuminate the room. Test both flame tints with a
        // half-strength mask at a different resolution from the base.
        var flame = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        for (int y=0; y<64; y++) for (int x=0; x<64; x++) {
            int alpha = x/4>=7 && x/4<9 && y/4>=6 && y/4<8 ? 127 : 255;
            flame.setRGB(x,y,alpha<<24 | 10<<8);
        }
        for (String name : new String[]{"torch","soul_torch"})
            ImageIO.write(flame, "PNG", path.resolve(name+"_s.png").toFile());
        for (String suffix : new String[]{"_n.png","_s.png"}) {
            for (String name : new String[]{"cow/cow_cold","cow/cow_temperate","cow/cow_warm","chest/normal","chest/christmas"}) {
                Path dest=path.resolveSibling("entity").resolve(name+suffix);
                Files.createDirectories(dest.getParent());
                Files.copy(path.resolve("deepslate_tiles"+suffix),dest);
            }
            for (String name : new String[]{"water_still","water_flow"})
                Files.copy(path.resolve("glass"+suffix),path.resolve(name+suffix));
        }
    }
}
