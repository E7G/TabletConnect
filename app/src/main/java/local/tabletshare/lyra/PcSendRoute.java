// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.util.UUID;

/**
 * An opaque selector for one already verified peer session. Not an authentication
 * mechanism: MiExpress still verifies the full certificate for each transfer.
 * Never put a discovery address or certificate ID in the activity intent.
 */
public final class PcSendRoute {
    private final String token=UUID.randomUUID().toString();
    // Android may retain shortcut IDs after the service or process has exited.
    // Never publish a route token or resolve an old ID to a reconnected peer.
    public static final String SHORTCUT_PREFIX="mi-share:";
    private final String shortcut=SHORTCUT_PREFIX+UUID.randomUUID();
    public String shortcut(){return shortcut;}
    public boolean selectedBy(String id){return valid && shortcut.equals(id);}
    private final String binding;
    private final int type;
    private volatile boolean valid=true;

    public PcSendRoute(int type,String id,String full) {
        this(type,id,full,false);
    }
    public static PcSendRoute forHandheld(int type,String id,String full) {
        return new PcSendRoute(type,id,full,true);
    }
    private PcSendRoute(int type,String id,String full,boolean mobile) {
        if ((mobile ? (type!=1 && type!=2) : (type!=4 && type!=14 && type!=21)) || id==null || full==null ||
            !id.matches("[0-9A-F]{8}") || !full.matches("[0-9A-F]{64}") || !full.startsWith(id))
            throw new IllegalArgumentException("Invalid computer binding");
        this.type=type;
        this.binding=full;
    }
    public String token(){return token;}
    public void revoke(){valid=false;}
    public boolean live(){return valid;}
    public boolean matches(String requested,int candidateType,String full) {
        return valid && token.equals(requested) && type==candidateType && binding.equals(full);
    }
}
