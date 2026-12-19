// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.MacAddress;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiManager;
import java.nio.ByteBuffer;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pGroup;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import org.json.JSONObject;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;

/** A single Wi-Fi Direct link. Callbacks run on the main looper. */
@SuppressLint("MissingPermission") // The host obtains runtime Wi-Fi Direct permissions.
public final class DirectLink implements AutoCloseable {
    public static final class Group {
        public final InetAddress local, owner;
        public final String mac, ssid, psk;

        private Group(InetAddress local, InetAddress owner, String mac, String ssid, String psk) {
            this.local = local;
            this.owner = owner;
            this.mac = mac;
            this.ssid = ssid;
            this.psk = psk;
        }
    }

    private static final long POLL_MS = 300, CREATE_MS = 15000, JOIN_MS = 45000;
    private static final long CLEANUP_MS = 3500;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String HEX = "0123456789abcdef";

    // Wi-Fi Direct is shared across channels. Serialize our instances, including teardown.
    // All mutable state is confined to MAIN.
    private static DirectLink holder;
    private static GroupKey previous;

    private final Context context;
    private WifiP2pManager manager;
    private WifiP2pManager.Channel channel;
    private Attempt attempt;
    private String timedOut;
    private final Runnable operationTimeout = () -> fail(timedOut);
    private final Runnable cleanupTimeout = this::release;
    private boolean closed, running, submitted, cleaning;
    private boolean waitingForMac;
    private Consumer<String> macNeeded;
    private String manualMac;
    private long scanNotBeforeUs;
    private boolean scanRequested, scanSawGroup, scanReported;
    private static final long OWNER_SCAN_US = 12_000_000L;

    public DirectLink(Context context) {
        this.context = Objects.requireNonNull(context).getApplicationContext();
    }

    /** The optional override must be the sender's current real P2P device address, not its Wi-Fi MAC. */
    public void create(String realMac, Consumer<Group> ok, Consumer<String> fail) {
        create(realMac, null, ok, fail);
    }

    public void create(String realMac, Consumer<String> onMacNeeded, Consumer<Group> ok, Consumer<String> fail) {
        Objects.requireNonNull(ok);
        Objects.requireNonNull(fail);
        MAIN.post(() -> {
            macNeeded = onMacNeeded;
            waitingForMac = false;
            manualMac = null;
            String mac = realMac == null || realMac.trim().isEmpty() ? null : usableMac(realMac.trim());
            if (mac == null && realMac != null && !realMac.trim().isEmpty()) {
                fail.accept("Enter a valid local Wi-Fi Direct device MAC address.");
                return;
            }
            start(new Attempt(true, "DIRECT-" + randomHex(8), mac, randomHex(16), ok, fail), -1);
        });
    }

    static String parseEnteredMac(String value) {
        String entered = value == null ? "" : value.trim().replace('：', ':');
        if (entered.matches("(?i)[0-9a-f]{12}")) entered = entered.replaceAll("(..)(?=.)", "$1:");
        return usableMac(entered);
    }

    public void supplyCurrentGroupMac(String value, Consumer<String> rejected) {
        MAIN.post(() -> {
            if (!waitingForMac || attempt == null || !isRunning(attempt)) {
                rejected.accept("本次发送组已关闭，请重新开始发送。");
                return;
            }
            String mac = parseEnteredMac(value);
            if (mac == null) { rejected.accept("请输入本次 Wi‑Fi Direct 组的有效 MAC。"); return; }
            manualMac = mac; // Used only by this attempt; never persisted or reused.
            poll(attempt);  // Revalidate SSID, active role, and local IP before accepting it.
        });
    }

    /** Joins using the ssid, mac and psk fields. Any Android approval UI is left to the user. */
    public void join(JSONObject data, Consumer<Group> ok, Consumer<String> fail) {
        Objects.requireNonNull(ok);
        Objects.requireNonNull(fail);
        // Capture the input before the caller can mutate the JSONObject after this method returns.
        String ssid = field(data, "ssid"), mac = usableMac(field(data, "mac")), psk = field(data, "psk");
        MAIN.post(() -> {
            if (ssid == null || !ssid.startsWith("DIRECT-") || mac == null || psk == null) {
                fail.accept("Missing or invalid Wi-Fi Direct SSID, group owner MAC address, or passphrase.");
                return;
            }
            start(new Attempt(false, ssid, mac, psk, ok, fail), -1);
        });
    }

