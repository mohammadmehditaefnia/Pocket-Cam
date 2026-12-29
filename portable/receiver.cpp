#include <initializer_list>
#include "common.h"
#include "nearby.h"
#include <shlobj.h>
#include <shlwapi.h>
#include <winhttp.h>
#include <gdiplus.h>
#include <dshow.h>
#include <wchar.h>
#include <string.h>
using namespace Gdiplus;

static Pipe pipeOut;
static HWND window,edit,button,findPhones;
static Nearby nearby;
static bool socketsReady;
static wchar_t pairing[128];
static HFONT font,title;
static HANDLE cancel,thread;
static wchar_t host[32],path[32];
static const wchar_t *message=L"Start the phone camera, then choose Find phones or paste a link.";
static bool registered, cleanPreview;
static constexpr UINT STATUS=WM_APP+1,DONE=WM_APP+2;
static constexpr wchar_t cls[]=L"Software\\Classes\\CLSID\\" PCID;
static constexpr wchar_t server[]=L"Software\\Classes\\CLSID\\" PCID L"\\InprocServer32";
static constexpr wchar_t instance[]=L"Software\\Classes\\CLSID\\{860BB310-5D01-11D0-BD3B-00A0C911CE86}\\Instance\\" PCID;

static bool setKey(REGSAM view,LPCWSTR key,LPCWSTR property,LPCWSTR value){
    HKEY k;
    if(RegCreateKeyExW(HKEY_CURRENT_USER,key,0,nullptr,0,KEY_SET_VALUE|view,nullptr,&k,nullptr))return false;
    LONG result=RegSetValueExW(k,property,0,REG_SZ,(const BYTE*)value,(lstrlenW(value)+1)*sizeof(wchar_t));
    RegCloseKey(k); return result==ERROR_SUCCESS;
}
static constexpr wchar_t category[]=L"Software\\Classes\\CLSID\\{860BB310-5D01-11D0-BD3B-00A0C911CE86}";
static constexpr wchar_t instances[]=L"Software\\Classes\\CLSID\\{860BB310-5D01-11D0-BD3B-00A0C911CE86}\\Instance";

static bool cameraVisible(){
    ICreateDevEnum *dev=nullptr;
    if(FAILED(CoCreateInstance(CLSID_SystemDeviceEnum,nullptr,CLSCTX_INPROC_SERVER,IID_PPV_ARGS(&dev))))return false;
    IEnumMoniker *list=nullptr;
    bool found=false;
    if(dev->CreateClassEnumerator(CLSID_VideoInputDeviceCategory,&list,0)==S_OK){
        IMoniker *item;
        while(!found && list->Next(1,&item,nullptr)==S_OK){
            IPropertyBag *bag=nullptr;
            if(SUCCEEDED(item->BindToStorage(nullptr,nullptr,IID_PPV_ARGS(&bag)))){
                VARIANT v={};
                if(SUCCEEDED(bag->Read(L"CLSID",&v,nullptr)) && v.vt==VT_BSTR)
                    found=!_wcsicmp(v.bstrVal,PCID);
                VariantClear(&v); bag->Release();
            }
            item->Release();
        }
        list->Release();
    }
    dev->Release();
    return found;
}

