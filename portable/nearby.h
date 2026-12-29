#pragma once
#include <winsock2.h>
#include <ws2tcpip.h>
#include <iphlpapi.h>
#include <vector>

// Run on the window thread. Only broadcast a fresh search ID and comparison code.
// A reply supplies the session token, never a hostname, URL or arbitrary port.
struct Nearby {
    struct Network { ULONG base,mask; };
    std::vector<Network> networks;
    SOCKET fd=INVALID_SOCKET;
    char nonce[33]={},query[64]={};
    unsigned code=0;
    ULONGLONG deadline=0,nextSend=0;

    static bool local(ULONG ip){
        return (ip>>24)==10 || (ip>>20)==0xac1 || (ip>>16)==0xc0a8 || (ip>>16)==0xa9fe;
    }
    bool adapters(){
        networks.clear();
        ULONG bytes=16384;
        std::vector<BYTE> storage(bytes);
        auto list=(IP_ADAPTER_ADDRESSES*)storage.data();
        ULONG flags=GAA_FLAG_SKIP_ANYCAST|GAA_FLAG_SKIP_MULTICAST|GAA_FLAG_SKIP_DNS_SERVER;
        ULONG result=GetAdaptersAddresses(AF_INET,flags,nullptr,list,&bytes);
        if(result==ERROR_BUFFER_OVERFLOW){
            storage.resize(bytes);
            list=(IP_ADAPTER_ADDRESSES*)storage.data();
            result=GetAdaptersAddresses(AF_INET,flags,nullptr,list,&bytes);
        }
        if(result!=NO_ERROR)return false;
        for(auto adapter=list;adapter;adapter=adapter->Next){
            if(adapter->OperStatus!=IfOperStatusUp ||
               (adapter->IfType!=IF_TYPE_ETHERNET_CSMACD && adapter->IfType!=IF_TYPE_IEEE80211))continue;
            for(auto entry=adapter->FirstUnicastAddress;entry;entry=entry->Next){
                auto address=(sockaddr_in*)entry->Address.lpSockaddr;
                unsigned prefix=entry->OnLinkPrefixLength;
                if(!address || address->sin_family!=AF_INET || prefix<8 || prefix>30)continue;
                ULONG ip=ntohl(address->sin_addr.s_addr);
                ULONG mask=0xffffffffu<<(32-prefix);
                if(local(ip) && local(ip&mask) && local(ip|~mask))
                    networks.push_back({ip&mask,mask});
            }
        }
        return !networks.empty();
    }
    bool active()const{return fd!=INVALID_SOCKET;}
    void stop(){
        if(active())closesocket(fd);
        fd=INVALID_SOCKET;
    }
    bool begin(){
        stop();
        GUID id;
        if(!adapters() || FAILED(CoCreateGuid(&id)))return false;
        const BYTE *p=(BYTE*)&id;
        for(int i=0;i<16;i++)snprintf(nonce+2*i,3,"%02x",(unsigned)p[i]);
        code=id.Data1%10000;
        snprintf(query,sizeof(query),"POCKETCAM/5 FIND %s %04u",nonce,code);
        fd=socket(AF_INET,SOCK_DGRAM,IPPROTO_UDP);
        if(!active())return false;
        BOOL yes=TRUE;
        u_long mode=1;
        sockaddr_in source={};
        source.sin_family=AF_INET;
        if(setsockopt(fd,SOL_SOCKET,SO_BROADCAST,(char*)&yes,sizeof(yes)) ||
           ioctlsocket(fd,FIONBIO,&mode) || bind(fd,(sockaddr*)&source,sizeof(source))){
            stop(); return false;
        }
        deadline=GetTickCount64()+30000;
        nextSend=0;
        return true;
    }
    bool valid(ULONG ip)const{
        for(auto net:networks)
            if((ip&net.mask)==net.base && ip!=net.base && ip!=(net.base|~net.mask))return true;
        return false;
    }
    bool parseReply(const char *data,int length,const sockaddr_in &source,wchar_t (&link)[96])const{
        ULONG ip=ntohl(source.sin_addr.s_addr);
        constexpr char ok[]="POCKETCAM/5 OK ";
        constexpr int start=sizeof(ok)-1;
        if(source.sin_port!=htons(48085) || !valid(ip) || length!=start+32+1+10 ||
           memcmp(data,ok,start) || memcmp(data+start,nonce,32) || data[start+32]!=' ')return false;
        wchar_t token[11]={};
        for(int i=0;i<10;i++){
            char ch=data[start+33+i];
            if(!(ch>='0' && ch<='9') && !(ch>='a' && ch<='f'))return false;
            token[i]=ch;
        }
        swprintf(link,96,L"http://%u.%u.%u.%u:8080/%ls",unsigned(ip>>24),unsigned((ip>>16)&255),
                 unsigned((ip>>8)&255),unsigned(ip&255),token);
        return true;
    }
    enum Result {Waiting,Approved,Expired,Unavailable};
    Result poll(wchar_t (&link)[96]){
        auto now=GetTickCount64();
        if(now>=deadline)return Expired;
        if(now>=nextSend){
            nextSend=now+800;
            bool sent=false;
            for(auto net:networks){
                sockaddr_in target={};
                target.sin_family=AF_INET;
                target.sin_port=htons(48085);
                target.sin_addr.s_addr=htonl(net.base|~net.mask);
                int len=(int)strlen(query);
                if(sendto(fd,query,len,0,(sockaddr*)&target,sizeof(target))==len)sent=true;
            }
            if(!sent)return Unavailable;
        }
        for(int i=0;i<16;i++){
            char data[128];
            sockaddr_in source={};
            int size=sizeof(source);
            int n=recvfrom(fd,data,sizeof(data),0,(sockaddr*)&source,&size);
            if(n==SOCKET_ERROR)break;
            if(parseReply(data,n,source,link))return Approved;
        }
        return Waiting;
    }
};