    public void disconnectForUser(Consumer<String> result) {
        MAIN.post(()->{try{
            WifiP2pManager m=context.getSystemService(WifiP2pManager.class);
            if(m==null){result.accept("Wi‑Fi Direct 不可用");return;}
            WifiP2pManager.Channel c=m.initialize(context,MAIN.getLooper(),null);
            if(c==null){result.accept("无法打开 Wi‑Fi Direct");return;}
            resetCheck(m,c,result,0,false);
        }catch(RuntimeException e){result.accept("断开失败："+e.getClass().getSimpleName());}});
    }

    private void resetCheck(WifiP2pManager m,WifiP2pManager.Channel c,Consumer<String> result,int tries,boolean removing){
        try{m.requestGroupInfo(c,g->{
            if(g==null){c.close();result.accept("互传连接已清理，可重新等待接收");return;}
            if(tries>=10){c.close();result.accept("Wi‑Fi Direct 仍忙，请等待几秒再重置");return;}
            if(removing){MAIN.postDelayed(()->resetCheck(m,c,result,tries+1,true),300);return;}
            m.removeGroup(c,new WifiP2pManager.ActionListener(){
                public void onSuccess(){MAIN.postDelayed(()->resetCheck(m,c,result,tries+1,true),300);}
                public void onFailure(int reason){if(reason==WifiP2pManager.BUSY)MAIN.postDelayed(()->resetCheck(m,c,result,tries+1,false),300);else{c.close();result.accept("无法断开现有组，状态码："+reason);}}
            });
        });}catch(RuntimeException e){c.close();result.accept("检查连接失败："+e.getClass().getSimpleName());}
    }

    private void start(Attempt next, long waitUntil) {
        if (closed) {
            next.fail.accept("Wi-Fi Direct link is closed.");
            return;
        }
        if (holder != null) {
            if (holder.cleaning) {
                long deadline = waitUntil < 0 ? SystemClock.uptimeMillis() + CLEANUP_MS + POLL_MS : waitUntil;
                if (SystemClock.uptimeMillis() < deadline) {
                    MAIN.postDelayed(() -> start(next, deadline), POLL_MS);
                    return;
                }
            }
            next.fail.accept("Another Wi-Fi Direct link is still active.");
            return;
        }

        WifiP2pConfig config;
        try {
            WifiP2pConfig.Builder builder = new WifiP2pConfig.Builder().setNetworkName(next.ssid)
                    .setPassphrase(next.psk).enablePersistentMode(false);
            if (!next.sender) builder.setDeviceAddress(MacAddress.fromString(next.mac));
            config = builder.build();
        } catch (IllegalArgumentException e) {
            next.fail.accept("Invalid Wi-Fi Direct group credentials.");
            return;
        }

        holder = this;
        attempt = next;
        running = true;
        timedOut = "Timed out checking for a previous Wi-Fi Direct group.";
        MAIN.postDelayed(operationTimeout, next.sender ? CREATE_MS : JOIN_MS);
        guarded(() -> {
            manager = context.getSystemService(WifiP2pManager.class);
            if (manager == null) {
                fail("Wi-Fi Direct is unavailable on this device.");
                return;
            }
            channel = manager.initialize(context, MAIN.getLooper(), () -> {
                if (holder != this) return;
                channel = null;
                if (running) fail("Android disconnected the Wi-Fi Direct channel.");
                else release();
            });
            if (channel == null) {
                fail("Unable to open the Wi-Fi Direct channel.");
                return;
            }
            if(previous==null){android.content.SharedPreferences prefs=context.getSharedPreferences("p2p-owned",0);
                String ssid=prefs.getString("ssid",null);if(ssid!=null)previous=new GroupKey(prefs.getBoolean("sender",true),ssid,prefs.getString("mac",null),prefs.getString("psk",null));}
            prepare(next, config, false);
        });
    }

    private void prepare(Attempt next, WifiP2pConfig config, boolean removingPrevious) {
        manager.requestGroupInfo(channel, group -> {
            if (!isRunning(next)) return;
            guarded(() -> {
                if (group == null) {
                    submit(next, config);
                } else if (previous == null || !previous.matches(group)) {
                    fail("A different Wi-Fi Direct group is active. Disconnect it on this device first.");
                } else if (removingPrevious) {
                    later(next, () -> prepare(next, config, true));
                } else {
                    manager.removeGroup(channel, action(next,
                            () -> prepare(next, config, true), "remove previous group"));
                }
            });
        });
    }

