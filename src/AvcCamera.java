package local.pocketcam;

import android.content.Context;
import android.graphics.*;
import android.hardware.camera2.*;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.*;
import android.os.*;
import android.util.Range;
import android.util.Size;
import android.view.Surface;
import java.io.*;

import java.nio.ByteBuffer;
import java.util.*;

final class AvcCamera {
    interface Events {
        void ready(String resolution);
        void frame(Bitmap image,int rotation);
        boolean visible();
        void failed();
    }

    private final Handler worker;
    private final Events events;
    private final HandlerThread previewThread=new HandlerThread("Viewfinder");
    private CameraDevice camera;
    private CameraCaptureSession session;
    private MediaCodec encoder;
    private Surface input;
    private ImageReader reader;
    private final Stream stream;
    private CaptureRequest.Builder request;
    private Range<Integer>[] ranges;
    private int width,height;
    private VideoSettings settings;
    private volatile boolean closed;
    private byte[] config=new byte[0];
    private int angle;
    private long lastFrame;
    private boolean ready;
    private int bitrate, activeRate;
    private long lastPressure;
    private final ByteArrayOutputStream jpeg=new ByteArrayOutputStream(65536);
    private byte[] nv21,row;
    private ViewfinderFrames viewfinder;

    AvcCamera(Handler handler,Stream server,Events events){
        stream=server;
        worker=handler;
        this.events=events;
    }

