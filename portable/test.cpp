#include "common.h"
#include <dshow.h>
#include <qedit.h>
constexpr GUID CLSID_NullRenderer={0xc1f400a4,0x3f08,0x11d3,{0x9f,0x0b,0x00,0x60,0x08,0x03,0x9e,0x37}};
#define CHECK(x) do { HRESULT hr=(x); if(hr!=S_OK){printf("%s failed: %lx\n",#x,hr);return 1;} }while(0)
int main(int argc,char**){
    CoInitializeEx(nullptr,COINIT_MULTITHREADED);
    if(argc>1){PostMessageW(FindWindowW(L"PocketCamReceiver",nullptr),WM_CLOSE,0,0);return 0;}
    ICreateDevEnum *dev;
    CHECK(CoCreateInstance(CLSID_SystemDeviceEnum,nullptr,CLSCTX_INPROC_SERVER,IID_PPV_ARGS(&dev)));
    IEnumMoniker *list;
    CHECK(dev->CreateClassEnumerator(CLSID_VideoInputDeviceCategory,&list,0));
    IMoniker *mon;
    IBaseFilter *cam=nullptr;
    while(list->Next(1,&mon,nullptr)==S_OK){
        IPropertyBag *bag;
        CHECK(mon->BindToStorage(nullptr,nullptr,IID_PPV_ARGS(&bag)));
        VARIANT v={};
        if(SUCCEEDED(bag->Read(L"FriendlyName",&v,nullptr)) && v.vt==VT_BSTR){
            printf("Found %ls\n",v.bstrVal);
            if(!wcscmp(v.bstrVal,L"PocketCam")){
                CHECK(mon->BindToObject(nullptr,nullptr,IID_PPV_ARGS(&cam)));
                break;
            }
        }
        VariantClear(&v); bag->Release(); mon->Release();
    }
    if(!cam)return 2;
    IGraphBuilder *g;
    CHECK(CoCreateInstance(CLSID_FilterGraph,nullptr,CLSCTX_INPROC_SERVER,IID_PPV_ARGS(&g)));
    IBaseFilter *grab,*sink;
    CHECK(CoCreateInstance(CLSID_SampleGrabber,nullptr,CLSCTX_INPROC_SERVER,IID_PPV_ARGS(&grab)));
    CHECK(CoCreateInstance(CLSID_NullRenderer,nullptr,CLSCTX_INPROC_SERVER,IID_PPV_ARGS(&sink)));
    ISampleGrabber *sg;
    CHECK(grab->QueryInterface(IID_PPV_ARGS(&sg)));
    CHECK(sg->SetBufferSamples(TRUE));
    CHECK(g->AddFilter(cam,L"PocketCam"));
    CHECK(g->AddFilter(grab,L"Grab"));
    CHECK(g->AddFilter(sink,L"Sink"));
    ICaptureGraphBuilder2 *builder;
    CHECK(CoCreateInstance(CLSID_CaptureGraphBuilder2,nullptr,CLSCTX_INPROC_SERVER,IID_PPV_ARGS(&builder)));
    CHECK(builder->SetFiltergraph(g));
    CHECK(builder->RenderStream(&PIN_CATEGORY_CAPTURE,&MEDIATYPE_Video,cam,grab,sink));
    IMediaControl *control;
    CHECK(g->QueryInterface(IID_PPV_ARGS(&control)));
    HRESULT hr=control->Run(); printf("Run %lx\n",hr);
    Sleep(1000);
    long n=MAX_BYTES;
    BYTE *data=new BYTE[n];
    CHECK(sg->GetCurrentBuffer(&n,(long*)data));
    BYTE *mid=data+n/2+(n==MAX_BYTES?1920:W)*3/2;
    printf("%ld bytes, center BGR %d %d %d\n",n,mid[0],mid[1],mid[2]);
    if(FAILED(control->Stop()))return 4;
    return ((n==BYTES || n==MAX_BYTES) && mid[2]>240 && mid[0]<10)?0:3;
}
