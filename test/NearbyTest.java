package local.pocketcam;

import java.net.*;
import java.util.concurrent.*;
import java.nio.charset.StandardCharsets;

public class NearbyTest {
    static void send(DatagramSocket client,InetSocketAddress server,String query)throws Exception{
        byte[] bytes=query.getBytes(StandardCharsets.US_ASCII);
        client.send(new DatagramPacket(bytes,bytes.length,server));
    }
    static String response(DatagramSocket client)throws Exception{
        byte[] data=new byte[128];
        DatagramPacket r=new DatagramPacket(data,data.length);
        try{client.receive(r);}catch(SocketTimeoutException timeout){return null;}
        return new String(data,0,r.getLength(),StandardCharsets.US_ASCII);
    }
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args)throws Exception{
        InetAddress local=InetAddress.getByName("127.0.0.1");
        int port;
        try(DatagramSocket probe=new DatagramSocket(0,local)){port=probe.getLocalPort();}
        InetSocketAddress server=new InetSocketAddress(local,port);
        String id="abcdef0123456789abcdef0123456789";
        String query="POCKETCAM/5 FIND "+id+" 0192";
        BlockingQueue<Nearby.Request> pending=new LinkedBlockingQueue<>();
        try(DatagramSocket client=new DatagramSocket(0,local);
            DatagramSocket other=new DatagramSocket(0,local);
            Nearby nearby=new Nearby(local,24,port,"abcd123456",new Nearby.Listener(){
                public void request(Nearby.Request r){if(r!=null)pending.add(r);}
                public void unavailable(){throw new AssertionError();}
            })){
            client.setSoTimeout(350);
            other.setSoTimeout(350);
            nearby.start();
            Thread.sleep(100);
            send(client,server,query+" extra");
            check(response(client)==null && pending.isEmpty());
            send(client,server,query);
            Nearby.Request first=pending.poll(1,TimeUnit.SECONDS);
            check(first!=null && first.code.equals("0192"));
            check(response(client)==null);
            nearby.decide(first,false);
            send(client,server,query);
            check(response(client)==null && pending.isEmpty());
            send(client,server,query.replace("abcdef","fedcba"));
            Nearby.Request approved=pending.poll(1,TimeUnit.SECONDS);
            check(approved!=null);
            send(other,server,query.replace("abcdef","fedcba"));
            nearby.decide(first,true);
            check(response(client)==null);
            nearby.decide(approved,true);
            check(("POCKETCAM/5 OK "+approved.nonce+" abcd123456").equals(response(client)));
            check(response(other)==null);
            send(other,server,query);
            Nearby.Request expired=pending.poll(1,TimeUnit.SECONDS);
            check(expired!=null);
            Thread.sleep(3850);
            nearby.decide(expired,true);
            check(response(other)==null);
        }
        System.out.println("Nearby approval, decline, duplicate, peer binding and expiry passed");
    }
}
