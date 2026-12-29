#pragma once
#include <codec_api.h>
#include <libyuv.h>
#include <memory>

constexpr int PW=640,PH=360;
static SRWLOCK previewLock=SRWLOCK_INIT;
static BYTE previewPixels[PW*PH*4];
static ULONGLONG shownAt;
static constexpr UINT FRAME_READY=WM_APP+3, STATS=WM_APP+4;
static LONG pendingPaint;
static wchar_t stats[64]=L"READY";
static void present(const BYTE *argb,int width){
    static BYTE preview[PW*PH*4];
    int height=width*9/16;
    libyuv::ARGBScale(argb,width*4,width,height,preview,PW*4,PW,PH,libyuv::kFilterBox);
    AcquireSRWLockExclusive(&previewLock);
    memcpy(previewPixels,preview,PW*PH*4);
    shownAt=GetTickCount64();
    ReleaseSRWLockExclusive(&previewLock);
    if(!InterlockedExchange(&pendingPaint,1))PostMessageW(window,FRAME_READY,0,0);
}

struct Video {
    ISVCDecoder *avc=nullptr;
    static constexpr int limit=1920*1080;
    std::unique_ptr<BYTE[]> rgb{new BYTE[limit*4]},rotated{new BYTE[limit*4]},
                            fitted{new BYTE[limit*4]}, bgr{new BYTE[MAX_BYTES]};
    bool start(){
        if(WelsCreateDecoder(&avc)!=0 || !avc)return false;
        SDecodingParam p={};
        p.sVideoProperty.eVideoBsType=VIDEO_BITSTREAM_AVC;
        p.eEcActiveIdc=ERROR_CON_DISABLE;
        return avc->Initialize(&p)==0;
    }
    ~Video(){
        if(avc){avc->Uninitialize(); WelsDestroyDecoder(avc);}
    }
    int sourceWidth=0,sourceHeight=0;
    bool publish(int w,int h,int angle){
        sourceWidth=w; sourceHeight=h;
        auto src=rgb.get();
        if(angle){
            if(libyuv::ARGBRotate(src,w*4,rotated.get(),(angle==180?w:h)*4,w,h,
                                  static_cast<libyuv::RotationMode>(angle)))return false;
            src=rotated.get();
            if(angle!=180){int tmp=w;w=h;h=tmp;}
        }
        int width=sourceWidth==1920?1920:W,height=width*9/16;
        if(w!=width || h!=height){
            int dw=width,dh=height;
            if(w*height>h*width)dh=width*h/w;
            else dw=height*w/h;
            if(!dw||!dh)return false;
            auto canvas=fitted.get();
            if(dw!=width || dh!=height)memset(canvas,0,width*height*4);
            auto first=canvas+4*((height-dh)/2*width+(width-dw)/2);
            if(libyuv::ARGBScale(src,w*4,w,h,first,width*4,dw,dh,libyuv::kFilterBilinear))return false;
            src=canvas;
        }
        // DirectShow receives bottom-up RGB24. The viewfinder stays top-down.
        if(libyuv::ARGBToRGB24(src,width*4,bgr.get(),width*3,width,-height))return false;
        if(!pipeOut.acquire())return false;
        memcpy(pipeOut.frame->pixels,bgr.get(),width*height*3);
        pipeOut.frame->width=width;
        pipeOut.frame->updated=GetTickCount64();
        pipeOut.unlock();
        if(!IsIconic(window))present(src,width);
        return true;
    }
    bool decodeAvc(BYTE *packet,int length,int angle){
        unsigned char *planes[3]={};
        SBufferInfo output={};
        DECODING_STATE result=avc->DecodeFrameNoDelay(packet,length,planes,&output);
        if(result!=dsErrorFree || output.iBufferStatus!=1)return false;
        auto &info=output.UsrData.sSystemBuffer;
        int w=info.iWidth,h=info.iHeight;
        if(w<=0||h<=0||w>1920||h>1088||w*h>limit)return false;
        if(libyuv::H420ToARGB(planes[0],info.iStride[0],planes[1],info.iStride[1],
                              planes[2],info.iStride[1],rgb.get(),4*w,w,h))return false;
        return publish(w,h,angle);
    }
    bool decodeJpeg(BYTE *bytes,DWORD size,int angle){
        IStream *stream=SHCreateMemStream(bytes,size);
        if(!stream)return false;
        bool ok=false;
        {
            Bitmap jpeg(stream,FALSE);
            UINT w=jpeg.GetWidth(),h=jpeg.GetHeight();
            if(w && h && w<=4096 && h<=4096 && w*h<=limit && jpeg.GetLastStatus()==Ok){
                Rect area(0,0,w,h);
                BitmapData bits={};
                if(jpeg.LockBits(&area,ImageLockModeRead,PixelFormat32bppARGB,&bits)==Ok){
                    libyuv::ARGBCopy((BYTE*)bits.Scan0,bits.Stride,rgb.get(),w*4,w,h);
                    jpeg.UnlockBits(&bits);
                    ok=publish(w,h,angle);
                }
            }
        }
        stream->Release();return ok;
    }
};
