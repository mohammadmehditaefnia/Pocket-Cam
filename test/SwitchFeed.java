package local.pocketcam;

import java.net.*;
import java.util.*;
import java.io.*;
import java.util.concurrent.atomic.AtomicBoolean;

// Run with a private test address and two length-prefixed Annex B sample files.
// Each file must start with an IDR and have an IDR every 30 frames.
public class SwitchFeed {
    static List<byte[]> load(String file)throws IOException{
        ArrayList<byte[]> packets=new ArrayList<>();
        try(DataInputStream input=new DataInputStream(new FileInputStream(file))){
            while(input.available()>0)packets.add(input.readNBytes(input.readInt()));
        }
        return packets;
    }
    public static void main(String[] args)throws Exception{
        List<byte[]> hd=load(args[1]),full=load(args[2]);
        AtomicBoolean sync=new AtomicBoolean();
        InetAddress ip=InetAddress.getByName(args[0]);
        try(Stream server=new Stream(new LocalSubnet(ip,24),8080,live->System.err.println("viewer "+live))){
            server.resumeSource(0,30,()->sync.set(true));
            System.out.println("http://"+ip.getHostAddress()+":8080"+server.path);
            for(int step=0;step<3;step++){
                int fps=new int[]{30,15,24}[step];
                List<byte[]> units=step==1?full:hd;
                if(step!=0){
                    server.pauseSource();
                    Thread.sleep(250);
                    server.resumeSource(step==2?180:0,fps,()->sync.set(true));
                }
                for(int wait=0;!server.wantsAvc() && wait<1000;wait++)Thread.sleep(10);
                if(!server.wantsAvc())throw new AssertionError("Viewer did not reconnect");
                System.err.println("step "+step);
                long next=System.nanoTime();
                int index=0;
                for(int i=0;i<fps*5;i++){
                    if(sync.getAndSet(false))index=0;
                    server.publishAvc(units.get(index),index%30==0);
                    index=(index+1)%units.size();
                    next+=1000000000L/fps;
                    Thread.sleep(Math.max(0,(next-System.nanoTime())/1000000));
                }
            }
        }
    }
}
