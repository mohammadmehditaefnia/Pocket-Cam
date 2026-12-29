package local.pocketcam;

import java.net.Inet4Address;
import java.net.InetAddress;

/** A single on-link IPv4 network. Never accept remote, multicast or broadcast peers. */
final class LocalSubnet {
    final InetAddress address;
    private final int network,mask;
    private static int number(InetAddress addr){
        int value=0;
        for(byte b:addr.getAddress())value=(value<<8)|(b&255);
        return value;
    }
    LocalSubnet(InetAddress address,int prefix){
        if(!(address instanceof Inet4Address) || prefix<1 || prefix>30)
            throw new IllegalArgumentException("Invalid Wi-Fi subnet");
        this.address=address;
        mask=-1<<(32-prefix);
        network=number(address)&mask;
    }
    boolean contains(InetAddress peer){
        if(!(peer instanceof Inet4Address) || peer.isMulticastAddress() || peer.isAnyLocalAddress())return false;
        if(address.isSiteLocalAddress() && !peer.isSiteLocalAddress())return false;
        if(address.isLinkLocalAddress() && !peer.isLinkLocalAddress())return false;
        int ip=number(peer);
        return (ip&mask)==network && ip!=network && ip!=(network|~mask);
    }
}
