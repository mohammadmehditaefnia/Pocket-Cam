package local.pocketcam;

import java.io.Closeable;
import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Only the search message is broadcast. An approved link goes to the requesting socket. */
final class Nearby implements Closeable {
    static final int PORT=48085;
    private static final Pattern FIND=Pattern.compile("POCKETCAM/5 FIND ([0-9a-f]{32}) ([0-9]{4})");
    interface Listener {
        void request(Request r);
        void unavailable();
    }
    static final class Request {
        final InetSocketAddress peer;
        final String nonce,code;
        Request(InetSocketAddress peer,String nonce,String code){
            this.peer=peer;this.nonce=nonce;this.code=code;
        }
    }

    private final Listener listener;
    private final String token;
    interface Binder { void bind(DatagramSocket socket) throws IOException; }
    private final LocalSubnet subnet;
    private final int port;
    private final Binder binder;
    private volatile boolean closed;
    private volatile DatagramSocket socket;
    private Request pending,accepted;
    private String ignored="";
    private long expires,lastSeen;
    Nearby(InetAddress ip,int prefix,int port,String token,Listener l){
        this(ip,prefix,port,token,l,socket->{});
    }
    Nearby(InetAddress ip,int prefix,int port,String token,Listener l,Binder binding){
        if(!token.matches("[a-f0-9]{10}"))throw new IllegalArgumentException();
        this.port=port;
        subnet=new LocalSubnet(ip,prefix);
        binder=binding;
        this.token=token;
        listener=l;
    }

    void start(){new Thread(this::listen,"PocketCam nearby").start();}

    private void listen(){
        try(DatagramSocket udp=new DatagramSocket(null)){
            socket=udp;
            if(closed)return;
            binder.bind(udp);
            udp.setBroadcast(true);
            udp.bind(new InetSocketAddress(port));
            udp.setSoTimeout(200);
            byte[] data=new byte[128];
            DatagramPacket packet=new DatagramPacket(data,data.length);
            while(!closed){
                packet.setLength(data.length);
                try{udp.receive(packet);receive(packet);}
                catch(SocketTimeoutException timeout){/* expire requests even on a quiet LAN */}
                flush(udp);
            }
        }catch(IOException|SecurityException ex){
            if(!closed)listener.unavailable();
        }
    }

    private static long now(){return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());}

    private synchronized void receive(DatagramPacket p){
        if(closed || !(p.getAddress() instanceof Inet4Address) || p.getPort()<1024)return;
        if(!subnet.contains(p.getAddress()))return;
        Matcher m=FIND.matcher(new String(p.getData(),0,p.getLength(),StandardCharsets.US_ASCII));
        if(!m.matches() || ignored.equals(m.group(1)))return;
        if(pending!=null){
            if(pending.peer.equals(p.getSocketAddress()) && pending.nonce.equals(m.group(1)))
                lastSeen=now();
            return;
        }
        pending=new Request((InetSocketAddress)p.getSocketAddress(),m.group(1),m.group(2));
        lastSeen=now();
        expires=lastSeen+30000;
        listener.request(pending);
    }

    synchronized void decide(Request request,boolean allow){
        if(closed || request==null || request!=pending)return;
        if(allow && now()<expires && now()-lastSeen<3500)accepted=request;
        else clear();
    }

    private void clear(){
        ignored=pending.nonce;
        pending=accepted=null;
        listener.request(null);
    }

    private synchronized void flush(DatagramSocket udp)throws IOException{
        if(closed || pending==null)return;
        if(now()>=expires || now()-lastSeen>=3500){clear();return;}
        if(accepted!=null){
            byte[] reply=("POCKETCAM/5 OK "+accepted.nonce+" "+token).getBytes(StandardCharsets.US_ASCII);
            DatagramPacket packet=new DatagramPacket(reply,reply.length,accepted.peer);
            for(int i=0;i<3;i++)udp.send(packet);
            clear();
        }
    }

    public void close(){
        closed=true;
        DatagramSocket udp=socket;
        if(udp!=null)udp.close();
    }
}
