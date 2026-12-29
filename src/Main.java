package local.pocketcam;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.net.wifi.WifiManager;
import android.view.*;
import android.widget.*;

@SuppressWarnings("deprecation")
public final class Main extends Activity {
    private static final int MINT=0xff87f5dd, WHITE=Color.WHITE, MUTED=0xffc2d1e4;
    private TextView status, address, details, start, lens, quality, rate;
    private ImageView preview;
    private LinearLayout pairPanel;
    private TextView pairText,hint;
    private Nearby nearby;
    private Nearby.Request pendingRequest;
    private WifiManager.MulticastLock multicast;
    private String listeningFor="";
    private boolean front, pending, resumed;
    private int mode, fps;
    private static final String[] presets={"720p","1080p","JPEG","480p"};
    private static final String[] descriptions={"720p · Smooth","1080p · Detail","720p · JPEG compatibility","480p · Low bandwidth"};

    private int dp(int value) { return Math.round(value*getResources().getDisplayMetrics().density); }

    private GradientDrawable glass(int radius,int a,int b) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{a,b});
        g.setCornerRadius(dp(radius));
        g.setStroke(dp(1),0x44ffffff);
        return g;
    }

    private TextView text(LinearLayout panel,String value,int size,int color) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setPadding(0,dp(3),0,dp(3));
        panel.addView(t);
        return t;
    }

    private TextView button(LinearLayout parent) {
        TextView t = text(parent,"",14,WHITE);
        t.setTypeface(Typeface.create("sans-serif-medium",0));
        t.setGravity(Gravity.CENTER);
        t.setFocusable(true);
        t.setBackground(glass(16,0x33ffffff,0x10ffffff));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1,dp(48));
        if (parent.getOrientation()==LinearLayout.HORIZONTAL) {
            p.width=0;
            p.weight=1;
        }
        p.topMargin=dp(10);
        t.setLayoutParams(p);
        return t;
    }

    private final class Aurora extends View {
        Aurora() { super(Main.this); }
        protected void onDraw(Canvas canvas) {
            float w=getWidth(), h=getHeight();
            canvas.drawColor(0xff070e23);
            Paint p=new Paint(1);
            glow(canvas,p,w*.12f,h*.16f,w*.48f,0xbb106579);
            glow(canvas,p,w*.59f,h*1.04f,w*.48f,0xaa6245bb);
            glow(canvas,p,w*.99f,h*.02f,w*.31f,0x99504baf);
        }
        void glow(Canvas c,Paint p,float x,float y,float r,int color) {
            p.setShader(new RadialGradient(x,y,r,color,color&0xffffff,Shader.TileMode.CLAMP));
            c.drawCircle(x,y,r,p);
        }
    }

    private final class Viewfinder extends View {
        Viewfinder() { super(Main.this); }
        protected void onDraw(Canvas c) {
            float x=getWidth()/2f, y=getHeight()/2f;
            float r=Math.min(dp(54),Math.min(x,y)*.43f);
            Paint p=new Paint(1);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1));
            p.setColor(0x55ffffff);
            for (float i : new float[]{1f,1.35f,1.7f}) c.drawCircle(x,y,r*i,p);
            p.setColor(MINT);
            p.setStrokeWidth(dp(3));
            c.drawCircle(x,y,r*.54f,p);
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(x-r*.16f,y-r*.16f,r*.11f,p);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(dp(11));
            p.setLetterSpacing(.15f);
            c.drawText("CAMERA OFF",x,y+2*r+dp(8),p);
        }
    }

    public void onCreate(Bundle state) {
        super.onCreate(state);
        android.content.SharedPreferences prefs=getSharedPreferences("video",MODE_PRIVATE);
        VideoSettings saved=new VideoSettings(prefs.getBoolean("front",false),prefs.getInt("mode",0),prefs.getInt("fps",30));
        front=saved.front;
        mode=saved.mode;
        fps=saved.fps;
        FrameLayout root=new FrameLayout(this);
        root.addView(new Aurora());
        LinearLayout row=new LinearLayout(this);
        root.addView(row);
        row.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(i.getSystemWindowInsetLeft()+dp(12),i.getSystemWindowInsetTop()+dp(12),
                    i.getSystemWindowInsetRight()+dp(12),i.getSystemWindowInsetBottom()+dp(12));
            return i;
        });
        row.setPadding(dp(12),dp(12),dp(12),dp(12));
        FrameLayout stage=new FrameLayout(this);
        stage.setBackground(glass(24,0x24ffffff,0x15000000));
        stage.setClipToOutline(true);
        stage.addView(new Viewfinder());
        preview=new ImageView(this);
        preview.setBackgroundColor(0xff060b15);
        preview.setScaleType(ImageView.ScaleType.MATRIX);
        stage.addView(preview);
        row.addView(stage,new LinearLayout.LayoutParams(0,-1,1));
        status=new TextView(this);
        status.setTextColor(MINT);
        status.setTextSize(13);
        status.setPadding(dp(13),dp(7),dp(13),dp(7));
        status.setBackground(glass(18,0xcc12243b,0xaa091325));
        FrameLayout.LayoutParams badge=new FrameLayout.LayoutParams(-2,-2);
        badge.setMargins(dp(14),dp(14),dp(14),0);
        stage.addView(status,badge);
        pairPanel=new LinearLayout(this);
        pairPanel.setOrientation(LinearLayout.VERTICAL);
        pairPanel.setPadding(dp(16),dp(12),dp(16),dp(16));
        pairPanel.setBackground(glass(22,0xfa182e46,0xfa141d37));
        text(pairPanel,"Connect this PC?",18,WHITE).setTypeface(Typeface.DEFAULT_BOLD);
        pairText=text(pairPanel,"",15,MINT);
        LinearLayout decisions=new LinearLayout(this);
        pairPanel.addView(decisions);
        TextView deny=button(decisions);
        deny.setText("Decline");
        deny.setOnClickListener(v->decide(false));
        decisions.addView(new Space(this),dp(8),1);
        TextView allow=button(decisions);
        allow.setText("Allow");
        allow.setTextColor(0xff0a1930);
        allow.setBackground(glass(16,MINT,0xff85c9ff));
        allow.setFilterTouchesWhenObscured(true);
        allow.setOnClickListener(v->decide(true));
        pairPanel.setVisibility(View.GONE);
        FrameLayout.LayoutParams overlay=new FrameLayout.LayoutParams(-1,-2,Gravity.CENTER);
        overlay.setMargins(dp(10),0,dp(10),0);
        stage.addView(pairPanel,overlay);
        ScrollView scroll=new ScrollView(this);
        scroll.setBackground(glass(24,0x28ffffff,0x0affffff));
        LinearLayout.LayoutParams side=new LinearLayout.LayoutParams(dp(302),-1);
        side.leftMargin=dp(12);
        row.addView(scroll,side);
        LinearLayout panel=new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(16),dp(12),dp(16),dp(12));
        scroll.addView(panel);
        text(panel,"PocketCam",25,WHITE).setTypeface(Typeface.DEFAULT_BOLD);
        details=text(panel,"",13,MINT);
        address=text(panel,"",16,WHITE);
        address.setTypeface(Typeface.MONOSPACE);
        address.setTextIsSelectable(true);
        address.setMinLines(2);
        LinearLayout options=new LinearLayout(this);
        panel.addView(options);
        lens=button(options);
        lens.setOnClickListener(v->{ front=!front; applySettings(); });
        options.addView(new Space(this),dp(8),1);
        quality=button(options);
        quality.setOnClickListener(v->{
            PopupMenu popup=new PopupMenu(this,v);
            for(int i:new int[]{3,0,1,2})popup.getMenu().add(0,i,Menu.NONE,descriptions[i]).setChecked(i==mode);
            popup.getMenu().setGroupCheckable(0,true,true);
            popup.setOnMenuItemClickListener(item->{
                int value=item.getItemId();
                if(mode!=value){mode=value;applySettings();}
                return true;
            });
            popup.show();
        });
        options.addView(new Space(this),dp(8),1);
        rate=button(options);
        rate.setOnClickListener(v->{
            PopupMenu popup=new PopupMenu(this,v);
            for(int value:VideoSettings.RATES)
                popup.getMenu().add(0,value,Menu.NONE,value+" fps").setChecked(value==fps);
            popup.getMenu().setGroupCheckable(0,true,true);
            popup.setOnMenuItemClickListener(item->{
                int value=item.getItemId();
                if(fps!=value){fps=value;applySettings();}
                return true;
            });
            popup.show();
        });
        start=button(panel);
        start.setTextSize(16);
        start.setOnClickListener(v->{
            if (Capture.active) {
                stopService(new Intent(this,Capture.class));
                return;
            }
            boolean camera=checkSelfPermission(android.Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED;
            boolean notify=Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED;
            if (camera || notify) {
                requestPermissions(notify ? new String[]{android.Manifest.permission.CAMERA,android.Manifest.permission.POST_NOTIFICATIONS}
                        : new String[]{android.Manifest.permission.CAMERA},1);
            } else begin();
        });
        hint=text(panel,"Sharing continues when locked. Tap Stop sharing here or in notifications.",13,MUTED);
        setContentView(root);
        render();
    }

    void render() {
        boolean live=Capture.active;
        if (live) { front=Capture.selfie; mode=Capture.mode; fps=Capture.fps; }
        else { preview.setVisibility(View.GONE); preview.setImageDrawable(null); }
        status.setText("●  "+Capture.label);
        details.setText(live ? Capture.resolution+"   /   PC LINK" : "WI-FI   /   UP TO 30 FPS");
        address.setText(Capture.url.isEmpty() ? (live ? "Connecting…" : "Use the same trusted Wi-Fi on both devices.") :
                Capture.url.replace(":8080/",":8080/\n"));
        lens.setText(front ? "Front  ⇄" : "Rear  ⇄");
        lens.setContentDescription(front?"Front camera, switch to rear":"Rear camera, switch to front");
        quality.setText(presets[mode]+" ▾");
        quality.setContentDescription("Quality, "+descriptions[mode]);
        rate.setText(fps+" fps ▾");
        rate.setContentDescription("Frame rate, "+fps+" frames per second");
        enableSettings(!Capture.changing);
        start.setText(live ? "Stop sharing" : "Start camera");
        syncNearby();
        start.setTextColor(0xff0a1930);
        start.setBackground(live ? glass(18,0xffffcdc9,0xffff9fb1) : glass(18,MINT,0xff85c9ff));
    }

    private void enableSettings(boolean enabled){
        for(TextView v:new TextView[]{lens,quality,rate}){
            v.setEnabled(enabled);
            v.setAlpha(enabled?1f:0.6f);
        }
    }

    private Intent settingsIntent(){
        return new Intent(this,Capture.class).putExtra("front",front)
                .putExtra("mode",mode).putExtra("fps",fps);
    }

    private void applySettings(){
        if(Capture.active){
            enableSettings(false);
            startService(settingsIntent().setAction("change"));
        }else{
            getSharedPreferences("video",MODE_PRIVATE).edit().putBoolean("front",front)
                    .putInt("mode",mode).putInt("fps",fps).apply();
            render();
        }
    }

    private void decide(boolean allow){
        if(nearby!=null && resumed && hasWindowFocus())nearby.decide(pendingRequest,allow);
        pairPanel.setVisibility(View.GONE);
        if(allow)hint.setText("Connecting to your PC…");
    }

    private void stopNearby(){
        listeningFor="";
        pendingRequest=null;
        pairPanel.setVisibility(View.GONE);
        if(nearby!=null){nearby.close();nearby=null;}
        if(multicast!=null && multicast.isHeld())multicast.release();
        multicast=null;
    }

    private void syncNearby(){
        boolean waiting=resumed && Capture.active && !Capture.url.isEmpty()
                && Capture.label.equals("Waiting for PC");
        if(!waiting){
            stopNearby();
            hint.setText(Capture.active?"Sharing continues when locked. Stop here or in notifications."
                    :"After starting, click Find phones on your PC. Use trusted Wi-Fi.");
            return;
        }
        if(listeningFor.equals(Capture.url))return;
        stopNearby();
        listeningFor=Capture.url;
        hint.setText("Click Find phones on your PC. Using a VPN? Allow local network access.");
        try{
            WifiManager wifi=getApplicationContext().getSystemService(WifiManager.class);
            multicast=wifi.createMulticastLock("PocketCam:nearby");
            multicast.acquire();
        }catch(RuntimeException ignored){/* Some devices receive broadcasts without a lock. */}
        final String link=Capture.url;
        try{
            nearby=new Nearby(Capture.wifiAddress,Capture.prefix,Nearby.PORT,
                    link.substring(link.lastIndexOf('/')+1),new Nearby.Listener(){
                public void request(Nearby.Request r){
                    runOnUiThread(()->{
                        if(!resumed || !link.equals(listeningFor) || nearby==null)return;
                        pendingRequest=r;
                        if(r!=null)pairText.setText("Match code  "+r.code+"  on your PC\n"+r.peer.getAddress().getHostAddress());
                        pairPanel.setVisibility(r==null?View.GONE:View.VISIBLE);
                    });
                }
                public void unavailable(){runOnUiThread(()->{
                    if(link.equals(listeningFor))manualOnly();
                });}
            },Capture.wifiNetwork::bindSocket);
            nearby.start();
        }catch(IllegalArgumentException ex){manualOnly();}
    }

    private void manualOnly(){
        stopNearby();
        hint.setText("Nearby search unavailable. Enter the link above on your PC.");
    }

    void show(Bitmap frame,int angle,boolean mirror) {
        if (frame==null || !Capture.active) return;
        preview.setVisibility(View.VISIBLE);
        Matrix matrix=new Matrix();
        matrix.postTranslate(-frame.getWidth()/2f,-frame.getHeight()/2f);
        matrix.postRotate(angle);
        float w=angle%180==0 ? frame.getWidth() : frame.getHeight();
        float h=angle%180==0 ? frame.getHeight() : frame.getWidth();
        float scale=Math.min(preview.getWidth()/w,preview.getHeight()/h);
        matrix.postScale(mirror ? -scale : scale,scale);
        matrix.postTranslate(preview.getWidth()/2f,preview.getHeight()/2f);
        preview.setImageBitmap(frame);
        preview.setImageMatrix(matrix);
    }

    public void onRequestPermissionsResult(int code,String[] names,int[] results) {
        super.onRequestPermissionsResult(code,names,results);
        if (checkSelfPermission(android.Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED) {
            pending=true;
            if (resumed) begin();
        } else status.setText("Allow camera access in Settings");
    }

    private void begin() {
        pending=false;
        if (Capture.active) return;
        Intent intent=settingsIntent()
                .putExtra("rotation",getWindowManager().getDefaultDisplay().getRotation()*90);
        if (Build.VERSION.SDK_INT>=26) startForegroundService(intent);
        else startService(intent);
    }
    protected void onStart() { super.onStart(); Capture.attach(this); }
    protected void onResume() { super.onResume(); resumed=true; syncNearby(); if (pending) begin(); }
    protected void onPause() { resumed=false; stopNearby(); super.onPause(); }
    protected void onStop() { if (Capture.screen==this) Capture.attach(null); super.onStop(); }
}