    void open(Context context, VideoSettings choice,int rotation) throws Exception {
        settings=choice;
        boolean front=choice.front;
        CameraManager manager=context.getSystemService(CameraManager.class);
        String id=null;
        int facing=front?CameraCharacteristics.LENS_FACING_FRONT:CameraCharacteristics.LENS_FACING_BACK;
        for(String candidate:manager.getCameraIdList()){
            Integer lens=manager.getCameraCharacteristics(candidate).get(CameraCharacteristics.LENS_FACING);
            if(lens!=null && lens==facing){id=candidate; break;}
        }
        if(id==null)throw new IOException();
        CameraCharacteristics caps=manager.getCameraCharacteristics(id);
        angle=(caps.get(CameraCharacteristics.SENSOR_ORIENTATION)+(front?rotation:-rotation)+360)%360;
        StreamConfigurationMap map=caps.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size[] sizes=map.getOutputSizes(MediaCodec.class);
        int target=choice.width();
        Size video=choose(sizes,target);
        Size preview=choose(map.getOutputSizes(ImageFormat.YUV_420_888),640);
        int w=video.getWidth(),h=video.getHeight();
        width=w;height=h;
        bitrate=activeRate=choice.bitrate(w);
        MediaFormat fmt=MediaFormat.createVideoFormat("video/avc",w,h);
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        fmt.setInteger(MediaFormat.KEY_BIT_RATE,bitrate);
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE,choice.fps);
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1);
        fmt.setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
        fmt.setInteger(MediaFormat.KEY_PRIORITY,0);
        if(Build.VERSION.SDK_INT>=24){
            fmt.setInteger(MediaFormat.KEY_COLOR_STANDARD,MediaFormat.COLOR_STANDARD_BT709);
            fmt.setInteger(MediaFormat.KEY_COLOR_RANGE,MediaFormat.COLOR_RANGE_LIMITED);
            fmt.setInteger(MediaFormat.KEY_COLOR_TRANSFER,MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
        }
        if(Build.VERSION.SDK_INT>=29)fmt.setInteger(MediaFormat.KEY_MAX_B_FRAMES,0);
        encoder=MediaCodec.createEncoderByType("video/avc");
        encoder.setCallback(callback,worker);
        encoder.configure(fmt,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
        input=encoder.createInputSurface();
        encoder.start();
        viewfinder=new ViewfinderFrames(context);
        previewThread.start();
        reader=ImageReader.newInstance(preview.getWidth(),preview.getHeight(),ImageFormat.YUV_420_888,3);
        reader.setOnImageAvailableListener(this::preview,new Handler(previewThread.getLooper()));
        manager.openCamera(id,new CameraDevice.StateCallback(){
            public void onOpened(CameraDevice device){
                if(closed){device.close();return;}
                camera=device;
                try{
                    List<Surface> surfaces=Arrays.asList(input,reader.getSurface());
                    request=device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
                    request.addTarget(reader.getSurface());
                    ranges=caps.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
                    int[] focus=caps.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
                    if(focus!=null)for(int mode:focus)if(mode==CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                        request.set(CaptureRequest.CONTROL_AF_MODE,mode);
                    device.createCaptureSession(surfaces,new CameraCaptureSession.StateCallback(){
                        public void onConfigured(CameraCaptureSession s){
                            if(closed){s.close();return;}
                            session=s;
                            try{
                                configureRate(choice);
                                stream.resumeSource(angle,choice.fps,()->worker.post(AvcCamera.this::syncFrame));
                                events.ready(dimensions());
                                watch();
                            }catch(Exception e){fail();}
                        }
                        public void onConfigureFailed(CameraCaptureSession s){fail();}
                    },worker);
                }catch(Exception e){fail();}
            }
            public void onError(CameraDevice device,int error){device.close();fail();}
            public void onDisconnected(CameraDevice device){device.close();fail();}
        },worker);
        worker.postDelayed(()->{if(!closed && session==null)fail();},6000);
    }

    private String dimensions(){return width+" × "+height+"  ·  H.264";}

    private void configureRate(VideoSettings choice)throws CameraAccessException{
        int sensor=30;
        if(ranges!=null && ranges.length>0){
            Range<Integer> best=Collections.min(Arrays.asList(ranges),(a,b)->Integer.compare(
                choice.rank(a.getLower(),a.getUpper()),choice.rank(b.getLower(),b.getUpper())));
            request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,best);
            sensor=best.getUpper();
        }
        // Keep the viewfinder supplied on every frame, even when encoding at 15 or 24.
        CaptureRequest previewOnly=request.build();
        request.addTarget(input);
        CaptureRequest both=request.build();
        request.removeTarget(input);
        boolean[] cadence=choice.cadence(sensor);
        if(cadence.length==1)session.setRepeatingRequest(both,null,worker);
        else{
            List<CaptureRequest> burst=new ArrayList<>(cadence.length);
            for(boolean send:cadence)burst.add(send?both:previewOnly);
            session.setRepeatingBurst(burst,null,worker);
        }
        settings=choice;
    }

    boolean changeRate(VideoSettings choice){
        if(closed || session==null || !ready || choice.mode!=settings.mode || choice.front!=settings.front)return false;
        try{
            configureRate(choice);
            bitrate=choice.bitrate(width);
            rate(bitrate);
            stream.setFrameRate(choice.fps);
            events.ready(dimensions());
            return true;
        }catch(CameraAccessException|RuntimeException e){return false;}
    }

    private void watch(){
        if(closed)return;
        long now=SystemClock.elapsedRealtime();
        if(ready && now-lastFrame>4000){fail();return;}
        if(!ready){lastFrame=now;ready=true;}
        if(activeRate<bitrate && now-lastPressure>6000)rate(Math.min(bitrate,activeRate+500000));
        worker.postDelayed(this::watch,2000);
    }
    private void rate(int bps){
        Bundle b=new Bundle();
        b.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE,bps);
        try{encoder.setParameters(b);activeRate=bps;}catch(RuntimeException ignored){}
    }
    private void syncFrame(){
        if(closed)return;
        long now=SystemClock.elapsedRealtime();
        if(lastPressure!=0 && now-lastPressure<4000)rate(Math.max(bitrate/3,activeRate*3/4));
        lastPressure=now;
        Bundle b=new Bundle();
        b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0);
        try{encoder.setParameters(b);}catch(RuntimeException ignored){}
    }

    private static Size choose(Size[] choices,int target){
        Size best=null;
        int score=Integer.MAX_VALUE;
        for(Size s:choices){
            int w=s.getWidth(),h=s.getHeight();
            if(w>target || h>Math.min(1080,target*3/4) || w%2!=0 || h%2!=0)continue;
            int value=Math.abs(w-target)+4*Math.abs(h-w*9/16);
            if(value<score){score=value;best=s;}
        }
        if(best==null)throw new IllegalArgumentException();
        return best;
    }
    private final MediaCodec.Callback callback=new MediaCodec.Callback(){
        public void onInputBufferAvailable(MediaCodec c,int i){}
        public void onError(MediaCodec c,MediaCodec.CodecException e){fail();}
        public void onOutputFormatChanged(MediaCodec c,MediaFormat fmt){
            ByteArrayOutputStream headers=new ByteArrayOutputStream();
            for(String key:new String[]{"csd-0","csd-1"}){
                ByteBuffer buf=fmt.getByteBuffer(key);
                if(buf!=null)while(buf.hasRemaining())headers.write(buf.get());
            }
            if(headers.size()>0)config=headers.toByteArray();
        }
        public void onOutputBufferAvailable(MediaCodec c,int i,MediaCodec.BufferInfo info){
            if(closed)return;
            try{
                lastFrame=SystemClock.elapsedRealtime();
                boolean header=(info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)!=0;
                boolean key=(info.flags&MediaCodec.BUFFER_FLAG_KEY_FRAME)!=0;
                if(info.size==0 || (!header && (stream==null || !stream.wantsAvc())))return;
                ByteBuffer b=c.getOutputBuffer(i);
                b.position(info.offset);
                int extra=key&&!header?config.length:0;
                byte[] packet=new byte[extra+info.size];
                if(extra>0)System.arraycopy(config,0,packet,0,extra);
                b.get(packet,extra,info.size);
                if(header)config=packet;
                else stream.publishAvc(packet,key);
            }catch(RuntimeException ex){worker.post(AvcCamera.this::fail);}
            finally{try{c.releaseOutputBuffer(i,false);}catch(RuntimeException ignored){}}
        }
    };

    // This small independent stream supplies the viewfinder and older MJPEG clients.
    // Always drain it, even when locked, so the camera never waits on the UI.
    private void preview(ImageReader source){
        try(Image frame=source.acquireLatestImage()){
            Stream server=stream;
            if(closed || frame==null || server==null)return;
            boolean display=events.visible(), send=server.wantsFrame() && !closed;
            if(!display && !send)return;
            int w=frame.getWidth(),h=frame.getHeight();
            if(nv21==null)nv21=new byte[w*h*3/2];
            Image.Plane[] planes=frame.getPlanes();
            for(int p=0;p<3;p++){
                Image.Plane plane=planes[p];
                ByteBuffer buf=plane.getBuffer();
                int base=buf.position(),stride=plane.getRowStride(),step=plane.getPixelStride();
                int cols=p==0?w:w/2, rows=p==0?h:h/2;
                if(row==null || row.length<stride)row=new byte[stride];
                for(int y=0;y<rows;y++){
                    buf.position(base+y*stride);
                    if(p==0)buf.get(nv21,y*w,w);
                    else{
                        buf.get(row,0,(cols-1)*step+1);
                        int pos=w*h+y*w+(p==1?1:0);
                        for(int x=0;x<cols;x++)nv21[pos+2*x]=row[x*step];
                    }
                }
            }
            Bitmap local=display?viewfinder.convert(nv21,w,h):null;
            if(!closed && local!=null)events.frame(local,angle);
            if(!send && local!=null)return;
            jpeg.reset();
            if(new YuvImage(nv21,ImageFormat.NV21,w,h,null).compressToJpeg(new Rect(0,0,w,h),88,jpeg)){
                if(send){
                    ByteArrayOutputStream copy=new ByteArrayOutputStream(jpeg.size());
                    jpeg.writeTo(copy);
                    if(!closed)server.publish(copy);
                }
                if(display && local==null){
                    byte[] bytes=jpeg.toByteArray();
                    events.frame(BitmapFactory.decodeByteArray(bytes,0,bytes.length),angle);
                }
            }
        }catch(IOException|RuntimeException ignored){}
    }
    private void fail(){if(!closed)events.failed();}
    void close(){
        closed=true;

        if(session!=null)session.close();
        if(camera!=null)camera.close();
        if(reader!=null)reader.close();
        if(viewfinder!=null)viewfinder.close();
        if(previewThread.isAlive())previewThread.quitSafely();
        if(encoder!=null){try{encoder.release();}catch(RuntimeException ignored){}}
        if(input!=null)input.release();
    }
}