    private void submit(Attempt next, WifiP2pConfig config) {
        timedOut = next.sender ? "Timed out waiting for the Wi-Fi Direct group and its IPv4 address."
                : "Timed out joining Wi-Fi Direct. Check the peer and approve any Android prompts.";
        submitted = true;
        previous = new GroupKey(next.sender, next.ssid, next.mac, next.sender ? next.psk : null);
        context.getSharedPreferences("p2p-owned",0).edit().putString("ssid",next.ssid).putBoolean("sender",next.sender).putString("mac",next.mac).putString("psk",next.sender?next.psk:null).apply();
        WifiP2pManager.ActionListener listener = action(next, () -> poll(next),
                next.sender ? "create the group" : "join the group");
        if (next.sender) {
            scanNotBeforeUs = SystemClock.elapsedRealtimeNanos() / 1000;
            scanRequested = scanSawGroup = scanReported = false;
            manager.createGroup(channel, config, listener);
        }
        else manager.connect(channel, config, listener);
    }

    private void poll(Attempt next) {
        manager.requestGroupInfo(channel, group -> {
            if (!isRunning(next)) return;
            guarded(() -> {
                if (group == null || !next.matches(group)) {
                    later(next, () -> poll(next));
                    return;
                }
                manager.requestConnectionInfo(channel, info -> {
                    if (!isRunning(next)) return;
                    guarded(() -> {
                        if (info == null || !info.groupFormed || info.isGroupOwner != next.sender
                                || !(info.groupOwnerAddress instanceof Inet4Address)
                                || !usableIp((Inet4Address) info.groupOwnerAddress)) {
                            later(next, () -> poll(next));
                            return;
                        }
                        Inet4Address owner = (Inet4Address) info.groupOwnerAddress;
                        Inet4Address local = interfaceIp(group.getInterface(), owner, next.sender);
                        if (local == null) {
                            later(next, () -> poll(next));
                            return;
                        }
                        String mac = groupMac(group);
                        if (mac == null) mac = next.sender ? manualMac : next.mac;
                        String psk = next.sender ? group.getPassphrase() : next.psk;
                        if (psk == null || psk.isEmpty()) {
                            later(next, () -> poll(next));
                        } else if (mac == null) {
                            checkLocalDevice(next, local, owner, group.getNetworkName(), psk, group.getFrequency());
                        } else {
                            succeed(next, new Group(local, owner, mac, group.getNetworkName(), psk));
                        }
                    });
                });
            });
        });
    }

    private void checkLocalDevice(Attempt next, InetAddress local, InetAddress owner,
                                  String ssid, String psk, int frequency) {
        if (!waitingForMac) timedOut = "已建组，但未取得本次 P2P 设备地址。";
        manager.requestDeviceInfo(channel, device -> {
            if (!isRunning(next)) return;
            String mac = device == null ? null : usableMac(device.deviceAddress);
            if (mac == null && next.sender && context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) mac = scanOwner(ssid, frequency);
            if (mac == null && next.mac != null) {
                android.util.Log.i("TabletShare", "已使用本机保存的 P2P 设备地址配置");
                mac = next.mac;
            }
            if (mac != null) succeed(next, new Group(local, owner, mac, ssid, psk));
            else if (macNeeded != null) {
                if (!waitingForMac) {
                    waitingForMac = true;
                    timedOut = "未取得本次 P2P 组主地址，已关闭组；下次发送将重新建组。";
                    MAIN.removeCallbacks(operationTimeout);
                    MAIN.postDelayed(operationTimeout, 120000);
                    macNeeded.accept(ssid);
                }
                if (SystemClock.elapsedRealtimeNanos() / 1000 - scanNotBeforeUs < OWNER_SCAN_US) {
                    MAIN.postDelayed(() -> { if (isRunning(next) && manualMac == null) poll(next); }, 1200);
                } else if (!scanReported) {
                    scanReported = true;
                    android.util.Log.i("TabletShare", scanSawGroup
                            ? "扫描看到本次组，但未返回可用的 P2P 设备地址字段"
                            : "公开 Wi-Fi 扫描未返回本机当前发送组");
                }
            } else later(next, () -> poll(next));
        });
    }

