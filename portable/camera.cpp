#include <type_traits>
#include "common.h"
#include <dshow.h>
#include <ks.h>
#include <ksproxy.h>
#include <ksmedia.h>
#include <new>

// One DirectShow capture pin. Frames are bottom-up BGR in a fixed-size DIB.
static LONG objects;
constexpr REFERENCE_TIME tick=10000000/30;
struct Dimensions {
    int w=W,h=H,bytes=BYTES;
};
static HRESULT format(AM_MEDIA_TYPE *m,Dimensions d) {
    if(!m) return E_POINTER;
    *m={};
    auto v=(VIDEOINFOHEADER*)CoTaskMemAlloc(sizeof(VIDEOINFOHEADER));
    if(!v) return E_OUTOFMEMORY;
    *v={};
    v->AvgTimePerFrame=tick;
    v->dwBitRate=d.bytes*8*30;
    v->bmiHeader={sizeof(BITMAPINFOHEADER),d.w,d.h,1,24,BI_RGB,(DWORD)d.bytes};
    m->majortype=MEDIATYPE_Video;
    m->subtype=MEDIASUBTYPE_RGB24;
    m->bFixedSizeSamples=TRUE;
    m->lSampleSize=d.bytes;
    m->formattype=FORMAT_VideoInfo;
    m->cbFormat=sizeof(*v);
    m->pbFormat=(BYTE*)v;
    return S_OK;
}
static HRESULT allocateType(AM_MEDIA_TYPE **out,Dimensions d) {
    if(!out) return E_POINTER;
    *out=(AM_MEDIA_TYPE*)CoTaskMemAlloc(sizeof(AM_MEDIA_TYPE));
    if(!*out) return E_OUTOFMEMORY;
    HRESULT hr=format(*out,d);
    if(FAILED(hr)){CoTaskMemFree(*out); *out=nullptr;}
    return hr;
}
static bool accepts(const AM_MEDIA_TYPE *m,Dimensions d) {
    if(!m || m->majortype!=MEDIATYPE_Video || m->subtype!=MEDIASUBTYPE_RGB24 ||
       m->formattype!=FORMAT_VideoInfo || !m->pbFormat || m->cbFormat<sizeof(VIDEOINFOHEADER)) return false;
    auto &b=((VIDEOINFOHEADER*)m->pbFormat)->bmiHeader;
    return b.biWidth==d.w && b.biHeight==d.h && b.biBitCount==24 && b.biCompression==BI_RGB;
}
#define METHOD HRESULT STDMETHODCALLTYPE
#define REFS \
    LONG refs=1; \
    ULONG STDMETHODCALLTYPE AddRef() override { return InterlockedIncrement(&refs); } \
    ULONG STDMETHODCALLTYPE Release() override { LONG n=InterlockedDecrement(&refs); if(!n) delete this; return n; }

template<class Base,class Item> struct Enumerator final : Base {
    REFS
    IPin *pin;
    Dimensions d;
    bool used;
    Enumerator(IPin *p,Dimensions dim,bool done=false):pin(p),d(dim),used(done){pin->AddRef();}
    ~Enumerator(){pin->Release();}
    METHOD QueryInterface(REFIID id,void **out) override {
        if(!out) return E_POINTER;
        *out=nullptr;
        if(id!=IID_IUnknown && id!=__uuidof(Base)) return E_NOINTERFACE;
        *out=this; AddRef(); return S_OK;
    }
    METHOD Next(ULONG count,Item **out,ULONG *got) override {
        if(got) *got=0;
        if(!count) return S_OK;
        if(!out || (!got && count>1)) return E_POINTER;
        if(used) return S_FALSE;
        if constexpr(std::is_same_v<Item,IPin>) { *out=pin; pin->AddRef(); }
        else { HRESULT hr=allocateType(out,d); if(FAILED(hr)) return hr; }
        used=true; if(got) *got=1; return count==1?S_OK:S_FALSE;
    }
    METHOD Skip(ULONG n) override {if(!n)return S_OK; bool old=used; used=true; return !old && n==1?S_OK:S_FALSE;}
    METHOD Reset() override {used=false; return S_OK;}
    METHOD Clone(Base **p) override {if(!p)return E_POINTER; *p=new Enumerator(pin,d,used); return S_OK;}
};

