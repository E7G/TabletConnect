// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

/** Local preference filter, never a substitute for live certificate validation. */
public final class ReconnectPolicy {
    private ReconnectPolicy() {}
    // Main-thread scheduler. Never cache IPs, credentials or authority to
    // connect: use the current eligible binding again on every mDNS event.
    public static final class Discovery {
        private static final class Delay {
            int failures;
            long until;
        }
        private final java.util.Map<String,Delay> delays=new java.util.HashMap<>();
        public void reset(){delays.clear();}
        public void connected(String binding){delays.remove(binding);}
        public void retain(java.util.Collection<String> eligible){
            delays.keySet().retainAll(eligible);
        }
        public void disconnected(String binding,boolean synced,long now){
            if(binding==null)return;
            Delay d=delays.computeIfAbsent(binding,k->new Delay());
            if(synced)d.failures=0;
            long wait=synced?850:Math.min(120000L,4000L<<Math.min(d.failures,5));
            if(!synced)d.failures=Math.min(5,d.failures+1);
            d.until=now+wait;
        }
        public boolean due(String binding,long now){
            if(binding==null)return false;
            Delay d=delays.get(binding);
            return d==null||now>=d.until;
        }
        // An awake device keeps one mDNS listener until everyone arrives.
        // Rotate periodically to recover missing callbacks or a stale record.
        // While asleep keep the previous bounded discovery/backoff behavior.
        public long next(java.util.Collection<String> missing,long now,boolean awake,int misses){
            long wait=awake?120000L:16000L+Math.min(45000L,4000L<<Math.max(0,Math.min(misses,4)));
            for(String binding:missing){
                Delay d=delays.get(binding);
                if(d!=null&&d.until>now)wait=Math.min(wait,d.until-now);
            }
            return wait;
        }
    }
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
    // A capability is not a service grant. Only a previously pinned PC may
    // get it on the opening LAN hello. A first pairing can advertise it on
    // the same channel after both the full binding and the session exist.
    public static boolean computerRadio(boolean enabled, String id, int type, String initialPin,
            String verified, boolean synced, boolean current, String binding, String pause, boolean child) {
        if ((type != 4 && type != 14 && type != 21) || !eligible(enabled,id,binding,pause)) return false;
        if (initialPin != null && !binding.equals(type + ":" + initialPin)) return false;
        if (verified != null && !binding.equals(type + ":" + verified)) return false;
        return synced ? current && verified != null : !child && initialPin != null;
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