    private boolean isRunning(Attempt next) {
        return holder == this && running && attempt == next;
    }

    private void later(Attempt next, Runnable step) {
        MAIN.postDelayed(() -> {
            if (isRunning(next)) guarded(step);
        }, POLL_MS);
    }

    private WifiP2pManager.ActionListener action(Attempt next, Runnable done, String verb) {
        return new WifiP2pManager.ActionListener() {
            @Override public void onSuccess() {
                if (isRunning(next)) guarded(done);
            }

            @Override public void onFailure(int reason) {
                if (!isRunning(next)) return;
                String detail;
                switch (reason) {
                    case WifiP2pManager.P2P_UNSUPPORTED: detail = "unsupported"; break;
                    case WifiP2pManager.BUSY: detail = "Wi-Fi Direct is busy or disabled"; break;
                    case WifiP2pManager.ERROR: detail = "Android Wi-Fi Direct error"; break;
                    default: detail = "Android error " + reason;
                }
                fail("Could not " + verb + ": " + detail + ".");
            }
        };
    }

    private void guarded(Runnable step) {
        try {
            step.run();
        } catch (SecurityException e) {
            fail("Wi-Fi Direct permission is missing. Check location or Nearby devices permissions in Settings.");
        } catch (IllegalStateException | IllegalArgumentException e) {
            fail("Android could not complete the Wi-Fi Direct operation.");
        }
    }

    private void succeed(Attempt next, Group group) {
        running = false;
        MAIN.removeCallbacks(operationTimeout);
        MAIN.post(() -> { if (!closed) next.ok.accept(group); });
    }

    private void fail(String reason) {
        if (!running) return;
        running = false;
        MAIN.removeCallbacks(operationTimeout);
        Attempt failed = attempt;
        beginCleanup();
        MAIN.post(() -> { if (!closed) failed.fail.accept(reason); });
    }

    /** Cancels pending work without invoking its callbacks and releases this link. */
    @Override public void close() {
        MAIN.post(() -> {
            if (closed) return;
            closed = true;
            MAIN.removeCallbacks(operationTimeout);
            running = false;
            if (holder == this) beginCleanup();
        });
    }

    private void beginCleanup() {
        if (cleaning) return;
        if (!submitted || channel == null) {
            release();
            return;
        }
        cleaning = true;
        MAIN.postDelayed(cleanupTimeout, CLEANUP_MS);
        if (!attempt.sender) {
            // A join may still be in progress even when connect() already returned success.
            try { manager.cancelConnect(channel, null); } catch (RuntimeException ignored) { /* best effort */ }
        }
        inspectCleanup(false);
    }

    private void inspectCleanup(boolean removalAccepted) {
        if (!cleaning || holder != this || channel == null) return;
        try {
            manager.requestGroupInfo(channel, group -> {
                if (!cleaning || holder != this || channel == null) return;
                if (group == null && removalAccepted) {
                    release();
                } else if (group != null && !attempt.matches(group)) {
                    release();
                } else if (group == null || removalAccepted) {
                    MAIN.postDelayed(() -> inspectCleanup(removalAccepted), POLL_MS);
                } else {
                    try {
                        manager.removeGroup(channel, new WifiP2pManager.ActionListener() {
                            @Override public void onSuccess() { inspectCleanup(true); }
                            @Override public void onFailure(int reason) {
                                MAIN.postDelayed(() -> inspectCleanup(false), POLL_MS);
                            }
                        });
                    } catch (RuntimeException e) {
                        release();
                    }
                }
            });
        } catch (RuntimeException e) {
            release();
        }
    }

    private void release() {
        MAIN.removeCallbacks(cleanupTimeout);
        cleaning = false;
        submitted = false;
        attempt = null;
        WifiP2pManager.Channel old = channel;
        channel = null;
        if (holder == this) holder = null;
        if (old != null) {
            try { old.close(); } catch (RuntimeException ignored) { /* already disconnected */ }
        }
    }

    private static Inet4Address interfaceIp(String name, Inet4Address owner, boolean sender) {
        if (name == null || name.isEmpty()) return null;
        try {
            NetworkInterface network = NetworkInterface.getByName(name);
            if (network == null) return null;
            for (InterfaceAddress address : network.getInterfaceAddresses()) {
                if (!(address.getAddress() instanceof Inet4Address)) continue;
                Inet4Address ip = (Inet4Address) address.getAddress();
                if (!usableIp(ip)) continue;
                if (sender && ip.equals(owner)) return ip;
                if (!sender && !ip.equals(owner) && sameSubnet(ip, owner, address.getNetworkPrefixLength())) {
                    return ip;
                }
            }
        } catch (SocketException | SecurityException ignored) { /* provisioned or visible on a later poll */ }
        return null;
    }

