// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashSet;
import java.util.function.BooleanSupplier;
import java.util.HashMap;
import java.util.Map;

public final class LanDiscovery {
    public interface Listener {
        enum Step { RECHECK, ANNOUNCED, WAIT_PORT, WAIT_HOST, READY, UNRESOLVED }
        default void progress(String key,Step step) {}
        void status(String text);
        void found(Target target);
        default void lost(Target target) {}
        default boolean interested(String serviceName) { return true; }
        // Only the awake bound-device service opts in, never an open scan.
        default int boundType(String serviceName) { return -1; }
        default boolean allowLateRefresh(String serviceName,int type) { return false; }
        default void interrupted() {}
    }
    public static final class Target {
        public final String id, name, kind;
        public final InetAddress address;
        public final int port, type;
        Target(LyraAdvertisement adv, InetAddress host) {
            id = adv.deviceId; type = adv.deviceType; port = adv.kcpPort;
            name = EndpointRules.label(adv); kind = EndpointRules.kind(type); address = host;
        }
    }

    private final NsdManager nsd;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Round round;
    public LanDiscovery(Context context) { nsd = context.getSystemService(NsdManager.class); }
    public void start(Listener listener) { start(listener, false); }
    public void startOverview(Listener listener) { start(listener, true); }

    // The foreground link service can also watch while awake for missing bindings.
    public void watchOverview(Listener listener) { start(listener, true, true); }
    // Only the first awake restore on this WLAN gets a second browse. An
    // Android discovery callback can be missing for one peer even when others
    // resolve. Never interrupt a pending resolve or reconnect by cached address.
    public void watchAfterRestore(Listener listener, Collection<String> absent, BooleanSupplier unlocked) {
        watchOverview(listener);
        Round owner = round;
        if (owner == null || owner.listener != listener || absent.isEmpty()) return;
        HashSet<String> keys = new HashSet<>(absent);
        owner.recheck = () -> {
            if (!owner.active() || !unlocked.getAsBoolean() ||
                    owner.current != null || !owner.queue.isEmpty()) return;
            for (String key : owner.seen.keySet()) {
                if (!owner.targets.containsKey(key) && listener.interested(key)) return;
            }
            boolean missing = false;
            for (String key : keys) {
                int type = listener.boundType(key);
                if (!owner.seen.containsKey(key) && owner.supportedBinding(type) &&
                        listener.interested(key) && listener.allowLateRefresh(key,type)) {
                    listener.progress(key,Listener.Step.RECHECK);
                    missing = true;
                }
            }
            // Use an ordinary watch, not another recovery timer.
            if (missing && owner.active()) watchOverview(listener);
        };
        main.postDelayed(owner.recheck, 15000);
    }

    private void start(Listener listener, boolean overview) { start(listener,overview,false); }
    private void start(Listener listener, boolean overview, boolean watch) {
        stop();
        Round next = new Round(listener, overview, watch);
        round = next;
        try {
            nsd.discoverServices("_lyra-mdns._udp", NsdManager.PROTOCOL_DNS_SD, next);
            if(!watch) main.postDelayed(next.timeout, 15000);
        } catch (RuntimeException e) {
            next.status("局域网搜索失败，请检查网络权限");
            if(round==next){stop();listener.interrupted();}
        }
    }
    public void stop() {
        Round old = round;
        if (old == null) return;
        round = null;
        main.removeCallbacks(old.timeout);
        old.queue.clear();
        old.stop();
    }

    private final class Round implements NsdManager.DiscoveryListener {
        final Listener listener;
        final boolean overview,watch;
        final ArrayDeque<Candidate> queue = new ArrayDeque<>();
        final Map<String, Candidate> seen = new HashMap<>();
        final Map<String, Target> targets = new HashMap<>();
        final Runnable timeout = this::finish;
        Runnable recheck;
        boolean started;
        Attempt current;

