#pragma once
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <objbase.h>
#include <stdio.h>
constexpr int W=1280,H=720,BYTES=W*H*3;
constexpr wchar_t MAP[]=L"Local\\PocketCam.Frame4.2a69fbd7";
constexpr wchar_t LOCK[]=L"Local\\PocketCam.Lock4.2a69fbd7";
constexpr GUID ID={0x2a69fbd7,0x02c4,0x492f,{0xb6,0x61,0x49,0x86,0xdb,0x8a,0x67,0x75}};
#define PCID L"{2A69FBD7-02C4-492F-B661-4986DB8A6775}"
constexpr int MAX_BYTES=1920*1080*3;
struct Frame { ULONGLONG updated; DWORD width; BYTE pixels[MAX_BYTES]; };
struct Pipe {
    HANDLE mapping=nullptr,lock=nullptr;
    Frame* frame=nullptr;
    bool open(bool sender=false) {
        if(frame) return true;
        if(!lock) lock=CreateMutexW(nullptr,FALSE,LOCK);
        if(!lock) return false;
        DWORD access=sender?FILE_MAP_WRITE:FILE_MAP_READ;
        if(!mapping) mapping=sender?CreateFileMappingW(INVALID_HANDLE_VALUE,nullptr,PAGE_READWRITE,0,sizeof(Frame),MAP)
                                  :OpenFileMappingW(access,FALSE,MAP);
        if(mapping) frame=(Frame*)MapViewOfFile(mapping,access,0,0,sizeof(Frame));
        return frame!=nullptr;
    }
    bool acquire() {
        DWORD result=WaitForSingleObject(lock,30);
        return result==WAIT_OBJECT_0 || result==WAIT_ABANDONED;
    }
    void unlock(){ReleaseMutex(lock);}
    ~Pipe(){if(frame) UnmapViewOfFile(frame); if(mapping) CloseHandle(mapping); if(lock) CloseHandle(lock);}
};