    private static boolean usableIp(Inet4Address ip) {
        return !ip.isAnyLocalAddress() && !ip.isLoopbackAddress() && !ip.isLinkLocalAddress()
                && !ip.isMulticastAddress();
    }

    private static boolean sameSubnet(Inet4Address left, Inet4Address right, int prefix) {
        if (prefix < 1 || prefix > 32) return false;
        byte[] a = left.getAddress(), b = right.getAddress();
        for (int i = 0; prefix > 0; i++, prefix -= 8) {
            int mask = 0xff << (8 - Math.min(prefix, 8)) & 0xff;
            if (((a[i] ^ b[i]) & mask) != 0) return false;
        }
        return true;
    }

    @SuppressWarnings("deprecation")
    private String scanOwner(String ssid, int frequency) {
        if (frequency <= 0) return null;
        try {
            WifiManager wifi = context.getSystemService(WifiManager.class);
            if (wifi == null) return null;
            if (!scanRequested) {
                scanRequested = true;
                android.util.Log.i("TabletShare", "本机发送组 Wi-Fi 扫描已受理：" + wifi.startScan());
            }
            String found = null;
            for (ScanResult result : wifi.getScanResults()) {
                if (!ssid.equals(result.SSID) || result.frequency != frequency
                        || result.timestamp < scanNotBeforeUs) continue;
                scanSawGroup = true;
                for (ScanResult.InformationElement ie : result.getInformationElements()) {
                    if (ie.getId() != 221) continue;
                    ByteBuffer buf = ie.getBytes();
                    if (buf.remaining() > 255) continue;
                    byte[] data = new byte[buf.remaining()];
                    buf.get(data);
                    String candidate = P2pBeacon.owner(data);
                    if (candidate == null) continue;
                    if (found != null && !found.equals(candidate)) return null;
                    found = candidate;
                }
            }
            if (found != null) android.util.Log.i("TabletShare", "从本次发送组的 P2P 信息元素读到设备地址");
            return found;
        } catch (SecurityException | IllegalStateException unavailable) {
            return null;
        }
    }

    private static String groupMac(WifiP2pGroup group) {
        return group.getOwner() == null ? null : usableMac(group.getOwner().deviceAddress);
    }

    private static String usableMac(String value) {
        if (value == null || !value.matches("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}")) return null;
        String mac = value.toLowerCase(Locale.ROOT);
        int first = Integer.parseInt(mac.substring(0, 2), 16);
        if ((first & 1) != 0 || mac.equals("00:00:00:00:00:00") || mac.equals("02:00:00:00:00:00")) {
            return null;
        }
        return mac;
    }

    private static String randomHex(int length) {
        StringBuilder out = new StringBuilder(length);
        while (out.length() < length) out.append(HEX.charAt(RANDOM.nextInt(HEX.length())));
        return out.toString();
    }

    private static String field(JSONObject data, String key) {
        Object value = data == null ? null : data.opt(key);
        return value instanceof String ? (String) value : null;
    }

    private static class GroupKey {
        final boolean sender;
        final String ssid, mac, psk;

        GroupKey(boolean sender, String ssid, String mac, String psk) {
            this.sender = sender;
            this.ssid = ssid;
            this.mac = mac;
            this.psk = psk;
        }

        boolean matches(WifiP2pGroup group) {
            if (group.isGroupOwner() != sender || !ssid.equals(group.getNetworkName())) return false;
            if (sender) {
                String reportedPsk = group.getPassphrase();
                return reportedPsk == null || reportedPsk.isEmpty() || psk.equals(reportedPsk);
            }
            String reportedMac = groupMac(group);
            return reportedMac == null || mac.equals(reportedMac);
        }
    }

    private static final class Attempt extends GroupKey {
        final Consumer<Group> ok;
        final Consumer<String> fail;

        Attempt(boolean sender, String ssid, String mac, String psk, Consumer<Group> ok,
                Consumer<String> fail) {
            super(sender, ssid, mac, psk);
            this.ok = ok;
            this.fail = fail;
        }
    }
}
