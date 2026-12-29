package local.pocketcam;

import android.app.*;
import android.content.Intent;
import android.graphics.*;
import android.hardware.Camera;
import android.net.*;
import android.net.wifi.WifiManager;
import android.os.*;
import java.io.*;
import java.net.*;
import java.util.*;

@SuppressWarnings("deprecation")
public final class Capture extends Service {
    // All UI state is confined to the main looper.
    static Main screen;
    static boolean active, selfie;
    static int mode,fps=30;
    static boolean changing;
    static Network wifiNetwork;
    private WifiRoute route;
    private VideoSettings current,previous;
    private int rotation;
    private volatile int generation;
    private volatile boolean ended;
    private boolean started;
    static volatile InetAddress wifiAddress;
    static volatile int prefix;
    private AvcCamera avc;
    private volatile boolean previewPending;
    static String label = "Ready", url = "", resolution = "";
    private static volatile boolean visible;
    static void attach(Main activity) {
        screen = activity;
        visible = screen != null;
        refresh();
    }
    static void refresh() { if (screen != null) screen.render(); }

    private final HandlerThread thread = new HandlerThread("Camera");
    private final Handler main = new Handler(Looper.getMainLooper());
    private Handler worker;
    private Camera camera;
    private Stream stream;
    private SurfaceTexture sink;
    private PowerManager.WakeLock cpu;
    private WifiManager.WifiLock radio;

    private String reason = "Stopped";

