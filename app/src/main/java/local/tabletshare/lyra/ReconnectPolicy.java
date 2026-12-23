// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

/** Local preference filter, never a substitute for live certificate validation. */
public final class ReconnectPolicy {
    private ReconnectPolicy() {}
    public static boolean valid(String id, String binding) {
        return id != null && id.matches("[0-9A-F]{8}") && binding != null &&
            binding.matches("(1|2|4|14|21):" + id + "[0-9A-F]{56}");
    }
    public static boolean paused(String id, String binding, String pause) {
        return valid(id,binding) && binding.equals(pause);
    }
    public static boolean eligible(boolean enabled, String id, String binding, String pause) {
        return enabled && valid(id,binding) && !binding.equals(pause);
    }
    // Keep the existing phone key across upgrades. Never use that grant for
    // a tablet (or a different certificate with the same discovery prefix).
    public static String fileDirectKey(int type, String id) {
        if (type == 1) return "phone_direct_" + id;
        if (type == 2) return "tablet_direct_" + id;
        throw new IllegalArgumentException("not a mobile file peer");
    }
    public static boolean fileDirect(boolean enabled, String id, int type, String full,
                                     String binding, String pause, String grant) {
        return (type == 1 || type == 2) && eligible(enabled,id,binding,pause)
            && binding.equals(type + ":" + full) && binding.equals(grant);
    }
}