struct Camera final : IBaseFilter, IPin, IAMStreamConfig, IKsPropertySet {
    REFS
    FILTER_STATE state=State_Stopped;
    IFilterGraph *graph=nullptr;
    IReferenceClock *clock=nullptr;
    IPin *peer=nullptr;
    IMemInputPin *input=nullptr;
    IMemAllocator *allocator=nullptr;
    HANDLE halt=CreateEventW(nullptr,TRUE,FALSE,nullptr), worker=nullptr;
    REFERENCE_TIME start=0;
    wchar_t name[128]=L"PocketCam";
    Dimensions d;
    Camera(){
        InterlockedIncrement(&objects);
        // Keep the negotiated format stable for the graph's lifetime.
        Pipe source;
        if(source.open() && source.acquire()){
            if(source.frame->width==1920 && GetTickCount64()-source.frame->updated<2000)
                d={1920,1080,MAX_BYTES};
            source.unlock();
        }
    }
    ~Camera(){
        Stop(); Disconnect(); SetSyncSource(nullptr); CloseHandle(halt);
        InterlockedDecrement(&objects);
    }
    METHOD QueryInterface(REFIID id,void **out) override {
        if(!out) return E_POINTER;
        *out=nullptr;
        if(id==IID_IUnknown || id==IID_IBaseFilter || id==IID_IMediaFilter || id==IID_IPersist)
            *out=static_cast<IBaseFilter*>(this);
        else if(id==IID_IPin) *out=static_cast<IPin*>(this);
        else if(id==IID_IAMStreamConfig) *out=static_cast<IAMStreamConfig*>(this);
        else if(id==IID_IKsPropertySet) *out=static_cast<IKsPropertySet*>(this);
        else return E_NOINTERFACE;
        AddRef(); return S_OK;
    }
    METHOD GetClassID(CLSID *id) override {if(!id)return E_POINTER; *id=ID; return S_OK;}
    METHOD GetState(DWORD,FILTER_STATE *s) override {if(!s)return E_POINTER; *s=state; return S_OK;}
    METHOD SetSyncSource(IReferenceClock *c) override {
        if(c)c->AddRef(); if(clock)clock->Release(); clock=c; return S_OK;
    }
    METHOD GetSyncSource(IReferenceClock **c) override {
        if(!c)return E_POINTER; *c=clock; if(clock)clock->AddRef(); return S_OK;
    }
    METHOD EnumPins(IEnumPins **e) override {
        if(!e)return E_POINTER; *e=new Enumerator<IEnumPins,IPin>(this,d); return S_OK;
    }
    METHOD FindPin(LPCWSTR id,IPin **p) override {
        if(!p||!id)return E_POINTER; *p=nullptr;
        if(wcscmp(id,L"Capture"))return VFW_E_NOT_FOUND;
        *p=this; AddRef(); return S_OK;
    }
    METHOD QueryFilterInfo(FILTER_INFO *info) override {
        if(!info)return E_POINTER;
        lstrcpynW(info->achName,name,128); info->pGraph=graph;
        if(graph)graph->AddRef(); return S_OK;
    }
    METHOD JoinFilterGraph(IFilterGraph *g,LPCWSTR n) override {
        graph=g; if(n)lstrcpynW(name,n,128); return S_OK;
    }
    METHOD QueryVendorInfo(LPWSTR*) override {return E_NOTIMPL;}
    METHOD Connect(IPin *p,const AM_MEDIA_TYPE *type) override {
        if(!p)return E_POINTER;
        if(peer)return VFW_E_ALREADY_CONNECTED;
        if(state!=State_Stopped)return VFW_E_NOT_STOPPED;
        if(type && ((type->majortype!=GUID_NULL && type->majortype!=MEDIATYPE_Video) ||
                    (type->subtype!=GUID_NULL && type->subtype!=MEDIASUBTYPE_RGB24) ||
                    (type->pbFormat && !accepts(type,d))))return VFW_E_TYPE_NOT_ACCEPTED;
        AM_MEDIA_TYPE m;
        HRESULT hr=format(&m,d);
        if(FAILED(hr))return hr;
        hr=p->ReceiveConnection(this,&m);
        CoTaskMemFree(m.pbFormat);
        if(FAILED(hr))return hr;
        peer=p; peer->AddRef();
        hr=p->QueryInterface(IID_IMemInputPin,(void**)&input);
        if(SUCCEEDED(hr) && FAILED(input->GetAllocator(&allocator)))
            hr=CoCreateInstance(CLSID_MemoryAllocator,nullptr,CLSCTX_INPROC_SERVER,IID_IMemAllocator,(void**)&allocator);
        if(SUCCEEDED(hr)){
            ALLOCATOR_PROPERTIES req={},actual={};
            input->GetAllocatorRequirements(&req);
            if(req.cBuffers<2)req.cBuffers=2;
            if(req.cbBuffer<d.bytes)req.cbBuffer=d.bytes;
            if(req.cbAlign<1)req.cbAlign=1;
            hr=allocator->SetProperties(&req,&actual);
            if(SUCCEEDED(hr) && actual.cbBuffer<d.bytes)hr=E_FAIL;
            if(SUCCEEDED(hr))hr=input->NotifyAllocator(allocator,FALSE);
        }
        if(FAILED(hr)){p->Disconnect(); Disconnect();}
        return hr;
    }
    METHOD ReceiveConnection(IPin*,const AM_MEDIA_TYPE*) override {return VFW_E_INVALID_DIRECTION;}
    METHOD Disconnect() override {
        if(state!=State_Stopped)return VFW_E_NOT_STOPPED;
        if(!peer)return S_FALSE;
        if(input)input->Release(); input=nullptr;
        if(allocator)allocator->Release(); allocator=nullptr;
        peer->Release(); peer=nullptr; return S_OK;
    }
    METHOD ConnectedTo(IPin **p) override {
        if(!p)return E_POINTER; *p=peer; if(!peer)return VFW_E_NOT_CONNECTED;
        peer->AddRef(); return S_OK;
    }
    METHOD ConnectionMediaType(AM_MEDIA_TYPE *m) override {return peer?format(m,d):VFW_E_NOT_CONNECTED;}
    METHOD QueryPinInfo(PIN_INFO *i) override {
        if(!i)return E_POINTER;
        i->pFilter=this; AddRef(); i->dir=PINDIR_OUTPUT; wcscpy(i->achName,L"Capture"); return S_OK;
    }
    METHOD QueryDirection(PIN_DIRECTION *d) override {if(!d)return E_POINTER; *d=PINDIR_OUTPUT; return S_OK;}
    METHOD QueryId(LPWSTR *s) override {
        if(!s)return E_POINTER; *s=(LPWSTR)CoTaskMemAlloc(sizeof(L"Capture"));
        if(!*s)return E_OUTOFMEMORY; wcscpy(*s,L"Capture"); return S_OK;
    }
    METHOD QueryAccept(const AM_MEDIA_TYPE *m) override {return accepts(m,d)?S_OK:S_FALSE;}
    METHOD EnumMediaTypes(IEnumMediaTypes **e) override {
        if(!e)return E_POINTER; *e=new Enumerator<IEnumMediaTypes,AM_MEDIA_TYPE>(this,d); return S_OK;
    }
    METHOD QueryInternalConnections(IPin**,ULONG*) override {return E_NOTIMPL;}
    METHOD EndOfStream() override {return E_UNEXPECTED;}
    METHOD BeginFlush() override {return E_UNEXPECTED;}
    METHOD EndFlush() override {return E_UNEXPECTED;}
    METHOD NewSegment(REFERENCE_TIME,REFERENCE_TIME,double) override {return E_UNEXPECTED;}
    METHOD SetFormat(AM_MEDIA_TYPE *m) override {return !m||accepts(m,d)?S_OK:VFW_E_INVALIDMEDIATYPE;}
    METHOD GetFormat(AM_MEDIA_TYPE **m) override {return allocateType(m,d);}
    METHOD GetNumberOfCapabilities(int *n,int *size) override {
        if(!n||!size)return E_POINTER; *n=1; *size=sizeof(VIDEO_STREAM_CONFIG_CAPS); return S_OK;
    }
    METHOD GetStreamCaps(int i,AM_MEDIA_TYPE **m,BYTE *data) override {
        if(i)return S_FALSE; if(!data)return E_POINTER;
        auto &c=*(VIDEO_STREAM_CONFIG_CAPS*)data;
        c={}; c.guid=FORMAT_VideoInfo;
        c.InputSize=c.MinCroppingSize=c.MaxCroppingSize=c.MinOutputSize=c.MaxOutputSize={d.w,d.h};
        c.CropGranularityX=c.CropGranularityY=c.OutputGranularityX=c.OutputGranularityY=1;
        c.MinFrameInterval=c.MaxFrameInterval=tick;
        c.MinBitsPerSecond=c.MaxBitsPerSecond=d.bytes*8*30;
        return allocateType(m,d);
    }
    METHOD Set(REFGUID,DWORD,LPVOID,DWORD,LPVOID,DWORD) override {return E_NOTIMPL;}
    METHOD QuerySupported(REFGUID g,DWORD i,DWORD *s) override {
        if(g!=AMPROPSETID_Pin || i!=AMPROPERTY_PIN_CATEGORY)return E_NOTIMPL;
        if(s)*s=KSPROPERTY_SUPPORT_GET; return S_OK;
    }
    METHOD Get(REFGUID g,DWORD i,LPVOID,DWORD,LPVOID data,DWORD size,DWORD *returned) override {
        if(FAILED(QuerySupported(g,i,nullptr)))return E_NOTIMPL;
        if(returned)*returned=sizeof(GUID);
        if(data){if(size<sizeof(GUID))return E_UNEXPECTED; *(GUID*)data=PIN_CATEGORY_CAPTURE;}
        return S_OK;
    }
    static DWORD WINAPI pump(void *ctx){
        CoInitializeEx(nullptr,COINIT_MULTITHREADED);
        auto &c=*(Camera*)ctx;
        Pipe pipe;
        const auto d=c.d;
        // Use precise deadlines without changing system-wide timer resolution.
        LARGE_INTEGER freq,first;
        QueryPerformanceFrequency(&freq);
        QueryPerformanceCounter(&first);
        HANDLE timer=CreateWaitableTimerExW(nullptr,nullptr,0x2,TIMER_ALL_ACCESS);
        if(!timer)timer=CreateWaitableTimerW(nullptr,FALSE,nullptr);
        HANDLE waits[]={c.halt,timer};
        REFERENCE_TIME pts=0;
        if(c.clock){REFERENCE_TIME t; if(SUCCEEDED(c.clock->GetTime(&t)) && t>c.start)pts=t-c.start;}
        LONGLONG count=0;
        while(WaitForSingleObject(c.halt,0)==WAIT_TIMEOUT){
            IMediaSample *sample=nullptr;
            if(FAILED(c.allocator->GetBuffer(&sample,nullptr,nullptr,0)))break;
            BYTE *dst=nullptr;
            if(FAILED(sample->GetPointer(&dst)) || sample->GetSize()<d.bytes){sample->Release(); break;}
            bool copied=false;
            if(pipe.open() && pipe.acquire()){
                if(GetTickCount64()-pipe.frame->updated<2000){
                    int width=pipe.frame->width;
                    if(width==d.w){
                        memcpy(dst,pipe.frame->pixels,d.bytes);
                        copied=true;
                    }else if(width==W || width==1920){
                        // A source changed presets during an existing call.
                        for(int y=0;y<d.h;y++){
                            BYTE *line=pipe.frame->pixels+3*width*(y*width/d.w);
                            for(int x=0;x<d.w;x++)memcpy(dst+3*(y*d.w+x),line+3*(x*width/d.w),3);
                        }
                        copied=true;
                    }
                }
                pipe.unlock();
            }
            if(!copied)memset(dst,0,d.bytes);
            sample->SetActualDataLength(d.bytes);
            REFERENCE_TIME end=pts+tick;
            sample->SetTime(&pts,&end); sample->SetSyncPoint(TRUE);
            HRESULT hr=c.input->Receive(sample); sample->Release();
            if(hr!=S_OK)break;
            pts=end;
            LARGE_INTEGER now,due;
            QueryPerformanceCounter(&now);
            LONGLONG elapsed=(now.QuadPart-first.QuadPart)*10000000/freq.QuadPart;
            ++count;
            if(elapsed>count*tick+tick){
                auto missed=elapsed/tick-count;
                count+=missed;
                pts+=missed*tick;
            }
            due.QuadPart=elapsed-count*tick;
            if(due.QuadPart<0){
                if(timer && SetWaitableTimer(timer,&due,0,nullptr,nullptr,FALSE)){
                    if(WaitForMultipleObjects(2,waits,FALSE,INFINITE)!=WAIT_OBJECT_0+1)break;
                }else if(WaitForSingleObject(c.halt,(DWORD)(-due.QuadPart/10000))!=WAIT_TIMEOUT)break;
            }
        }
        if(timer)CloseHandle(timer);
        CoUninitialize(); return 0;
    }
    METHOD Stop() override {
        SetEvent(halt);
        if(worker) peer->BeginFlush();
        if(allocator)allocator->Decommit();
        if(worker){
            WaitForSingleObject(worker,INFINITE); CloseHandle(worker); worker=nullptr;
            peer->EndFlush();
        }
        state=State_Stopped; return S_OK;
    }
    METHOD Pause() override {
        if(worker)Stop();
        if(allocator){HRESULT hr=allocator->Commit(); if(FAILED(hr))return hr;}
        state=State_Paused; return VFW_S_CANT_CUE;
    }
    METHOD Run(REFERENCE_TIME t) override {
        if(state==State_Running)return S_OK;
        HRESULT hr=Pause(); if(FAILED(hr))return hr;
        start=t; ResetEvent(halt);
        if(peer){
            worker=CreateThread(nullptr,0,pump,this,0,nullptr);
            if(!worker)return E_FAIL;
        }
        state=State_Running; return S_OK;
    }
};