        Round(Listener listener, boolean overview,boolean watch) {
            this.listener=listener;this.overview=overview;this.watch=watch;
        }
        void finish() {
            if (!active()) return;
            String kind = overview ? "设备" : "手机";
            status(targets.isEmpty() ? "未找到" + kind + "，请连接同一 WLAN 并开启互联或互传"
                    : "局域网搜索结束，找到 " + targets.size() + " 台" + kind);
            if (active()) LanDiscovery.this.stop();
        }
        boolean active() { return round == this; }
        void status(String s) { if (active()) listener.status(s); }
        void stop() {
            if(recheck!=null){main.removeCallbacks(recheck);recheck=null;}
            for(Candidate entry:seen.values())entry.cancelPending();
            seen.clear();
            if(current!=null)current.cancel();
            if (!started) return;
            started = false;
            try { nsd.stopServiceDiscovery(this); } catch (RuntimeException ignored) {}
        }
        public void onDiscoveryStarted(String type) {
            main.post(() -> {
                started = true;
                if (!active()) stop();
                else status(overview ? "正在查找同一 WLAN 的设备…" : "正在搜索同一 WLAN 的小米手机…");
            });
        }
        public void onDiscoveryStopped(String type) {
            main.post(() -> {
                if (!active()) return;
                started=false;
                LanDiscovery.this.stop();
                listener.interrupted();
            });
        }
        public void onStartDiscoveryFailed(String type, int code) {
            main.post(() -> {
                status("局域网搜索失败：" + code);
                if (active()) { LanDiscovery.this.stop(); listener.interrupted(); }
            });
        }
        public void onStopDiscoveryFailed(String type, int code) {}
        public void onServiceLost(NsdServiceInfo info) {
            main.post(() -> {
                if (!active()) return;
                String key = key(info);
                Candidate entry=seen.remove(key);
                if(entry==null)return;
                entry.cancelPending();
                queue.remove(entry);
                if(current!=null&&current.entry==entry)current.cancel();
                Target old = targets.remove(key);
                if (old != null) listener.lost(old);
                resolve();
            });
        }
        public void onServiceFound(NsdServiceInfo info) {
            main.post(() -> {
                String key=key(info);
                if(!active()||key==null||!listener.interested(key))return;
                Candidate known=seen.get(key);
                if(known!=null){known.refresh(info);return;}
                Candidate entry=new Candidate(key,info);
                seen.put(key,entry);
                listener.progress(key,Listener.Step.ANNOUNCED);
                entry.run();
            });
        }
        String key(NsdServiceInfo info){
            String name=info.getServiceName();
            return name!=null&&name.matches("[a-fA-F0-9]{8}")?name.toUpperCase(java.util.Locale.ROOT):null;
        }
        // An awake peer can publish its identity before opening its LAN port.
        // Keep the normal three attempts; only a valid, incomplete record gets
        // two slower follow-ups in a watch. No cached endpoint is passed on.
        final class Candidate implements Runnable {
            final String key;
            NsdServiceInfo info;
            int attempts;
            // Constrain a later result by the earlier TXT or the saved binding.
            // Neither source supplies an address for a retry.
            int requiredType=-1;
            boolean slow,updated,lateArmed,lateResolution;
            final Runnable armLate=this::armLate;
            void cancelPending(){
                main.removeCallbacks(this);
                main.removeCallbacks(armLate);
                lateArmed=false;
            }
            void armLate(){
                // This timer never starts a lookup. Require a subsequent
                // announcement, even if the peer has never sent a goodbye.
                lateArmed=eligible()&&listener.allowLateRefresh(key,requiredType);
            }
            Listener.Step last;
            void progress(Listener.Step step){
                if(last!=step){last=step;listener.progress(key,step);}
            }
            Candidate(String key,NsdServiceInfo info){this.key=key;this.info=info;}
            boolean eligible(){
                return active()&&seen.get(key)==this&&listener.interested(key)&&
                        (!lateResolution||listener.allowLateRefresh(key,requiredType));
            }
            public void run(){
                slow=false;
                if(!eligible())return;
                queue.add(this);
                resolve();
            }
            void refresh(NsdServiceInfo newer){
                if(targets.containsKey(key))return;
                // The new handle is a hint, not an endpoint. Require an
                // independent resolve, including a fresh identity check.
                info=newer;
                if(lateArmed){
                    lateArmed=false;
                    lateResolution=true;
                    if(eligible())main.postDelayed(this,500);
                    return;
                }
                if(current!=null&&current.entry==this)updated=true;
                if(!slow)return;
                slow=false;
                main.removeCallbacks(this);
                main.postDelayed(this,500);
            }
            void retry(){
                if(!eligible())return;
                if(lateResolution){progress(Listener.Step.UNRESOLVED);return;}
                if(attempts<3)main.postDelayed(this,attempts==1?500:2000);
                else if(watch&&requiredType!=-1&&attempts<5){
                    slow=!updated;
                    main.postDelayed(this,updated?500:attempts==3?8000:30000);
                }else{
                    progress(Listener.Step.UNRESOLVED);
                    if(!watch||!eligible())return;
                    if(attempts==3&&requiredType==-1){
                        // Even the TXT may be missing during wake-up. Wait for
                        // a fresh announcement, counting one that raced #3.
                        int type=listener.boundType(key);
                        if(supportedBinding(type)&&listener.allowLateRefresh(key,type)){
                            requiredType=type;
                            lateArmed=true;
                            if(updated)refresh(info);
                        }
                    }else if(attempts==5&&requiredType!=-1&&
                            listener.allowLateRefresh(key,requiredType)){
                        // A fresh announcement may race the last incomplete lookup.
                        // Resolve its latest handle once, with the usual debounce and
                        // binding checks. Never treat the announcement as a result.
                        if(updated){
                            lateArmed=true;
                            refresh(info);
                        }else main.postDelayed(armLate,8000);
                    }
                }
            }
        }
        // Per-attempt identity is required: an old callback can arrive even
        // after cancellation, possibly with the very same NsdServiceInfo.
        final class Attempt implements NsdManager.ResolveListener,Runnable {
            final Candidate entry;
            Attempt(Candidate entry){this.entry=entry;}
            void cancel(){
                if(current!=this)return;
                current=null;
                main.removeCallbacks(this);
                try{nsd.stopServiceResolution(this);}catch(RuntimeException ignored){}
            }
            public void run(){
                if(current!=this)return;
                cancel();
                entry.retry();
                resolve();
            }
            public void onResolveFailed(NsdServiceInfo info,int code){main.post(()->complete(null));}
            public void onResolutionStopped(NsdServiceInfo info){main.post(()->complete(null));}
            public void onServiceResolved(NsdServiceInfo info){main.post(()->complete(info));}
            void complete(NsdServiceInfo result){
                if(current!=this)return;
                main.removeCallbacks(this);
                current=null;
                if(entry.eligible()&&(result==null||!accept(entry,result)))entry.retry();
                resolve();
            }
        }
        void resolve() {
            while(active()&&current==null&&!queue.isEmpty()){
                Candidate entry=queue.remove();
                if(!entry.eligible())continue;
                Attempt attempt=new Attempt(entry);
                current=attempt;
                entry.attempts++;
                entry.updated=false;
                main.postDelayed(attempt,3500);
                try{nsd.resolveService(entry.info,attempt);}
                catch(SecurityException denied){
                    main.removeCallbacks(attempt);
                    current=null;
                    status("局域网搜索失败，请检查网络权限");
                }catch(RuntimeException busy){
                    main.removeCallbacks(attempt);
                    current=null;
                    entry.retry();
                }
            }
        }
        boolean supportedBinding(int type){return type==1||type==2||type==4||type==14||type==21;}
        // False denotes incomplete transport data, not rejected identities.
        boolean accept(Candidate entry, NsdServiceInfo service) {
            String key=entry.key;
            try {
                if(!key.equals(key(service)))return true;
                byte[] data = null;
                for (Map.Entry<String, byte[]> e : service.getAttributes().entrySet()) {
                    if ("AppData".equalsIgnoreCase(e.getKey())) { data = e.getValue(); break; }
                }
                if(data==null)return false;
                LyraAdvertisement adv = LyraAdvertisement.fromTxt(data);
                if (!adv.deviceId.equalsIgnoreCase(key) || (!overview && adv.deviceType != 1) ||
                    (entry.requiredType!=-1 && entry.requiredType!=adv.deviceType))return true;
                if(supportedBinding(adv.deviceType))entry.requiredType=adv.deviceType;
                if(adv.kcpPort<=0){
                    if(entry.requiredType==-1)return true;
                    entry.progress(Listener.Step.WAIT_PORT);
                    return false;
                }
                for (InetAddress host : service.getHostAddresses()) {
                    if (!EndpointRules.usable(host) || NetworkInterface.getByInetAddress(host) != null) continue;
                    for (Target t : targets.values()) {
                        if (t.id.equals(adv.deviceId) || (t.address.equals(host) && t.port == adv.kcpPort)) return true;
                    }
                    Target target = new Target(adv, host);
                    targets.put(key, target);
                    entry.progress(Listener.Step.READY);
                    listener.found(target);
                    return true;
                }
                entry.progress(Listener.Step.WAIT_HOST);
                return false;
            } catch (SocketException unavailable) {return false;}
            catch (IllegalArgumentException | SecurityException ignored) {return true;}
        }
    }
}