    public IBinder onBind(Intent i) { return null; }

    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || "stop".equals(intent.getAction())) {
            finish("Stopped");
            return START_NOT_STICKY;
        }
        if(ended)return START_NOT_STICKY;
        boolean change="change".equals(intent.getAction());
        if(change && !started){stopSelf();return START_NOT_STICKY;}
        if(started && (!change || changing))return START_NOT_STICKY;
        VideoSettings choice=new VideoSettings(intent.getBooleanExtra("front",false),
                intent.getIntExtra("mode",0),intent.getIntExtra("fps",30));
        changing=true;
        selfie=choice.front;
        mode=choice.mode;
        fps=choice.fps;
        if(started){
            label="Switching…";
            refresh();
            worker.post(()->switchSource(choice));
            return START_NOT_STICKY;
        }
        started=true;
        active=true;
        rotation=intent.getIntExtra("rotation",0);
        label = "Starting…";
        refresh();
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (Build.VERSION.SDK_INT >= 26)
                nm.createNotificationChannel(new NotificationChannel("camera","Camera sharing",NotificationManager.IMPORTANCE_LOW));
            Notification.Builder note = Build.VERSION.SDK_INT >= 26 ?
                    new Notification.Builder(this,"camera") : new Notification.Builder(this);
            PendingIntent stop = PendingIntent.getService(this,1,new Intent(this,Capture.class)
                    .setAction("stop"),PendingIntent.FLAG_IMMUTABLE);
            startForeground(1,note.setSmallIcon(android.R.drawable.ic_menu_camera)
                    .setContentTitle("PocketCam is sharing your camera")
                    .setContentText("Sharing continues when locked")
                    .setContentIntent(PendingIntent.getActivity(this,0,new Intent(this,Main.class)
                            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE))
                    .setOngoing(true).setCategory(Notification.CATEGORY_SERVICE)
                    .addAction(android.R.drawable.ic_delete,"Stop sharing",stop).build());
            thread.start();
            worker = new Handler(thread.getLooper());
            worker.post(()->startCamera(choice));
        } catch (RuntimeException e) { finish("Unlock and try again"); }
        return START_NOT_STICKY;
    }

    private void update(Runnable change) {
        main.post(() -> { if (!ended) { change.run(); refresh(); } });
    }

    private void finish(String message) {
        ended = true;
        reason = message;
        stopSelf();
    }

    public void onDestroy() {
        ended = true;
        if (worker != null) {
            worker.post(this::release);
            thread.quitSafely();
        }
        active = changing = false;
        wifiNetwork=null;
        label = reason;
        url = resolution = "";
        refresh();
        super.onDestroy();
    }
    private void startCamera(VideoSettings settings){
        try{
            route=WifiRoute.open(this,()->update(()->finish("Wi-Fi changed. Start again.")));
            final WifiRoute selected=route;
            update(()->{
                wifiNetwork=selected.network;
                wifiAddress=selected.lan.address;
                prefix=selected.prefix;
            });
            stream=new Stream(route.lan,8080,live->update(()->{
                if(!changing)label=live?"Live":"Waiting for PC";
            }));
            cpu = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"PocketCam:video");
            cpu.acquire();
            radio = getApplicationContext().getSystemService(WifiManager.class)
                    .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF,"PocketCam:WiFi");
            radio.acquire();
            beginSource(settings);
        }catch(BindException e){update(()->finish("Port 8080 unavailable."));}
        catch(IOException e){update(()->finish(e.getMessage()));}
        catch(RuntimeException e){update(()->finish("Allow local Wi-Fi access in VPN settings"));}
    }

    private void switchSource(VideoSettings settings){
        if(ended || stream==null)return;
        previous=current;
        current=settings;
        if(avc!=null && avc.changeRate(settings)){
            return;
        }
        restart(settings);
    }

    private void restart(VideoSettings settings){
        stream.pauseSource();
        generation++;
        closeSource();
        worker.postDelayed(()->{if(!ended)beginSource(settings);},230);
    }

    private void beginSource(VideoSettings settings){
        current=settings;
        if(settings.mode==VideoSettings.JPEG){openJpeg(settings);return;}
        int id=generation;
        avc=new AvcCamera(worker,stream,new AvcCamera.Events(){
            public void ready(String dimensions){sourceReady(dimensions);}
            public boolean visible(){return id==generation && Capture.visible && !previewPending;}
            public void frame(Bitmap image,int angle){preview(image,angle,settings.front,id);}
            public void failed(){if(id==generation && !ended)fallback();}
        });
        try{avc.open(this,settings,rotation);}
        catch(Exception e){fallback();}
    }

    private void preview(Bitmap image,int angle,boolean front,int id){
        previewPending=true;
        main.post(()->{
            if(!ended && id==generation && screen!=null)screen.show(image,angle,front);
            previewPending=false;
        });
    }

    private void sourceReady(String dimensions){
        int id=generation;
        String link="http://"+route.lan.address.getHostAddress()+":8080"+stream.path;
        VideoSettings selected=current;
        previous=null;
        Stream server=stream;
        update(()->{
            if(id!=generation)return;
            selfie=selected.front;
            mode=selected.mode;
            fps=selected.fps;
            url=link;
            resolution=dimensions;
            changing=false;
            label=server.connected()?"Live":"Waiting for PC";
            getSharedPreferences("video",MODE_PRIVATE).edit().putBoolean("front",selfie)
                    .putInt("mode",mode).putInt("fps",fps).apply();
        });
    }

    private void fallback(){
        if(ended)return;
        if(previous!=null){
            VideoSettings restore=previous;
            previous=null;
            update(()->{changing=true;label="Unsupported. Restoring…";});
            restart(restore);
        }else if(current.mode!=VideoSettings.JPEG){
            update(()->{changing=true;label="Switching to JPEG…";});
            restart(new VideoSettings(current.front,VideoSettings.JPEG,current.fps));
        }else update(()->finish("Camera unavailable. Try another mode."));
    }

    private void openJpeg(VideoSettings settings) {
        final boolean selfie=settings.front;
        final int id=generation;
        try{
            Camera.CameraInfo info = new Camera.CameraInfo();
            int facing = selfie ? Camera.CameraInfo.CAMERA_FACING_FRONT : Camera.CameraInfo.CAMERA_FACING_BACK;
            for (int i=0; i<Camera.getNumberOfCameras(); i++) {
                Camera.getCameraInfo(i,info);
                if (info.facing==facing) { camera = Camera.open(i); break; }
            }
            if (camera==null) throw new IOException("Try the other camera.");
            camera.setErrorCallback((error,c) -> {if(id==generation && !ended)fallback();});
            int angle = (info.orientation + (selfie ? rotation : -rotation) + 360)%360;
            camera.setDisplayOrientation(selfie ? (360-angle)%360 : angle);
            Camera.Parameters p = camera.getParameters();
            int target = 1280;
            Camera.Size size = Collections.min(p.getSupportedPreviewSizes(), (a,b) ->
                    Integer.compare(score(a,target),score(b,target)));
            int w = size.width, h = size.height;
            p.setPreviewSize(w,h);
            p.setPreviewFormat(ImageFormat.NV21);
            List<String> modes = p.getSupportedFocusModes();
            if (modes!=null && modes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO))
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO);
            int fps=settings.fps;
            List<int[]> rates = p.getSupportedPreviewFpsRange();
            if (rates!=null && !rates.isEmpty()) {
                int[] range = Collections.min(rates,(a,b) ->
                        Integer.compare(settings.rank(a[0]/1000,a[1]/1000),settings.rank(b[0]/1000,b[1]/1000)));
                p.setPreviewFpsRange(range[0],range[1]);
            }
            camera.setParameters(p);
            sink = new SurfaceTexture(0);
            camera.setPreviewTexture(sink);
            ByteArrayOutputStream data = new ByteArrayOutputStream(128*1024);
            Rect bounds = new Rect(0,0,w,h);
            long[] next = {0,0};
            ByteArrayOutputStream local = new ByteArrayOutputStream();
            Camera.PreviewCallback encoder = (bytes,c) -> {
                if (c!=camera || bytes==null) return;
                long now = System.nanoTime();
                boolean preview = visible && !previewPending && now >= next[1];
                boolean send = stream!=null && stream.wantsFrame() && now+2000000L>=next[0];
                if (send) {
                    long period = 1000000000L/fps;
                    // Preserve the cadence through callback jitter without catching up on a stalled link.
                    next[0] = (next[0]==0 || now-next[0]>=period ? now : next[0])+period;
                }
                if (send || preview) {
                    // Never overwrite the socket writer's buffer for a preview-only frame.
                    ByteArrayOutputStream out = send ? data : local;
                    out.reset();
                    if (new YuvImage(bytes,ImageFormat.NV21,w,h,null).compressToJpeg(bounds,86,out)) {
                        if (send) stream.publish(out);
                        if (preview) {
                            next[1] = now + 66000000L;
                            byte[] copy = out.toByteArray();
                            BitmapFactory.Options opts = new BitmapFactory.Options();
                            opts.inSampleSize = w>=1000 ? 2 : 1;
                            Bitmap frame = BitmapFactory.decodeByteArray(copy,0,copy.length,opts);
                            preview(frame,angle,selfie,id);
                        }
                    }
                }
                c.addCallbackBuffer(bytes);
            };
            camera.setPreviewCallbackWithBuffer(encoder);
            for (int i=0;i<2;i++) camera.addCallbackBuffer(new byte[w*h*3/2]);
            camera.startPreview();
            stream.resumeSource(angle,fps,null);
            sourceReady(w+" × "+h+"  ·  JPEG");
        }catch(IOException|RuntimeException e){fallback();}
    }

    private static int score(Camera.Size s,int target) {
        return 10*Math.abs(s.width-target)+Math.abs(s.height-target*9/16);
    }

    private void closeSource(){
        if(avc!=null){avc.close();avc=null;}
        if(camera!=null){try{camera.release();}catch(RuntimeException ignored){} camera=null;}
        if(sink!=null){sink.release();sink=null;}
    }

    private void release(){
        generation++;
        try{
            if(stream!=null){stream.close();stream=null;}
            closeSource();
        }finally{
            if(cpu!=null && cpu.isHeld())cpu.release();
            if(radio!=null && radio.isHeld())radio.release();
            if(route!=null)route.close();
        }
    }
}
