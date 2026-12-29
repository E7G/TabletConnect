// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package android.net.nsd;

public abstract class NsdManager {
    public static final int PROTOCOL_DNS_SD=1;
    public interface DiscoveryListener {
        void onDiscoveryStarted(String type);
        void onDiscoveryStopped(String type);
        void onStartDiscoveryFailed(String type,int code);
        void onStopDiscoveryFailed(String type,int code);
        void onServiceFound(NsdServiceInfo info);
        void onServiceLost(NsdServiceInfo info);
    }
    public interface ResolveListener {
        void onResolveFailed(NsdServiceInfo info,int code);
        void onServiceResolved(NsdServiceInfo info);
        default void onResolutionStopped(NsdServiceInfo info){}
        default void onStopResolutionFailed(NsdServiceInfo info,int code){}
    }
    public abstract void discoverServices(String type,int protocol,DiscoveryListener listener);
    public abstract void stopServiceDiscovery(DiscoveryListener listener);
    public abstract void resolveService(NsdServiceInfo info,ResolveListener listener);
    public abstract void stopServiceResolution(ResolveListener listener);
}
