package local.pocketcam;

import java.io.*;
import java.net.*;
import java.util.concurrent.atomic.AtomicInteger;
import static local.pocketcam.StreamTest.check;

public class SessionTest {
    private static InetAddress ip(String text)throws Exception{return InetAddress.getByName(text);}
    private static HttpURLConnection connect(String link)throws IOException{
        HttpURLConnection c=(HttpURLConnection)new URL(link).openConnection();
        c.setRequestProperty("X-PocketCam","avc");
        c.setReadTimeout(2500);
        return c;
    }
    public static void main(String[] args)throws Exception{
        LocalSubnet lan=new LocalSubnet(ip("192.168.3.15"),23);
        check(lan.contains(ip("192.168.2.1")));
        check(lan.contains(ip("192.168.3.254")));
        for(String addr:new String[]{"192.168.2.0","192.168.3.255","192.168.4.2","10.0.8.2","127.0.0.1","::1"})
            check(!lan.contains(ip(addr)));
        check(!new LocalSubnet(ip("10.0.0.5"),7).contains(ip("11.0.0.2")));
        check(!new LocalSubnet(ip("169.254.1.5"),8).contains(ip("169.10.1.2")));
        for(int rate:VideoSettings.RATES){
            VideoSettings set=new VideoSettings(true,VideoSettings.HD,rate);
            for(int sensor:new int[]{15,24,25,30,48,60}){
                boolean[] pattern=set.cadence(sensor);
                int count=0;
                for(int i=0;i<sensor;i++)if(pattern[i%pattern.length])count++;
                check(count==Math.min(sensor,rate));
            }
        }
        check(new VideoSettings(false,-1,90).fps==30);
        AtomicInteger connections=new AtomicInteger();
        try(Stream server=new Stream(new LocalSubnet(ip("127.0.0.1"),24),0,
                live->{if(live)connections.incrementAndGet();})){
            String link="http://127.0.0.1:"+server.port()+server.path+"/video";
            server.resumeSource(0,30,()->{});
            try(Socket remote=new Socket()){
                remote.bind(new InetSocketAddress(ip("127.0.1.1"),0));
                remote.connect(new InetSocketAddress(ip("127.0.0.1"),server.port()));
                remote.setSoTimeout(2000);
                check(remote.getInputStream().read()==-1);
            }
            HttpURLConnection viewer=connect(link);
            DataInputStream input=new DataInputStream(viewer.getInputStream());
            server.publishAvc(new byte[]{1},true);
            check(input.readInt()==1 && input.read()==1);
            server.setFrameRate(24);
            server.pauseSource();
            check(!server.wantsAvc() && server.connected());
            server.publishAvc(new byte[]{2},true);
            server.resumeSource(0,15,()->{});
            server.publishAvc(new byte[]{3},false);
            server.publishAvc(new byte[]{4},true);
            check(input.readInt()==1 && input.read()==4 && connections.get()==1);
            server.pauseSource();
            server.resumeSource(180,24,()->{});
            check(input.read()==-1);
            HttpURLConnection next=connect(link);
            check("180".equals(next.getHeaderField("X-Rotation")));
            check("24".equals(next.getHeaderField("X-FPS")));
            server.pauseSource();
            server.resumeSource(180,15,null);
            check(next.getInputStream().read()==-1);
            HttpURLConnection jpeg=connect(link);
            check(jpeg.getContentType().startsWith("multipart/"));
            StreamTest.untilRequested(server);
            server.pauseSource();
            server.resumeSource(180,30,null);
            check(server.wantsFrame());
            ByteArrayOutputStream data=new ByteArrayOutputStream();
            data.write(42);
            server.publish(data);
            check(new DataInputStream(jpeg.getInputStream()).readLine().equals("--frame"));
            check(connections.get()==3);
        }
        System.out.println("LAN restriction, cadence, source changes and stable link passed");
    }
}
