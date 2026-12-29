package local.pocketcam;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.concurrent.*;

final class Stream implements Closeable {
    interface Listener { void changed(boolean connected); }

    final String path = "/" + String.format(java.util.Locale.US, "%010x",
            new SecureRandom().nextLong() & 0xffffffffffL);
    private final ServerSocket server;
    private final Listener listener;
    private volatile int angle, fps;
    private final LocalSubnet subnet;
    private boolean switching,requestedAvc;
    private final ExecutorService workers = Executors.newFixedThreadPool(3);
    private final Semaphore slots = new Semaphore(3);
    private final java.util.Set<Socket> clients = new java.util.HashSet<>();
    private Socket viewer;
    private Runnable sync;
    private final java.util.ArrayDeque<byte[]> packets = new java.util.ArrayDeque<>();
    private boolean avc, waitingForKey;
    private long writingSince;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private boolean wanted, ready;
    private ByteArrayOutputStream jpeg;

    Stream(InetAddress address, int port, int angle, int fps, Listener listener) throws IOException {
        this(address, port, angle, fps, listener, null);
    }

    Stream(InetAddress address, int port, int angle, int fps, Listener listener, Runnable sync) throws IOException {
        this(address,port,angle,fps,listener,sync,null);
    }

    Stream(LocalSubnet subnet,int port,Listener listener)throws IOException{
        this(subnet.address,port,0,0,listener,null,subnet);
    }

