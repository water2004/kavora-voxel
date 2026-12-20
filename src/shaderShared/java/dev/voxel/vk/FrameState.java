package dev.voxel.vk;

import java.nio.ByteBuffer;

import static java.lang.Math.*;

/** One world clock and one submitted view. Simulation state survives a camera
 * cut or resize. Only commit() advances the sky cache and reprojection anchors. */
public final class FrameState {
    private final RenderLayout.Option[] options;

    FrameState(RenderLayout.Controls controls) {
        options=controls.options;
    }

    public static int bytes(RenderLayout.Controls controls) {
        // Parameters: ten frame vectors, cloud clipmap, then the Quality
        // struct. Adjacent std140 floats share a lane group, tail padded to 16.
        return (10+CloudClipmap.VECTORS+ceilDiv(controls.options.length,4))*16;
    }

    private static final double SUN_RADIUS=.0265;
    public final float[] biomeTarget={1,0,0,0,0,0,0,0};
    private final float[] climate=new float[8];
    private boolean climateReady;
    private double simulationStep,cloudTime,lastCloudTime;
    private boolean cloudClockReady;
    private double sunRadius;
    private final CloudClipmap clouds = new CloudClipmap();
    private double skyWeather,wetness,storm;
    private boolean initialized;
    private double x,y,z,time,turn,travel,advance;
    private double sunX,sunY,lightX,lightY,fade;
    private boolean lunar,flash,wasFlashing,immersed,temporal,mediumChanged;
    private double lastSky,lastTime,lastStorm;
    private int steady,mapFrames,nextSteady,nextMapFrames;
    private int debug,medium,particles,columnRadius;
    private float vision,darkness,blindness;
    private boolean captured,mobile;

    void invalidateStorage() { clouds.invalidate(); }

    public void newWorld(long biomeSeed) {
        initialized=climateReady=cloudClockReady=false;
        clouds.reset(biomeSeed);
    }

    private static double follow(double value,double goal,double delta,double halfLife) {
        // Exact exponential step in game seconds. A paused world does not dry.
        return value+(goal-value)*-expm1(-log(2)*delta/halfLife);
    }

    public void weather(Expressions v,double rain,double thunder,boolean lightning,double delta) {
        if (!initialized) {
            skyWeather=wetness=rain;
            storm=thunder;
            initialized=true;
        } else {
            storm=follow(storm,thunder,delta,4.);
            skyWeather=follow(skyWeather,rain,delta,rain>skyWeather?3:6);
            wetness=follow(wetness,rain,delta,(rain>wetness?v.get("wetting_time"):v.get("drying_time"))*.1);
        }
        flash=lightning;
        simulationStep=delta;
    }

    /** Both the actor depth map and the terrain shadow pass use this exact
     * direction, including partial visibility of the sun at the horizon. */
    public float sun(Expressions vars,double angle) {
        double orbit=vars.get("end")!=0?-1.254:angle;
        sunX=-sin(orbit);
        sunY=cos(orbit);
        sunRadius=SUN_RADIUS*vars.get("sun_size")*.01;
        double gap=sunY+sunRadius;
        lunar=gap<0;
        lightY=lunar?-sunY:max(sunY,gap*.5);
        lightX=lunar?-sunX:sunY>=sunRadius?sunX:copySign(sqrt(1-lightY*lightY),sunX);
        double t=min(1,lunar?-gap/.022:gap/.010);
        fade=t*t*(3-2*t);
        double direction=atan2(lightX,lightY);
        vars.set("sunY",sunY);
        vars.set("lightAngle",direction);
        return (float)direction;
    }

    public void dimensions(Expressions vars,int w,int h,int outW,int outH,boolean horizon) {
        vars.set("w",w); vars.set("h",h); vars.set("outW",outW); vars.set("outH",outH);
        int scale=vars.get("full_clouds")!=0?1:2;
        vars.set("cw",ceilDiv(w,scale)); vars.set("ch",ceilDiv(h,scale));
        int quality=(int)vars.get("cloud_rendering");
        int divisor=scale==1?1:quality==0?4:quality==1?3:2;
        vars.set("cloudW",ceilDiv(w,divisor)); vars.set("cloudH",ceilDiv(h,divisor));
        int texels=(int)vars.get("shadow_texels");
        vars.set("sw",144*texels); vars.set("sh",128*texels);
        vars.set("horizon",horizon);
        vars.set("px",horizon?18*texels:1); vars.set("py",horizon?16*texels:1);
    }

    public void viewer(int medium,float vision,float darkness,float blindness,int particles,int columnRadius) {
        this.medium=medium;
        this.vision=vision;
        this.darkness=darkness;
        this.blindness=blindness;
        this.particles=particles;
        this.columnRadius=columnRadius;
    }

    public void view(double x,double y,double z,double time,double turn,double travel,
                     boolean mediumChanged,boolean immersed,boolean temporal,int debug) {
        this.x=x; this.y=y; this.z=z;
        this.time=time;
        this.turn=turn;
        this.travel=travel;
        this.advance=time-lastTime;
        this.mediumChanged=mediumChanged;
        this.immersed=immersed;
        this.temporal=temporal;
        this.debug=debug;
    }