struct Module {
    REGSAM view;
    wchar_t file[MAX_PATH]={};
    bool createdCategory=false,createdInstances=false;
    bool missing(LPCWSTR key){
        HKEY k;
        LONG err=RegOpenKeyExW(HKEY_CURRENT_USER,key,0,KEY_READ|view,&k);
        if(!err)RegCloseKey(k);
        return err==ERROR_FILE_NOT_FOUND;
    }
    void clear(){
        for(auto key:{instance,server,cls})RegDeleteKeyExW(HKEY_CURRENT_USER,key,view,0);
        if(createdInstances)RegDeleteKeyExW(HKEY_CURRENT_USER,instances,view,0);
        if(createdCategory)RegDeleteKeyExW(HKEY_CURRENT_USER,category,view,0);
        if(*file)DeleteFileW(file);
    }
    bool install(int id,LPCWSTR directory){
        clear();
        createdCategory=missing(category);
        createdInstances=missing(instances);
        if(!GetTempFileNameW(directory,L"Cam",0,file))return false;
        wchar_t dll[MAX_PATH];
        lstrcpyW(dll,file);
        lstrcpyW(dll+lstrlenW(dll)-3,L"dll");
        if(!MoveFileW(file,dll)){DeleteFileW(file);return false;}
        lstrcpyW(file,dll);
        auto resource=FindResourceW(nullptr,MAKEINTRESOURCEW(id),RT_RCDATA);
        DWORD len=SizeofResource(nullptr,resource),written=0;
        auto data=LockResource(LoadResource(nullptr,resource));
        HANDLE h=CreateFileW(file,GENERIC_WRITE,0,nullptr,TRUNCATE_EXISTING,FILE_ATTRIBUTE_NORMAL,nullptr);
        if(h==INVALID_HANDLE_VALUE)return false;
        BOOL ok=data && len && WriteFile(h,data,len,&written,nullptr);
        CloseHandle(h);
        return ok && written==len && setKey(view,cls,nullptr,L"PocketCam") &&
            setKey(view,server,nullptr,file) && setKey(view,server,L"ThreadingModel",L"Both") &&
            setKey(view,instance,L"CLSID",PCID) && setKey(view,instance,L"FriendlyName",L"PocketCam");
    }
};
static Module modules[]={{KEY_WOW64_64KEY},{KEY_WOW64_32KEY}};
static void cleanup(){ for(auto &m:modules)m.clear(); }
static bool setup(){
    wchar_t dir[MAX_PATH];
    if(FAILED(SHGetFolderPathW(nullptr,CSIDL_LOCAL_APPDATA,nullptr,0,dir)) ||
       !PathAppendW(dir,L"PocketCam") || lstrlenW(dir)>MAX_PATH-16)return false;
    if(!CreateDirectoryW(dir,nullptr) && GetLastError()!=ERROR_ALREADY_EXISTS)return false;
    if(!modules[1].install(102,dir)||!modules[0].install(101,dir)){cleanup();return false;}
    return cameraVisible();
}

static bool parse(){
    wchar_t text[256],s[256];
    GetWindowTextW(edit,text,256);
    int n=0;
    for(auto p=text;*p;p++)if(*p>L' ')s[n++]=*p;
    s[n]=0;
    wchar_t *p=s;
    if(!_wcsnicmp(p,L"http://",7))p+=7;
    int a[4]={};
    for(int i=0;i<4;i++){
        int count=0;
        while(*p>=L'0' && *p<=L'9'){
            if(++count>3)return false;
            a[i]=a[i]*10+*p++-L'0';
        }
        if(!count || a[i]>255 || (i<3 && *p++!=L'.'))return false;
    }
    if(!(a[0]==10 || (a[0]==192 && a[1]==168) ||
         (a[0]==172 && a[1]>=16 && a[1]<=31) || (a[0]==169 && a[1]==254)))return false;
    if(wcsncmp(p,L":8080/",6))return false;
    p+=6;
    if(wcsspn(p,L"0123456789abcdef")!=10 || (p[10] && wcscmp(p+10,L"/video") && wcscmp(p+10,L"/")))return false;
    p[10]=0;
    swprintf(host,32,L"%d.%d.%d.%d",a[0],a[1],a[2],a[3]);
    swprintf(path,32,L"/%ls/video",p); return true;
}

