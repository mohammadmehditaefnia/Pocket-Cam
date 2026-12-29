package local.pocketcam;

import java.io.*;
import java.net.*;
import java.util.concurrent.atomic.AtomicInteger;

public class AvcTest {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args) throws Exception {
        AtomicInteger requests=new AtomicInteger();
        try(Stream s=new Stream(InetAddress.getByName("127.0.0.1"),0,90,30,b->{},requests::incrementAndGet)){
            String link="http://127.0.0.1:"+s.port()+s.path+"/video";
            HttpURLConnection c=StreamTest.get(link);
            c.setRequestProperty("X-PocketCam","avc");
            check("application/x-pocketcam-avc".equals(c.getContentType()));
            check("90".equals(c.getHeaderField("X-Rotation")));
            check(s.wantsAvc() && !s.wantsFrame());
            DataInputStream in=new DataInputStream(c.getInputStream());
            s.publishAvc(new byte[]{1},false);
            s.publishAvc(new byte[]{2,3},true);
            check(in.readInt()==2 && in.read()==2 && in.read()==3);
            // Prevent the writer from taking a frame until the queue overflows.
            synchronized(s){
                for(int i=0;i<6;i++)s.publishAvc(new byte[]{4},false);
                check(requests.get()==2);
                s.publishAvc(new byte[]{5},true);
                s.publishAvc(new byte[]{6},false);
            }
            check(in.readInt()==1 && in.read()==5);
            check(in.readInt()==1 && in.read()==6);
            check(StreamTest.get(link).getResponseCode()==503);
            s.close();
            check(in.read()==-1);
        }
        System.out.println("AVC negotiation, congestion recovery and shutdown passed");
    }
}