    public void scene(boolean captured,boolean mobile) {
        this.captured=captured;
        this.mobile=mobile;
    }

    private int skyStride(Expressions v,boolean continuous,boolean matrix) {
        double change=max(abs(skyWeather-lastSky),abs(storm-lastStorm));
        boolean flashEdge=flash!=wasFlashing;
        boolean still=continuous && travel==0 && advance==0 && turn==0 && change==0 && !flashEdge;
        // Finish the staggered updates after pausing. The last liquid
        // ring is current on frame 3, its last lighting slice on frame
        // 10, then the four environment stripes complete on frame 13.
        int settle=v.get("clouds")!=0 ? 14 : 4;
        nextSteady=still?min(steady+1,settle):0;
        boolean fast=advance<0 || advance>.05 || abs(turn)>.0003 || change>.002 ||
                travel+9*(cloudTime-lastCloudTime)>max(0,960-y)*.001;
        int stride;
        if (v.get("daylight")!=0)
            stride=v.get("full_sky")!=0 || !continuous || flashEdge ? 1 : nextSteady>=settle ? 0 : fast ? 1 : 4;
        else stride=v.get("end")!=0 && (!continuous || floor(time*16)!=floor(lastTime*16))?1:0;
        boolean update=matrix && stride!=0 && (stride==1 || mapFrames==0);
        nextMapFrames=!matrix?0:stride==0?mapFrames:update?stride-1:mapFrames-1;
        v.set("updateMap",update);
        v.set("stride",stride);
        return stride;
    }

    // std140 Parameters in programs/parameters.glsl, one line group per vec4.
    void write(Expressions v,ByteBuffer dst,boolean fresh,boolean matrix,boolean rayHistory) {
        boolean continuous=!fresh && travel<4 && abs(turn)<.04;
        boolean reuse=continuous && !mediumChanged && flash==wasFlashing;
        // Integrate speed changes: changing the wind must not move the
        // weather front by the age of the entire world times the new speed.
        cloudTime=cloudClockReady ? lastCloudTime+advance*v.get("cloud_speed")*.01 : time;
        int stride=skyStride(v,continuous,matrix);
        boolean effects=v.get("particles")!=0;
        int radius=effects && captured && v.get("weatherColumns")>0?columnRadius:0;
        int splashes=effects?particles:0;
        v.set("radius",radius);
        v.set("weatherWidth",2*radius+1);
        v.set("particleRadius",immersed && splashes!=0?max(8,radius):radius);
        int flags=(captured?1:0) | (stride<<1) | (splashes<<8) | (immersed?1024:0)
                | (v.get("nether")!=0?2048:0) | (v.get("end")!=0?4096:0)
                | (v.get("surfaceInstances")>0?8192:0) | (v.get("lab")!=0?16384:0) | (mobile?32768:0);
        double a=.8*x+.6*z, b=-.6*x+.8*z;
        dst.clear();
        vec(dst,IEEEremainder(x-9.39692620786*cloudTime,1000),IEEEremainder(5*cloudTime,2000),
                IEEEremainder(z-3.42020143326*cloudTime,1000),radius);
        vec(dst,IEEEremainder((a-31*cloudTime)/16384.,1),IEEEremainder((b+2*cloudTime)/16384.,1),
                IEEEremainder((a-18*cloudTime)/98304.,1),IEEEremainder((b-3*cloudTime)/98304.,1));
        vec(dst,flags,debug,floor(time/256)%1024,time%256);
        vec(dst,medium,vision,darkness,blindness);
        vec(dst,sunX,sunY,sunRadius,skyWeather);
        vec(dst,lightX,lightY,lunar?1:0,fade);
        vec(dst,wetness,continuous?1:0,reuse?1:0,reuse && advance>0 && advance<.125?advance:0);
        vec(dst,reuse && rayHistory?1:0,continuous && v.get("daylight")!=0?turn:0,flash?1:0,temporal?1:0);
        // World changes and teleports reset adaptation. Resize and TAA
        // resets do not change the atmosphere.
        double alpha=!climateReady || travel>=12 ? 1 : -expm1(-simulationStep/.36);
        for (int i=0;i<climate.length;i++) {
            climate[i]+=(biomeTarget[i]-climate[i])*alpha;
            dst.putFloat(climate[i]);
        }
        climateReady=true;
        clouds.write(v,dst,fresh,x-9.39692620786*cloudTime,z-3.42020143326*cloudTime,
                cloudTime,cloudClockReady?cloudTime-lastCloudTime:0,storm,max(abs(skyWeather-lastSky),abs(storm-lastStorm)));
        for (var option:options)
            dst.putFloat((float)option.unit().value(v.get(option.key())));
        while ((dst.position()&15)!=0) dst.putFloat(0);
        dst.flip();
    }

    private static void vec(ByteBuffer dst,double a,double b,double c,double d) {
        dst.putFloat((float)a).putFloat((float)b).putFloat((float)c).putFloat((float)d);
    }

    void commit() {
        clouds.commit();
        lastTime=time;
        lastCloudTime=cloudTime;
        cloudClockReady=true;
        lastSky=skyWeather;
        lastStorm=storm;
        wasFlashing=flash;
        steady=nextSteady;
        mapFrames=nextMapFrames;
    }
}
