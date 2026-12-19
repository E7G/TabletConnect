// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

/**
 * Receive-only permission for one verified PC or tablet connection. All callers must
 * also hold the corresponding live LyraChannel. Never persist a grant or data.
 * The link thread only offers items. The service consumes at most the latest
 * item after checking foreground notification visibility and screen state.
 */
public final class PcTextWindow {
    public static final long DURATION_MS = 30 * 60_000L;
    static final long MAX_PENDING_MS = 2_000L;
    private final PcSendRoute route;
    private final long start;
    private boolean visible, closed;
    private long received;
    private int lastSequence = -1;
    private ContinuityText.Item pending;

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
        if (!route.live() || now < start || now - start >= DURATION_MS) close();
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

    public synchronized void offer(byte[] frame, long now) {
        if (!ready(now)) return;
        ContinuityText.Item item = ContinuityText.decode(frame);
        if (item == null) {
            pending = null;
            return;
        }
        if (item.sequence == lastSequence) return;
        lastSequence = item.sequence;
        pending = item;
        received = now;
    }

    /** No backlog: unconsumed text expires instead of replaying on unlock. */
    public synchronized ContinuityText.Item take(long now) {
        if (!ready(now)) return null;
        ContinuityText.Item item = pending;
        pending = null;
        return now >= received && now - received < MAX_PENDING_MS ? item : null;
    }
}