    private Stream(InetAddress address,int port,int angle,int fps,Listener listener,Runnable sync,LocalSubnet subnet)throws IOException{
        this.subnet=subnet;
        switching=fps==0;
        this.sync = sync;
        this.listener = listener;
        this.angle = angle;
        this.fps = fps;
        server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(address,port),4);
        timer.scheduleWithFixedDelay(this::checkWriter,1,1,TimeUnit.SECONDS);
        new Thread(this::accept, "PocketCam HTTP").start();
    }

    void setFrameRate(int fps){this.fps=fps;}
    synchronized boolean connected(){return viewer!=null;}

    // Preserve the listener, token and compatible viewers across source changes.
    synchronized void pauseSource(){
        switching=true;
        packets.clear();
        waitingForKey=true;
        ready=wanted=false;
        jpeg=null;
    }

    synchronized void resumeSource(int rotation,int rate,Runnable requestKey){
        if(server.isClosed())return;
        if(viewer!=null && (angle!=rotation || avc!=(requestedAvc && requestKey!=null))){
            // Rotation and codec are HTTP headers. The Windows receiver retries
            // this same session URL automatically when it needs new headers.
            try{viewer.close();}catch(IOException ignored){}
            viewer=null;
            avc=false;
            listener.changed(false);
        }
        angle=rotation;
        fps=rate;
        sync=requestKey;
        switching=false;
        if(viewer!=null){
            writingSince=System.nanoTime();
            if(avc)sync.run();
            else wanted=true;
        }
        notifyAll();
    }

    int port() { return server.getLocalPort(); }

    // A vanished Wi-Fi peer can otherwise hold the single viewer slot for minutes.
    private synchronized void checkWriter() {
        if(!switching && viewer!=null && writingSince!=0 && System.nanoTime()-writingSince>4000000000L) {
            try { viewer.close(); } catch(IOException ignored) {}
            notifyAll();
        }
    }

    private void accept() {
        try {
            while (!server.isClosed()) {
                Socket s = server.accept();
                if(subnet!=null && !subnet.contains(s.getInetAddress())){s.close();continue;}
                synchronized (this) {
                    if (server.isClosed() || !slots.tryAcquire()) {
                        s.close();
                        continue;
                    }
                    clients.add(s);
                    workers.execute(() -> serve(s));
                }
            }
        } catch (IOException ignored) { close(); }
    }

    private static void send(OutputStream out, String text) throws IOException {
        out.write(text.getBytes(StandardCharsets.US_ASCII));
    }

    private void serve(Socket s) {
        try (Socket client = s) {
            client.setSoTimeout(3000);
            client.setTcpNoDelay(true);
            client.setSendBufferSize(65536);
            InputStream in = new BufferedInputStream(client.getInputStream());
            OutputStream out = client.getOutputStream();
            StringBuilder headers = new StringBuilder();
            while (headers.length() < 8192) {
                int c = in.read();
                if (c < 0) return;
                headers.append((char)c);
                int n = headers.length();
                if (n >= 4 && headers.substring(n-4).equals("\r\n\r\n")) break;
            }
            String line = headers.toString();
            String ok = "HTTP/1.1 200 OK\r\nCache-Control: no-store\r\nConnection: close\r\nReferrer-Policy: no-referrer\r\nContent-Type: ";
            if (line.startsWith("GET " + path + " HTTP/")) {
                send(out, ok + "text/html\r\n\r\n<!doctype html><title>PocketCam</title>"
                        + "<style>body{margin:0;background:black;display:grid;place-items:center;height:100vh;overflow:hidden}"
                        + "img{object-fit:contain;transform:rotate(" + angle + "deg);"
                        + (angle%180==0 ? "width:100vw;height:100vh" : "width:100vh;height:100vw")
                        + "}</style><img src='" + path + "/video' onerror='setTimeout(()=>this.src=this.src,1500)'>");
                return;
            }
            if (!line.startsWith("GET " + path + "/video HTTP/")) {
                send(out, "HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n");
                return;
            }
            boolean useAvc;
            Runnable firstKey;
            int rotation,rate;
            synchronized (this) {
                while(switching && !server.isClosed())wait();
                if (viewer != null || server.isClosed()) {
                    send(out, "HTTP/1.1 503 Busy\r\nConnection: close\r\n\r\n");
                    return;
                }
                requestedAvc=line.toLowerCase(java.util.Locale.US).contains("\r\nx-pocketcam: avc\r\n");
                firstKey=sync;
                useAvc=requestedAvc && firstKey!=null;
                rotation=angle;
                rate=fps;
                viewer = s;
                avc = useAvc;
                waitingForKey = true;
                writingSince = System.nanoTime();
                listener.changed(true);
            }
            if(useAvc){
                send(out,ok+"application/x-pocketcam-avc\r\nX-Rotation: "+rotation+"\r\nX-FPS: "+rate+"\r\n\r\n");
                firstKey.run();
                DataOutputStream video=new DataOutputStream(new BufferedOutputStream(out,16384));
                while(!s.isClosed()){
                    byte[] unit;
                    synchronized(this){
                        while(packets.isEmpty() && !s.isClosed()) wait();
                        if(s.isClosed()) return;
                        unit=packets.removeFirst();
                    }
                    video.writeInt(unit.length);
                    video.write(unit);
                    video.flush();
                    synchronized(this){writingSince=System.nanoTime();}
                }
                return;
            }
            send(out, ok + "multipart/x-mixed-replace; boundary=frame\r\nX-Rotation: " + rotation + "\r\nX-FPS: " + rate + "\r\n\r\n");
            while (!s.isClosed()) {
                ByteArrayOutputStream frame;
                synchronized (this) {
                    if (s.isClosed() || viewer != s) return;
                    wanted = !switching;
                    while (!ready && !s.isClosed()) wait();
                    if (s.isClosed()) return;
                    frame = jpeg;
                    ready = false;
                }
                send(out, "--frame\r\nContent-Type: image/jpeg\r\nContent-Length: " + frame.size() + "\r\n\r\n");
                frame.writeTo(out);
                send(out, "\r\n");
                synchronized(this){writingSince=System.nanoTime();}
            }
        } catch (IOException | InterruptedException ignored) {
            // Viewer disconnected or streaming stopped.
        } finally {
            synchronized (this) {
                clients.remove(s);
                slots.release();
                if (viewer == s) {
                    viewer = null;
                    avc = false;
                    packets.clear();
                    writingSince=0;
                    wanted = ready = false;
                    listener.changed(false);
                }
            }
        }
    }

    synchronized boolean wantsAvc(){return !switching && avc;}

    // A P frame needs its predecessors. Discard an entire stale chain, then
    // restart at an IDR with the encoder parameter sets attached.
    synchronized void publishAvc(byte[] unit, boolean key) {
        if(!avc || switching)return;
        if(key){packets.clear(); waitingForKey=false;}
        if(waitingForKey)return;
        if(packets.size()>=3){
            packets.clear();
            waitingForKey=true;
            sync.run();
            return;
        }
        packets.addLast(unit);
        notifyAll();
    }

    synchronized boolean wantsFrame() { return wanted; }

    // The encoder can reuse its buffer only after the writer asks for another frame.
    synchronized void publish(ByteArrayOutputStream frame) {
        if (!wanted) return;
        jpeg = frame;
        wanted = false;
        ready = true;
        notifyAll();
    }

    public synchronized void close() {
        try { server.close(); } catch (IOException ignored) {}
        for (Socket s : clients) {
            try { s.close(); } catch (IOException ignored) {}
        }
        wanted = false;
        notifyAll();
        timer.shutdownNow();
        workers.shutdownNow();
    }
}
