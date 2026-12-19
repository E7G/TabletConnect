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
import java.util.HashMap;
import java.util.Map;

public final class LanDiscovery {
    public interface Listener {
        void status(String text);
        void found(Target target);
        default void lost(Target target) {}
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

    // Keep watching while the device center is resumed. Background scans stay bounded.
    public void watchOverview(Listener listener) { start(listener, true, true); }
    private void start(Listener listener, boolean overview) { start(listener,overview,false); }
    private void start(Listener listener, boolean overview, boolean watch) {
        stop();
        Round next = new Round(listener, overview);
        round = next;
        try {
            nsd.discoverServices("_lyra-mdns._udp", NsdManager.PROTOCOL_DNS_SD, next);
            if(!watch) main.postDelayed(next.timeout, 15000);
        } catch (RuntimeException e) {
            next.status("局域网搜索失败，请检查网络权限");
            stop();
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
        final boolean overview;
        final ArrayDeque<NsdServiceInfo> queue = new ArrayDeque<>();
        final Map<String, NsdServiceInfo> seen = new HashMap<>();
        final Map<String, Target> targets = new HashMap<>();
        final Runnable timeout = this::finish;
        boolean started, resolving;

        Round(Listener listener, boolean overview) { this.listener = listener; this.overview = overview; }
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
        public void onDiscoveryStopped(String type) {}
        public void onStartDiscoveryFailed(String type, int code) {
            main.post(() -> { status("局域网搜索失败：" + code); if (active()) LanDiscovery.this.stop(); });
        }
        public void onStopDiscoveryFailed(String type, int code) {}
        public void onServiceLost(NsdServiceInfo info) {
            main.post(() -> {
                if (!active()) return;
                String key = info.getServiceName();
                seen.remove(key);
                Target old = targets.remove(key);
                if (old != null) listener.lost(old);
            });
        }
        public void onServiceFound(NsdServiceInfo info) {
            main.post(() -> {
                if (active() && seen.putIfAbsent(info.getServiceName(), info) == null) {
                    queue.add(info);
                    resolve();
                }
            });
        }
        void resolve() {
            if (!active() || resolving || queue.isEmpty()) return;
            NsdServiceInfo info = queue.remove();
            String key = info.getServiceName();
            if (seen.get(key) != info) { main.post(this::resolve); return; }
            resolving = true;
            try {
                nsd.resolveService(info, new NsdManager.ResolveListener() {
                    public void onResolveFailed(NsdServiceInfo service, int code) {
                        main.post(() -> { resolving = false; seen.remove(key, info); resolve(); });
                    }
                    public void onServiceResolved(NsdServiceInfo service) {
                        main.post(() -> {
                            resolving = false;
                            if (!active()) return;
                            if (seen.get(key) == info) accept(key, service);
                            resolve();
                        });
                    }
                });
            } catch (RuntimeException e) {
                resolving = false;
                seen.remove(key, info);
                main.post(this::resolve);
            }
        }
        void accept(String key, NsdServiceInfo service) {
            try {
                byte[] data = null;
                for (Map.Entry<String, byte[]> e : service.getAttributes().entrySet()) {
                    if ("AppData".equalsIgnoreCase(e.getKey())) { data = e.getValue(); break; }
                }
                LyraAdvertisement adv = LyraAdvertisement.fromTxt(data);
                if (!adv.deviceId.equalsIgnoreCase(key) || adv.kcpPort <= 0 || (!overview && adv.deviceType != 1)) return;
                for (InetAddress host : service.getHostAddresses()) {
                    if (!EndpointRules.usable(host) || NetworkInterface.getByInetAddress(host) != null) continue;
                    for (Target t : targets.values()) {
                        if (t.id.equals(adv.deviceId) || (t.address.equals(host) && t.port == adv.kcpPort)) return;
                    }
                    Target target = new Target(adv, host);
                    targets.put(key, target);
                    listener.found(target);
                    return;
                }
            } catch (IllegalArgumentException | SocketException | SecurityException ignored) {}
        }
    }
}
