package local.pocketcam;

import android.content.Context;
import android.graphics.Bitmap;
import android.renderscript.*;

// Only the small viewfinder passes through this converter. The full-size camera
// stream goes directly to MediaCodec. Keep the existing JPEG fallback for devices
// without the platform's YUV conversion intrinsic.
@SuppressWarnings("deprecation")
final class ViewfinderFrames {
    private final Context context;
    private final Bitmap[] frames=new Bitmap[3];
    private int index;
    private RenderScript rs;
    private ScriptIntrinsicYuvToRGB converter;
    private Allocation input,output;
    private boolean disabled;

    ViewfinderFrames(Context c){context=c.getApplicationContext();}

    synchronized Bitmap convert(byte[] pixels,int w,int h){
        if(disabled)return null;
        try{
            if(rs==null){
                rs=RenderScript.create(context);
                converter=ScriptIntrinsicYuvToRGB.create(rs,Element.U8_4(rs));
                Type yuv=new Type.Builder(rs,Element.U8(rs)).setX(pixels.length).create();
                Type rgb=new Type.Builder(rs,Element.RGBA_8888(rs)).setX(w).setY(h).create();
                input=Allocation.createTyped(rs,yuv);
                output=Allocation.createTyped(rs,rgb);
                converter.setInput(input);
            }
            index=(index+1)%frames.length;
            if(frames[index]==null)frames[index]=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
            input.copyFrom(pixels);
            converter.forEach(output);
            output.copyTo(frames[index]);
            return frames[index];
        }catch(RuntimeException | LinkageError unavailable){
            close();
            return null;
        }
    }

    synchronized void close(){
        disabled=true;
        try{
            if(converter!=null)converter.destroy();
            if(input!=null)input.destroy();
            if(output!=null)output.destroy();
            if(rs!=null)rs.destroy();
        }catch(RuntimeException | LinkageError ignored){}
    }
}
