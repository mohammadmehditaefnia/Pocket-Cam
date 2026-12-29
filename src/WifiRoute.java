package local.pocketcam;

import android.content.Context;
import android.net.*;
import java.io.IOException;
import java.net.*;

@SuppressWarnings("deprecation")
final class WifiRoute implements AutoCloseable {
    private final ConnectivityManager manager;
    final Network network;
    final LocalSubnet lan;
    final int prefix;
    private static WifiRoute owner;
    private boolean watching;

    private WifiRoute(ConnectivityManager cm, Network net, LinkAddress address){
        manager=cm;
        network=net;
        prefix=address.getPrefixLength();
        lan=new LocalSubnet(address.getAddress(),prefix);
    }

    private static boolean physical(NetworkCapabilities c){
        return c!=null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN);
    }

    static synchronized WifiRoute open(Context context,Runnable lost)throws IOException{
        ConnectivityManager cm=context.getSystemService(ConnectivityManager.class);
        boolean found=false;
        for(Network net:cm.getAllNetworks()){
            if(!physical(cm.getNetworkCapabilities(net)))continue;
            LinkProperties props=cm.getLinkProperties(net);
            if(props==null)continue;
            for(LinkAddress link:props.getLinkAddresses()){
                InetAddress ip=link.getAddress();
                if(!(ip instanceof Inet4Address) || (!ip.isSiteLocalAddress() && !ip.isLinkLocalAddress())
                        || link.getPrefixLength()<1 || link.getPrefixLength()>30)continue;
                found=true;
                WifiRoute route=new WifiRoute(cm,net,link);
                // Android has no Network.bindSocket(ServerSocket). Scope new sockets to
                // PocketCam's process for the sharing session only. The HTTP listener
                // also binds the exact LAN address and checks clients before reading.
                if(!cm.bindProcessToNetwork(net))continue;
                owner=route;
                try{
                    route.watch(lost);
                    if(!physical(cm.getNetworkCapabilities(net)))throw new IOException("Wi-Fi disconnected");
                    return route;
                }catch(IOException|RuntimeException e){route.close();throw e;}
            }
        }
        throw new IOException(found?"Allow local network access in your VPN":"Connect to Wi-Fi and allow LAN access");
    }

    private ConnectivityManager.NetworkCallback changes;
    private void watch(Runnable lost){
        changes=new ConnectivityManager.NetworkCallback(){
            public void onLost(Network n){if(network.equals(n))lost.run();}
            public void onLinkPropertiesChanged(Network n,LinkProperties links){
                if(!network.equals(n))return;
                for(LinkAddress link:links.getLinkAddresses())
                    if(lan.address.equals(link.getAddress()) && link.getPrefixLength()==prefix)return;
                lost.run();
            }
        };
        NetworkRequest request=new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build();
        manager.registerNetworkCallback(request,changes);
        watching=true;
    }

    public void close(){
        if(watching){
            watching=false;
            try{manager.unregisterNetworkCallback(changes);}catch(RuntimeException ignored){}
        }
        synchronized(WifiRoute.class){
            if(owner==this){
                owner=null;
                manager.bindProcessToNetwork(null);
            }
        }
    }
}
