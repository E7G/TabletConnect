// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

/**
 * Receive-only permission for one verified phone, PC or tablet connection. All callers must
 * also hold the corresponding live LyraChannel. Never persist a grant or data.
 * The link thread only offers items. The service consumes at most the latest
 * item after checking foreground notification visibility and screen state.
 */
public final class PcTextWindow {
    /** Consent for a certified identity never restores a route or a queued value. */
    public static boolean permits(boolean auto, String id, int type, String full,
                                  String device, String paused, String consent) {
        if (!auto || !ContinuityText.supportsPeer(type) || id==null || full==null ||
            !id.matches("[0-9A-F]{8}") || !full.startsWith(id) || !full.matches("[0-9A-F]{64}")) return false;
        String binding=type+":"+full;
        return binding.equals(device) && !binding.equals(paused) && binding.equals(consent);
    }

    /** Separate sequence spaces, one system clipboard. Never write an older source last. */
    public static final class Latest {
        private PcTextWindow owner;
        // Order at the entry to MessageCenter, before either peer's worker
        // can stall on other topics or checks. Times alone can tie within 1 ms.
        private long issued, accepted, lastArrival=-1;
        public synchronized long begin(){ return ++issued; }
        // Single-threaded callers only. Link workers must carry their entry order.
        boolean offer(PcTextWindow window, byte[] frame, long now) {
            return offer(window,frame,now,begin());
        }
        public synchronized boolean offer(PcTextWindow window, byte[] frame, long now, long order) {
            // Remember the high water mark even after take(): an older
            // callback must neither invalidate nor requeue a completed copy.
            if(order<=accepted || order>issued || now<lastArrival || now<window.start)return false;
            if (!window.offer(frame,now)) return false;
            accepted=order;
            lastArrival=now;
            if (owner!=null && owner!=window) owner.discard();
            owner=window;
            return true;
        }
        public synchronized ContinuityText.Item take(PcTextWindow window,long now) {
            if (owner!=window) return null;
            owner=null;
            return window.take(now);
        }
        public synchronized void clear() {
            accepted=++issued; // also retire frames still being handled by a peer thread
            if(owner!=null)owner.discard();
            owner=null;
        }
    }
    /** A fresh source event only. Never store text or deliver old callbacks to a new session. */
    public static final class Outgoing {
        private long last;
        private boolean closed;
        public Outgoing(long since){last=since;}
        public boolean accept(long stamp,long now,String value){
            if(closed||stamp<=last||stamp>now||now-stamp>=MAX_PENDING_MS)return false;
            last=stamp;
            return ContinuityText.canShare(value)&&!value.isBlank();
        }
        public void close(){closed=true;}
    }
    /** Main thread only. If an app copies freshly received text back without
     * its remote marker, suppress automatic echo, not an explicit user share. */
    public static final class Echo {
        public static final long LIMIT_MS=1500;
        private byte[] digest;
        private long written;
        private static byte[] fingerprint(String text){
            try{
                return java.security.MessageDigest.getInstance("SHA-256").digest(
                        text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
        }
        public void record(String text,long now){
            clear();
            if(!ContinuityText.canShare(text))return;
            written=now;
            digest=fingerprint(text);
        }
        public boolean matches(String text,long now){
            if(digest==null)return false;
            if(now<written||now-written>=LIMIT_MS){clear();return false;}
            return ContinuityText.canShare(text)&&java.security.MessageDigest.isEqual(digest,fingerprint(text));
        }
        public void clear(){
            if(digest!=null)java.util.Arrays.fill(digest,(byte)0);
            digest=null;
            written=0;
        }
    }
    public static final long MAX_PENDING_MS = 2_000L;
    private final PcSendRoute route;
    private final long start;
    private boolean visible, closed;
    private long received;
    private int lastSequence = -1;
    private ContinuityText.Item pending;

    /**
     * Short foreground grant. Only one callback per burst, never a Handler
     * closure holding each clipboard value. Unlike the notification-backed
     * window, the page is event driven and must schedule the trailing write.
     */
    public static final class Foreground {
        private static final long INTERVAL_MS=250;
        private final boolean testOnly;
        private ContinuityText.Item latest;
        private long receivedAt,lastWrite=-1;
        private int sequence=-1;
        private boolean scheduled,closed;
        public Foreground(boolean testOnly){this.testOnly=testOnly;}

        public enum Offer { POST, SKIP, INVALID }
        public synchronized Offer offer(byte[] frame,long now){
            if(closed)return Offer.SKIP;
            ContinuityText.Item item=ContinuityText.decode(frame);
            if(item==null){
                if(ContinuityText.notificationOnly(frame))return Offer.SKIP;
                latest=null;
                return Offer.INVALID;
            }
            if(testOnly&&!item.text.matches("TC-OSS-CHECK-[A-F0-9]{8}")){
                latest=null;
                return Offer.SKIP;
            }
            if(item.sequence==sequence)return Offer.SKIP;
            latest=item;
            sequence=item.sequence;
            receivedAt=now;
            if(scheduled)return Offer.SKIP;
            scheduled=true;
            return Offer.POST;
        }
        public synchronized long delay(long now){
            if(closed||latest==null||lastWrite<0||now<lastWrite)return 0;
            return Math.max(0,INTERVAL_MS-(now-lastWrite));
        }
        /** Main thread only, after delay() reaches zero and the grant is rechecked. */
        public synchronized ContinuityText.Item take(long now){
            if(delay(now)>0)return null;
            scheduled=false;
            ContinuityText.Item item=latest;
            latest=null;
            if(item==null||now<receivedAt||now-receivedAt>=MAX_PENDING_MS||now<lastWrite)return null;
            lastWrite=now;
            return item;
        }
        public synchronized void discard(){latest=null;}
        public synchronized void close(){closed=true;latest=null;scheduled=false;}
    }

    public PcTextWindow(PcSendRoute route, long now) {
        if (route == null || !route.live() || now < 0) throw new IllegalArgumentException();
        this.route = route;
        start = now;
    }

    public synchronized void close() {
        closed = true;
        pending = null;
    }

    public synchronized boolean active(long now) {
        if (!route.live() || now < start) close();
        return !closed;
    }

    public synchronized boolean ready(long now) {
        return active(now) && visible;
    }

    /** A posted notification must be observed before receiving. Losing it,
     * losing the exact session, locking, or turning off the screen is final. */
    public synchronized boolean check(PcSendRoute current, boolean awake,
                                      boolean notification, long now) {
        if (current != route || !awake ||
            (!notification && (visible || now - start >= 3_000L))) close();
        if (!active(now)) return false;
        visible = notification;
        return true;
    }

    private synchronized void discard(){ pending=null; }

    public synchronized boolean offer(byte[] frame, long now) {
        if (!ready(now)) return false;
        ContinuityText.Item item = ContinuityText.decode(frame);
        if (item == null) {
            if (ContinuityText.notificationOnly(frame)) return false;
            pending = null;
            return false;
        }
        if (item.sequence == lastSequence) return false;
        lastSequence = item.sequence;
        pending = item;
        received = now;
        return true;
    }

    /** No backlog: unconsumed text expires instead of replaying on unlock. */
    public synchronized ContinuityText.Item take(long now) {
        if (!ready(now)) return null;
        ContinuityText.Item item = pending;
        pending = null;
        return now >= received && now - received < MAX_PENDING_MS ? item : null;
    }
}
