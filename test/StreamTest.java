package local.pocketcam;

import java.awt.image.BufferedImage;
import java.io.*;
import java.net.*;
import javax.imageio.ImageIO;

public class StreamTest {
    static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }
    static HttpURLConnection get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection)new URL(url).openConnection();
        c.setReadTimeout(3000);
        return c;
    }
    static void untilRequested(Stream s) throws Exception {
        for(int i=0;i<300 && !s.wantsFrame();i++) Thread.sleep(10);
        check(s.wantsFrame());
    }
    public static void main(String[] args) throws Exception {
        try(Stream s = new Stream(InetAddress.getByName("127.0.0.1"),0,180,15,b -> {})) {
            String base = "http://127.0.0.1:"+s.port();
            String page = base+s.path;
            check(get(base+"/").getResponseCode()==404);
            check(get(base+"/wrong/video").getResponseCode()==404);
            check(new String(get(page).getInputStream().readAllBytes()).contains("rotate(180deg)"));
            check(!s.wantsFrame());
            HttpURLConnection c = get(page+"/video");
            check(c.getResponseCode()==200);
            check(get(page+"/video").getResponseCode()==503);
            DataInputStream in = new DataInputStream(c.getInputStream());
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            for(int i=1;i<=12;i++) {
                untilRequested(s);
                data.reset();
                ImageIO.write(new BufferedImage(100+i,100,BufferedImage.TYPE_INT_RGB),"jpeg",data);
                s.publish(data);
                check(in.readLine().equals("--frame"));
                check(in.readLine().equals("Content-Type: image/jpeg"));
                check(in.readLine().equals("Content-Length: "+data.size()));
                check(in.readLine().isEmpty());
                byte[] jpg = in.readNBytes(data.size());
                check(ImageIO.read(new ByteArrayInputStream(jpg)).getWidth()==100+i);
                check(in.readLine().isEmpty());
            }
            s.close();
            check(in.read()==-1);
        }
        System.out.println("Stream tests passed");
    }
}
