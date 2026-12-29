package local.pocketcam;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import javax.imageio.ImageIO;

// Run by receiver_test.py with the same HTTP implementation used on Android.
public class Feed {
    public static void main(String[] args) throws Exception {
        try (Stream stream = new Stream(InetAddress.getByName("127.0.0.1"),0,90,24,b -> {})) {
            System.out.println(stream.port()+" "+stream.path);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            BufferedImage image = new BufferedImage(640,360,BufferedImage.TYPE_INT_RGB);
            for (int n=0;n<10;n++) {
                while (!stream.wantsFrame()) Thread.sleep(5);
                bytes.reset();
                image.setRGB(0,0,320,180,new int[320*180],0,320);
                ImageIO.write(image,"jpeg",bytes);
                stream.publish(bytes);
            }
            while (!stream.wantsFrame()) Thread.sleep(5);
        }
    }
}
