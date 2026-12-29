package local.pocketcam;

import java.net.*;
import java.util.*;
import java.io.*;
import java.util.concurrent.atomic.AtomicBoolean;

// Replay length-prefixed Annex B frames to exercise the real server and receiver.
public class VideoFeed {
    public static void main(String[] args) throws Exception {
        ArrayList<byte[]> packets=new ArrayList<>();
        try(DataInputStream input=new DataInputStream(new FileInputStream(args[1]))){
            while(input.available()>0)packets.add(input.readNBytes(input.readInt()));
        }
        AtomicBoolean sync=new AtomicBoolean();
        InetAddress ip=InetAddress.getByName(args[0]);
        try(Stream server=new Stream(ip,8080,Integer.parseInt(args[2]),30,
                b->System.err.println("Active "+b),()->sync.set(true))){
            System.out.println("http://"+ip.getHostAddress()+":8080"+server.path);
            int i=0;
            long time=System.nanoTime();
            while(true){
                if(sync.getAndSet(false))i=0;
                if(server.wantsAvc()){
                    server.publishAvc(packets.get(i),i%30==0);
                    i=(i+1)%packets.size();
                }
                time+=33333333;
                Thread.sleep(Math.max(0,(time-System.nanoTime())/1000000));
            }
        }
    }
}