struct Factory final : IClassFactory {
    REFS
    Factory(){InterlockedIncrement(&objects);}
    ~Factory(){InterlockedDecrement(&objects);}
    METHOD QueryInterface(REFIID id,void **out) override {
        if(!out)return E_POINTER; *out=nullptr;
        if(id!=IID_IUnknown && id!=IID_IClassFactory)return E_NOINTERFACE;
        *out=this; AddRef(); return S_OK;
    }
    METHOD CreateInstance(IUnknown *outer,REFIID id,void **out) override {
        if(outer)return CLASS_E_NOAGGREGATION;
        auto c=new Camera; HRESULT hr=c->QueryInterface(id,out); c->Release(); return hr;
    }
    METHOD LockServer(BOOL lock) override {
        if(lock)InterlockedIncrement(&objects); else InterlockedDecrement(&objects); return S_OK;
    }
};
extern "C" __declspec(dllexport) METHOD DllGetClassObject(REFCLSID cls,REFIID id,void **out){
    if(cls!=ID)return CLASS_E_CLASSNOTAVAILABLE;
    auto f=new Factory; HRESULT hr=f->QueryInterface(id,out); f->Release(); return hr;
}
extern "C" __declspec(dllexport) METHOD DllCanUnloadNow(){return objects?S_FALSE:S_OK;}
