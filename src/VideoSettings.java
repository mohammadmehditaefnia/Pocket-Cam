package local.pocketcam;

final class VideoSettings {
    static final int HD=0,FULL=1,JPEG=2,SD=3;
    static final int[] RATES={15,24,30};
    final int mode,fps;
    final boolean front;
    VideoSettings(boolean front,int preset,int rate){
        this.front=front;
        mode=preset>=HD && preset<=SD?preset:HD;
        fps=(rate==15||rate==24)?rate:30;
    }

    int width(){return mode==FULL?1920:mode==SD?864:1280;}
    int bitrate(int width){
        int base=width>=1900?10000000:width>=1200?5000000:2200000;
        return base/100*(40+2*fps);
    }

    // Prefer a stable sensor clock at or above the requested capture rate.
    int rank(int lower,int upper){
        return (upper<fps?100000:0)+Math.abs(upper-fps)*100+Math.abs(upper-lower);
    }
    // Distribute encoder requests over a repeating sensor cycle. Never discard
    // already encoded interframes, which would corrupt subsequent frames.
    boolean[] cadence(int sensor){
        if(sensor<=fps || sensor>120)return new boolean[]{true};
        int cycle=1;
        while((cycle*fps)%sensor!=0)cycle++;
        boolean[] send=new boolean[cycle];
        for(int i=0;i<cycle;i++)send[i]=i==0 || i*fps/sensor!=(i-1)*fps/sensor;
        return send;
    }
}
