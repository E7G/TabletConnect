// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package android.net.nsd;

import java.net.InetAddress;
import java.util.*;

public final class NsdServiceInfo {
    private final String name;
    private final Map<String,byte[]> attrs;
    private final List<InetAddress> hosts;
    public NsdServiceInfo(String name,byte[] app,InetAddress... hosts){
        this.name=name;this.attrs=app==null?Map.of():Map.of("appDATA",app);this.hosts=List.of(hosts);
    }
    public String getServiceName(){return name;}
    public Map<String,byte[]> getAttributes(){return attrs;}
    public List<InetAddress> getHostAddresses(){return hosts;}
}