struct Http {
    HINTERNET h;
    operator HINTERNET() const {return h;}
    ~Http(){if(h) WinHttpCloseHandle(h);}
};
static bool stopped(){return WaitForSingleObject(cancel,0)==WAIT_OBJECT_0;}
struct Reader {
    HINTERNET req;
    BYTE buffer[16384];
    DWORD pos=0,have=0;
    bool read(BYTE *dst,DWORD size){
        while(size){
            if(pos==have){
                pos=0;
                if(stopped() || !WinHttpReadData(req,buffer,sizeof(buffer),&have)||!have)return false;
            }
            DWORD n=size<have-pos?size:have-pos;
            memcpy(dst,buffer+pos,n); pos+=n; dst+=n; size-=n;
        }
        return true;
    }
    bool line(char *s){
        for(int i=0;i<255;i++){
            if(!read((BYTE*)s+i,1))return false;
            if(s[i]=='\n' && i && s[i-1]=='\r'){s[i-1]=0;return true;}
        }
        return false;
    }
};
static void status(LPCWSTR s){PostMessageW(window,STATUS,0,(LPARAM)s);}
#include "video.h"
static bool session(BYTE *jpeg,bool &compat){
    Video video;
    Http client{WinHttpOpen(L"PocketCam/4",WINHTTP_ACCESS_TYPE_NO_PROXY,nullptr,nullptr,0)};
    if(!client)return true;
    WinHttpSetTimeouts(client,3000,3000,3000,3500);
    Http conn{WinHttpConnect(client,host,8080,0)};
    if(!conn)return true;
    Http req{WinHttpOpenRequest(conn,L"GET",path,nullptr,nullptr,nullptr,0)};
    DWORD disable=WINHTTP_DISABLE_REDIRECTS|WINHTTP_DISABLE_COOKIES;
    if(!req || !WinHttpSetOption(req,WINHTTP_OPTION_DISABLE_FEATURE,&disable,sizeof(disable)) ||
       !WinHttpSendRequest(req,compat?nullptr:L"X-PocketCam: avc\r\n",compat?0:-1L,nullptr,0,0,0) || !WinHttpReceiveResponse(req,nullptr))return true;
    DWORD code=0,len=sizeof(code);
    WinHttpQueryHeaders(req,WINHTTP_QUERY_STATUS_CODE|WINHTTP_QUERY_FLAG_NUMBER,nullptr,&code,&len,nullptr);
    if(code!=200){
        status(code==503?L"Camera busy. Close other viewers and try again.":L"Check the current link on your phone.");
        return false;
    }
    wchar_t header[16]={}; len=sizeof(header);
    WinHttpQueryHeaders(req,WINHTTP_QUERY_CUSTOM,L"X-Rotation",header,&len,nullptr);
    int angle=_wtoi(header);
    if(angle!=90 && angle!=180 && angle!=270)angle=0;
    wchar_t kind[128]={};
    len=sizeof(kind);
    WinHttpQueryHeaders(req,WINHTTP_QUERY_CONTENT_TYPE,nullptr,kind,&len,nullptr);
    bool avc=!wcscmp(kind,L"application/x-pocketcam-avc");
    if(avc && !video.start()){compat=true;return true;}
    Reader r{req,{}};
    char line[256];
    bool first=true;
    int bad=0,frames=0;
    auto since=GetTickCount64();
    while(!stopped()){
        DWORD size=0;
        if(avc){
            BYTE header[4];
            if(!r.read(header,4))return true;
            for(BYTE b:header)size=(size<<8)|b;
        }else{
            if(!r.line(line)||strcmp(line,"--frame"))return true;
            for(int i=0;;i++){
                if(i>10 || !r.line(line))return true;
                if(!*line)break;
                if(!_strnicmp(line,"Content-Length: ",16))size=strtoul(line+16,nullptr,10);
            }
        }
        if(!size||size>8000000 || !r.read(jpeg,size))return true;
        if(!avc && (!r.line(line)||*line))return true;
        if(!(avc?video.decodeAvc(jpeg,size,angle):video.decodeJpeg(jpeg,size,angle))){
            if(++bad>45){compat=true;return true;}
            continue;
        }
        bad=0;
        if(first){
            first=false;
            status(registered?L"Live   /   Choose PocketCam in Discord":L"Live preview   /   Camera not listed by Windows");
        }
        auto now=GetTickCount64();
        frames++;
        if(now-since>=1000){
            PostMessageW(window,STATS,MAKEWPARAM(video.sourceWidth,video.sourceHeight),
                MAKELPARAM((frames*1000+(now-since)/2)/(now-since),avc));
            since=now; frames=0;
        }
    }
    return false;
}
static DWORD WINAPI receive(void*){
    CoInitializeEx(nullptr,COINIT_MULTITHREADED);
    {
        bool compat=false;
        BYTE *jpeg=new BYTE[8000000];
        while(!stopped() && session(jpeg,compat)){
            status(L"Reconnecting... Check the phone link and Wi-Fi.");
            if(WaitForSingleObject(cancel,1500)!=WAIT_TIMEOUT)break;
        }
        delete[] jpeg;
    }
    CoUninitialize(); PostMessageW(window,DONE,0,0); return 0;
}
static void endSearch(LPCWSTR text){
    KillTimer(window,2);
    nearby.stop();
    SetWindowTextW(findPhones,L"Find phones");
    EnableWindow(edit,TRUE);
    EnableWindow(button,TRUE);
    message=text;
    InvalidateRect(window,nullptr,FALSE);
}
static void search(){
    if(thread)return;
    if(nearby.active()){endSearch(L"Search canceled.");return;}
    if(!socketsReady || !nearby.begin()){
        endSearch(L"Search unavailable. Connect using the phone link.");
        return;
    }
    SetWindowTextW(findPhones,L"Cancel");
    EnableWindow(edit,FALSE);
    EnableWindow(button,FALSE);
    message=L"On your phone, tap Allow if the code matches.";
    swprintf(pairing,128,L"%04u",nearby.code);
    SetTimer(window,2,100,nullptr);
    InvalidateRect(window,nullptr,FALSE);
}
static void toggle(){
    if(thread){
        SetEvent(cancel); EnableWindow(button,FALSE); message=L"Disconnecting...";
    } else if(!parse())message=L"Enter the full local Wi-Fi link, including the code.";
    else {
        ResetEvent(cancel);
        thread=CreateThread(nullptr,0,receive,nullptr,0,nullptr);
        if(thread){
            EnableWindow(findPhones,FALSE); SetWindowTextW(button,L"Disconnect"); EnableWindow(edit,FALSE); message=L"Connecting...";
        } else message=L"Could not start the receiver.";
    }
    InvalidateRect(window,nullptr,FALSE);
}
static RECT videoArea(){return cleanPreview?RECT{0,0,PW,PH}:RECT{24,68,24+PW,68+PH};}
static void paint(HWND hwnd){
    PAINTSTRUCT ps;
    HDC dc=BeginPaint(hwnd,&ps);
    auto fill=[&](RECT r,COLORREF color){
        HBRUSH b=CreateSolidBrush(color); FillRect(dc,&r,b); DeleteObject(b);
    };
    auto label=[&](int x,int y,LPCWSTR s,COLORREF ink,HFONT f){
        SelectObject(dc,f); SetTextColor(dc,ink); SetBkMode(dc,TRANSPARENT);
        TextOutW(dc,x,y,s,lstrlenW(s));
    };
    constexpr auto mint=RGB(124,239,210);
    RECT preview=videoArea();
    bool onlyVideo=ps.rcPaint.top>=preview.top && ps.rcPaint.bottom<=preview.bottom;
    if(!cleanPreview && !onlyVideo){
        fill({0,0,688,68},RGB(13,22,42));
        fill({0,68,24,428},RGB(13,22,42));
        fill({664,68,688,428},RGB(13,22,42));
        fill({0,428,688,592},RGB(13,22,42));
        label(22,14,L"PocketCam",RGB(246,250,255),title);
        SetTextAlign(dc,TA_RIGHT);
        label(664,25,stats,mint,font);
        SetTextAlign(dc,TA_LEFT);
        label(24,444,message,mint,font);
        label(24,548,L"Double-click video for a clean preview.    F1   /   Licenses",RGB(187,203,222),font);
    }
    bool shown=false;
    if(thread && !stopped()){
        static BYTE image[PW*PH*4];
        AcquireSRWLockShared(&previewLock);
        if(shownAt && GetTickCount64()-shownAt<1800){
            memcpy(image,previewPixels,sizeof(image));
            shown=true;
        }
        ReleaseSRWLockShared(&previewLock);
        if(shown){
            BITMAPINFO info={};
            info.bmiHeader={sizeof(BITMAPINFOHEADER),PW,-PH,1,32,BI_RGB,sizeof(image)};
            SetDIBitsToDevice(dc,preview.left,preview.top,PW,PH,0,0,0,PH,image,&info,DIB_RGB_COLORS);
        }
    }
    if(!shown){
        fill(preview,RGB(6,12,24));
        if(nearby.active()){
            SetTextAlign(dc,TA_CENTER);
            label(344,165,L"SEARCHING ON LOCAL WI-FI",mint,font);
            label(344,212,pairing,RGB(246,250,255),title);
            label(344,275,L"Keep PocketCam open on your phone",RGB(187,203,222),font);
            SetTextAlign(dc,TA_LEFT);
        }else if(!cleanPreview)label(282,228,L"Camera preview",RGB(160,181,206),font);
    }
    EndPaint(hwnd,&ps);
}
static LRESULT CALLBACK proc(HWND h,UINT msg,WPARAM wp,LPARAM lp){
    switch(msg){
        case WM_COMMAND:
            if(LOWORD(wp)==1 && !nearby.active())toggle();
            if(LOWORD(wp)==3)search();
            return 0;
        case WM_PAINT:paint(h);return 0;
        case WM_LBUTTONDBLCLK:
            if(cleanPreview || (HIWORD(lp)>=68 && HIWORD(lp)<428 && thread)){
                cleanPreview=!cleanPreview;
                ShowWindow(edit,cleanPreview?SW_HIDE:SW_SHOW);
                ShowWindow(button,cleanPreview?SW_HIDE:SW_SHOW);
                ShowWindow(findPhones,cleanPreview?SW_HIDE:SW_SHOW);
                RECT r={0,0,cleanPreview?PW:688,cleanPreview?PH:592};
                AdjustWindowRect(&r,GetWindowLongW(h,GWL_STYLE),FALSE);
                SetWindowPos(h,nullptr,0,0,r.right-r.left,r.bottom-r.top,SWP_NOMOVE|SWP_NOZORDER);
                InvalidateRect(h,nullptr,FALSE);
            }
            return 0;
        case STATS:
            swprintf(stats,64,L"%ls    /    %u × %u    /    %u fps",HIWORD(lp)?L"H.264":L"JPEG",LOWORD(wp),HIWORD(wp),LOWORD(lp));
            if(!cleanPreview){RECT r={200,0,688,68};InvalidateRect(h,&r,FALSE);}
            return 0;
        case FRAME_READY: InterlockedExchange(&pendingPaint,0); [[fallthrough]];
        case WM_TIMER:
            if(msg==WM_TIMER && wp==2 && nearby.active()){
                wchar_t link[96];
                switch(nearby.poll(link)){
                    case Nearby::Approved:
                        endSearch(L"Phone approved");
                        SetWindowTextW(edit,link);
                        toggle();
                        break;
                    case Nearby::Expired:endSearch(L"No approval yet. Retry on the same Wi-Fi or paste the phone link.");break;
                    case Nearby::Unavailable:endSearch(L"Search unavailable. Enter the phone link instead.");break;
                    default:break;
                }
                return 0;
            }
            if(thread){RECT r=videoArea();InvalidateRect(h,&r,FALSE);}return 0;
        case STATUS:message=(LPCWSTR)lp;InvalidateRect(h,nullptr,FALSE);return 0;
        case DONE:
            if(cleanPreview)SendMessageW(h,WM_LBUTTONDBLCLK,0,0);
            CloseHandle(thread); thread=nullptr; shownAt=0; wcscpy(stats,L"READY");
            if(pipeOut.acquire()){pipeOut.frame->updated=0;pipeOut.unlock();}
            if(stopped())message=L"Disconnected";
            EnableWindow(findPhones,TRUE);EnableWindow(edit,TRUE);EnableWindow(button,TRUE);SetWindowTextW(button,L"Connect");
            InvalidateRect(h,nullptr,FALSE);return 0;
        case WM_ENDSESSION:if(wp)cleanup();return 0;
        case WM_DESTROY:PostQuitMessage(0);return 0;
    }
    return DefWindowProcW(h,msg,wp,lp);
}
int WINAPI wWinMain(HINSTANCE inst,HINSTANCE,LPWSTR args,int show){
    HANDLE singleton=CreateMutexW(nullptr,FALSE,L"Local\\PocketCam.App.2a69fbd7");
    if(!singleton||GetLastError()==ERROR_ALREADY_EXISTS){
        MessageBoxW(nullptr,L"PocketCam is already running.",L"PocketCam",MB_OK);return 0;
    }
    GdiplusStartupInput config;
    ULONG_PTR token;
    if(GdiplusStartup(&token,&config,nullptr)!=Ok || !pipeOut.open(true)){
        MessageBoxW(nullptr,L"Could not open video output.",L"PocketCam",MB_OK);return 1;
    }
    cancel=CreateEventW(nullptr,TRUE,FALSE,nullptr);
    WNDCLASSW wc={};
    wc.style=CS_DBLCLKS;wc.hInstance=inst;wc.lpfnWndProc=proc;wc.lpszClassName=L"PocketCamReceiver";
    wc.hCursor=LoadCursor(nullptr,IDC_ARROW);wc.hIcon=LoadIcon(nullptr,IDI_APPLICATION);
    RegisterClassW(&wc);
    DWORD style=WS_CAPTION|WS_SYSMENU|WS_MINIMIZEBOX|WS_CLIPCHILDREN;
    RECT rect={0,0,688,592};AdjustWindowRect(&rect,style,FALSE);
    window=CreateWindowW(wc.lpszClassName,L"PocketCam Portable 5",style,CW_USEDEFAULT,CW_USEDEFAULT,
            rect.right-rect.left,rect.bottom-rect.top,nullptr,nullptr,inst,nullptr);
    if(!window)return 1;
    font=CreateFontW(-17,0,0,0,400,0,0,0,DEFAULT_CHARSET,0,0,0,0,L"Segoe UI");
    title=CreateFontW(-31,0,0,0,700,0,0,0,DEFAULT_CHARSET,0,0,0,0,L"Segoe UI");
    WSADATA ws;
    socketsReady=WSAStartup(MAKEWORD(2,2),&ws)==0;
    findPhones=CreateWindowW(L"BUTTON",L"Find phones",WS_CHILD|WS_VISIBLE|WS_TABSTOP,
                          24,486,140,40,window,(HMENU)3,inst,nullptr);
    SendMessageW(findPhones,WM_SETFONT,(WPARAM)font,TRUE);
    edit=CreateWindowExW(WS_EX_CLIENTEDGE,L"EDIT",L"",WS_CHILD|WS_VISIBLE|WS_TABSTOP|ES_AUTOHSCROLL,
                          176,489,336,34,window,(HMENU)2,inst,nullptr);
    button=CreateWindowW(L"BUTTON",L"Connect",WS_CHILD|WS_VISIBLE|WS_TABSTOP,
                          524,486,140,40,window,(HMENU)1,inst,nullptr);
    SendMessageW(edit,WM_SETFONT,(WPARAM)font,TRUE);
    SendMessageW(button,WM_SETFONT,(WPARAM)font,TRUE);
    SendMessageW(edit,EM_SETLIMITTEXT,220,0);
    CoInitializeEx(nullptr,COINIT_APARTMENTTHREADED);
    registered=setup();
    if(!registered)message=L"Camera registration failed. Preview is available.";
    SetTimer(window,1,500,nullptr);ShowWindow(window,show);SetFocus(edit);
    if(*args){SetWindowTextW(edit,args);toggle();}
    MSG m;
    while(GetMessageW(&m,nullptr,0,0)>0){
        if(m.message==WM_KEYDOWN && m.wParam==VK_F1){
            auto r=FindResourceW(nullptr,MAKEINTRESOURCEW(103),RT_RCDATA);
            DWORD n=SizeofResource(nullptr,r);
            const char *text=(const char*)LockResource(LoadResource(nullptr,r));
            if(n && text){
                auto buffer=new char[n+1]();
                memcpy(buffer,text,n);
                MessageBoxA(window,buffer,"OpenH264 and libyuv licenses",MB_OK);
                delete[] buffer;
            }
            continue;
        }
        if(m.message==WM_KEYDOWN && m.wParam==VK_ESCAPE && nearby.active()){search();continue;}
        if(m.message==WM_KEYDOWN && m.wParam==VK_RETURN){
            if(GetFocus()==findPhones)search();
            else if(IsWindowEnabled(button))toggle();
            continue;
        }
        if(!IsDialogMessageW(window,&m)){TranslateMessage(&m);DispatchMessageW(&m);}
    }
    SetEvent(cancel);
    nearby.stop();
    cleanup();
    if(thread){WaitForSingleObject(thread,INFINITE);CloseHandle(thread);}
    if(socketsReady)WSACleanup();
    CoUninitialize();GdiplusShutdown(token);CloseHandle(cancel);CloseHandle(singleton);return 0;
}
