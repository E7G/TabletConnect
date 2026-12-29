// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare;

import local.tabletshare.lyra.PcSendRoute;

/** UI selection only. Lyra still authenticates the actual file connection. */
final class SendPicker {
    private SendPicker() {}

    // A picker opened for a specific route must never silently switch to discovery.
    static boolean discover(boolean directed, boolean hasFiles, boolean hasRoute, boolean explicit) {
        return !directed && hasFiles && (explicit || !hasRoute);
    }

    static boolean nearby(int type, boolean directed, boolean known, boolean online) {
        return type == 1 && !directed && !known && !online;
    }

    // Check again on click, while the review is visible and at send time.
    // A reconnect can reuse the address, name and certificate, not the selection.
    static boolean valid(PcSendRoute selected, PcSendRoute current, boolean directed,
                         boolean sameDirectedPeer, boolean listedNearby) {
        if (selected == null) return !directed && current == null && listedNearby;
        return selected == current && selected.live() && (!directed || sameDirectedPeer);
    }
}
