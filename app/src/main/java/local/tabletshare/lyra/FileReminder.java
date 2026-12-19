// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

/**
 * Exactly one instance per authenticated connection. Only a small, short-lived
 * topic marker may cross from the link thread to the device picker. It conveys
 * no right to query a manifest, receive data or write a clipboard.
 */
public final class FileReminder {
    public static final long TTL_MS = 90000;
    private ContinuityText.Item pending;
    private long received;
    private boolean enabled;

    public synchronized void enable(boolean allowed) {
        enabled = allowed;
        if (!allowed) discard();
    }

    public synchronized void discard() {
        pending = null;
        received = 0;
    }

    public synchronized void observe(byte[] frame,long now) {
        if (!enabled) return;
        ContinuityText.Item next = ContinuityText.fileNotice(frame);
        // Never fall back to the last valid item after a malformed publication,
        // changed clipboard, or unsupported mixed text/files.
        if (next == null || next.files < 1 || next.files > 7 || next.sequence < 0) {
            discard();
            return;
        }
        pending = next;
        received = now;
    }

    public synchronized ContinuityText.Item peek(long now) {
        if (!enabled || now < received || now-received >= TTL_MS) discard();
        return pending;
    }
    public synchronized long remaining(ContinuityText.Item shown,long now) {
        return shown!=null && peek(now)==shown ? TTL_MS-(now-received) : 0;
    }

    /** Compare publication identity, not the wrapping seven-bit sequence. */
    public synchronized ContinuityText.Item take(ContinuityText.Item displayed,long now) {
        if (displayed == null || peek(now) != displayed) return null;
        discard();
        return displayed;
    }
}
