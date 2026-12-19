// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.*;
import java.util.*;
import java.util.function.Consumer;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.*;

/** BLE discovery and Wi-Fi Direct rendezvous only. Callbacks run on the main looper. */
@SuppressLint("MissingPermission") // Runtime permissions are requested by the owning activity.
public final class NearbyRadio {
    public interface Listener {
        void peer(BluetoothDevice device, String name, boolean supports5GHz);
        void incoming(JSONObject offer);
        void status(String message);
    }
    private static final String BASE = "-0000-1000-8000-00805f9b34fb";
    private static final ParcelUuid DISCOVERY = ParcelUuid.fromString("00003331-0000-1000-8000-008123456789");
    private static final UUID SERVICE = UUID.fromString("00009955" + BASE),
            STATUS = UUID.fromString("00009954" + BASE), OFFER = UUID.fromString("00009953" + BASE);
    private static final int OK = BluetoothGatt.GATT_SUCCESS, FAIL = BluetoothGatt.GATT_FAILURE, MAX = 512;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context context;
    private final BluetoothManager manager;
    private final Listener listener;
    private final int id = new SecureRandom().nextInt(65536);
    private ScanCallback scanning;
    private BluetoothLeScanner scanner;
    private Receiver receiver;
    private Client client;

    public NearbyRadio(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = Objects.requireNonNull(listener);
        manager = this.context.getSystemService(BluetoothManager.class);
    }
    private BluetoothAdapter adapter() {
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null || !adapter.isEnabled()) throw new IllegalStateException("Bluetooth unavailable or disabled");
        return adapter;
    }
    private static String problem(Exception e) {
        if (e instanceof SecurityException) return "Bluetooth permission denied";
        // Do not expose arbitrary JSON/crypto exception messages containing Wi-Fi credentials.
        return e instanceof IllegalStateException ? e.getMessage() : e.getClass().getSimpleName();
    }
    public void startScan() { main.post(() -> {
        if (scanning != null) return;
        try {
            scanner = adapter().getBluetoothLeScanner();
            if (scanner == null) throw new IllegalStateException("BLE scanner unavailable");
            scanning = new ScanCallback() {
                @Override public void onScanFailed(int error) { main.post(() -> {
                    if (scanning == this) { scanning = null; scanner = null; listener.status("BLE scan failed: " + error); }
                }); }
                @Override public void onScanResult(int type, ScanResult r) { main.post(() -> {
                    if (scanning != this || r == null || r.getScanRecord() == null) return;
                    ScanRecord record = r.getScanRecord();
                    byte[] data = null;
                    for (Map.Entry<ParcelUuid,byte[]> entry : record.getServiceData().entrySet())
                        if (entry.getValue()!=null&&entry.getValue().length==27&&entry.getKey().getUuid().toString().endsWith(BASE)) {data=entry.getValue();break;}
                    if (data == null) return;
                    int end = 10; while (end < 26 && data[end] != 0) end++;
                    String name = new String(data, 10, end - 10, StandardCharsets.UTF_8);
                    if (name.endsWith("\t")) name = name.substring(0, name.length()-1) + "...";
                    boolean five = false;
                    for (Map.Entry<ParcelUuid,byte[]> entry : record.getServiceData().entrySet()) {
                        UUID u = entry.getKey().getUuid();
                        if (entry.getValue().length == 6 && u.toString().endsWith(BASE))
                            five |= ((u.getMostSignificantBits() >>> 40) & 255) == 1;
                    }
                    listener.peer(r.getDevice(), name.isEmpty() ? "Nearby device" : name, five);
                }); }
            };
            scanner.startScan(Collections.singletonList(new ScanFilter.Builder().setServiceUuid(DISCOVERY).build()),
                    new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanning);
            listener.status("Scanning for nearby devices");
        } catch (Exception e) { scanning = null; scanner = null; listener.status(problem(e)); }
    }); }

    public void startReceive() { main.post(() -> {
        if (receiver != null) return;
        try { Receiver r = new Receiver(); receiver = r; r.open(); }
        catch (Exception e) { if (receiver != null) receiver.close(); listener.status(problem(e)); }
    }); }
    public void stop() { main.post(() -> {
        if (scanner != null && scanning != null) try { scanner.stopScan(scanning); } catch (RuntimeException ignored) {}
        scanner = null; scanning = null;
        if (receiver != null) receiver.close();
        if (client != null) client.finish("BLE offer cancelled");
    }); }

    /** Null callback result means the peer acknowledged the GATT write, not that it accepted a transfer. */
    public void offer(BluetoothDevice device, JSONObject offer, Consumer<String> callback) {
        Objects.requireNonNull(callback);
        final String snapshot = offer == null ? "" : offer.toString();
        main.post(() -> {
            if (client != null) { callback.accept("A BLE offer is already in progress"); return; }
            try {
                adapter(); JSONObject p = new JSONObject(snapshot); validate(p);
                if (p.isNull("id")) p.put("id", String.format(Locale.ROOT, "%04x", id));
                Client c = new Client(p, callback); client = c;
                c.gatt = device.connectGatt(context, false, c, BluetoothDevice.TRANSPORT_LE);
                if (c.gatt == null) throw new IllegalStateException("GATT connection unavailable");
                main.postDelayed(c.timeout, 20000);
            } catch (Exception e) { if (client != null) client.finish(problem(e)); else callback.accept(problem(e)); }
        });
    }

    private static void validate(JSONObject p) throws Exception {
        int port = p.getInt("port");
        if (port < 1 || port > 65535) throw new IllegalStateException("Invalid offer port");
        for (String f : new String[]{"ssid", "psk", "mac"}) {
            Object value = p.get(f);
            if (!(value instanceof String) || ((String)value).isEmpty()) throw new IllegalStateException("Incomplete Wi-Fi Direct offer");
        }
        if (!p.getString("mac").matches("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}")) throw new IllegalStateException("Invalid group owner MAC");
    }
    private static KeyPair keyPair() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1")); return gen.generateKeyPair();
    }
    private static String publicKey(KeyPair k) { return Base64.getEncoder().encodeToString(k.getPublic().getEncoded()); }
    // Fixed IV and separately encoded fields are legacy wire requirements, not authenticated encryption.
    private static void transform(JSONObject p, KeyPair local, String remote, boolean encrypt) throws Exception {
        PublicKey peer = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(remote)));
        KeyAgreement agreement = KeyAgreement.getInstance("ECDH"); agreement.init(local.getPrivate()); agreement.doPhase(peer, true);
        SecretKeySpec key = new SecretKeySpec(agreement.generateSecret(), "AES");
        IvParameterSpec iv = new IvParameterSpec("0102030405060708".getBytes(StandardCharsets.US_ASCII));
        for (String field : new String[]{"ssid", "psk", "mac"}) {
            Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
            cipher.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, key, iv);
            String v = p.getString(field);
            byte[] result = cipher.doFinal(encrypt ? v.getBytes(StandardCharsets.UTF_8) : Base64.getDecoder().decode(v));
            p.put(field, encrypt ? Base64.getEncoder().encodeToString(result) : new String(result, StandardCharsets.UTF_8));
        }
        if (encrypt) p.put("key", publicKey(local)); else p.remove("key");
    }
    private static byte[] bytes(JSONObject value) { return value.toString().getBytes(StandardCharsets.UTF_8); }
    private interface Step { void run() throws Exception; }
    private final class Client extends BluetoothGattCallback {
        final JSONObject offer; final Consumer<String> callback;
        String phase = "连接";
        final Runnable timeout = () -> finish("蓝牙邀请超时：" + phase);
        boolean discoveryStarted;
        BluetoothGattCharacteristic peerStatus;
        boolean statusReadStarted;
        BluetoothGatt gatt; BluetoothGattCharacteristic out;
        void phase(String value) { phase = value; listener.status("发送蓝牙握手：" + value); }
        Client(JSONObject p, Consumer<String> cb) { offer = p; callback = cb; }
        void finish(String result) {
            if (client != this) return;
            client = null; main.removeCallbacks(timeout);
            if (gatt != null) { try { gatt.disconnect(); } catch (RuntimeException ignored) {} try { gatt.close(); } catch (RuntimeException ignored) {} }
            callback.accept(result);
        }
        void step(int status, Step op) { main.post(() -> {
            if (client != this) return;
            if (status != OK) { finish("GATT error " + status); return; }
            try { op.run(); } catch (Exception e) { finish(problem(e)); }
        }); }
        void discover() {
            if (discoveryStarted) return;
            discoveryStarted = true;
            phase("发现服务");
            if (!gatt.discoverServices()) finish("Cannot discover GATT services");
        }
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int state) { step(status, () -> {
            if (state == BluetoothProfile.STATE_CONNECTED) {
                discover();
            }
            else if (state == BluetoothProfile.STATE_DISCONNECTED) finish("Peer disconnected");
        }); }
        @Override public void onMtuChanged(BluetoothGatt g, int mtu, int status) { step(OK, this::readStatus); }
        void readStatus() {
            if (statusReadStarted || peerStatus == null) return;
            statusReadStarted = true;
            phase("读取手机状态");
            if (!gatt.readCharacteristic(peerStatus)) finish("Cannot read peer status");
        }
        @Override public void onServicesDiscovered(BluetoothGatt g, int status) { step(status, () -> {
            BluetoothGattService s = g.getService(SERVICE);
            if (s == null || s.getCharacteristic(STATUS) == null || (out = s.getCharacteristic(OFFER)) == null)
                throw new IllegalStateException("Peer has no compatible GATT service");
            peerStatus = s.getCharacteristic(STATUS);
            phase("协商 MTU");
            if (!g.requestMtu(517)) readStatus();
        }); }
        @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            byte[] raw = c.getValue(); final byte[] v = raw == null ? null : raw.clone();
            step(status, () -> {
                if (!STATUS.equals(c.getUuid()) || v == null || v.length > MAX) throw new IllegalStateException("Invalid peer status");
                JSONObject info = new JSONObject(new String(v, StandardCharsets.UTF_8));
                if (info.getInt("state") != 0) throw new IllegalStateException("Peer is busy");
                offer.remove("key");
                if (!info.isNull("key")) transform(offer, keyPair(), info.getString("key"), true);
                byte[] payload = bytes(offer);
                if (payload.length > MAX) throw new IllegalStateException("Offer exceeds GATT size limit");
                out.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT); out.setValue(payload);
                phase("写入邀请");
                if (!g.writeCharacteristic(out)) finish("Cannot write BLE offer");
            });
        }
        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            step(status, () -> { if (OFFER.equals(c.getUuid())) finish(null); });
        }
    }

    private final class Receiver extends BluetoothGattServerCallback {
        final KeyPair keys; final byte[] status;
        final Map<BluetoothDevice,byte[]> prepared = new HashMap<>();
        BluetoothGattServer server; BluetoothLeAdvertiser advertiser;
        final AdvertiseCallback advertising = new AdvertiseCallback() {
            @Override public void onStartSuccess(AdvertiseSettings settings) { main.post(() -> {
                if (receiver == Receiver.this) listener.status("等待接收：" + ShareDeviceSettings.load(context).name);
            }); }
            @Override public void onStartFailure(int code) { main.post(() -> {
                if (receiver == Receiver.this) { close(); listener.status("BLE advertising failed: " + code); }
            }); }
        };
        Receiver() throws Exception {
            keys = keyPair();
            status = bytes(new JSONObject().put("state", 0).put("key", publicKey(keys)).put("mac", "02:00:00:00:00:00"));
        }
        void open() {
            advertiser = adapter().getBluetoothLeAdvertiser();
            if (advertiser == null) throw new IllegalStateException("BLE advertising unavailable");
            server = manager.openGattServer(context, this);
            BluetoothGattService s = new BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);
            s.addCharacteristic(new BluetoothGattCharacteristic(STATUS, BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ));
            s.addCharacteristic(new BluetoothGattCharacteristic(OFFER, BluetoothGattCharacteristic.PROPERTY_WRITE, BluetoothGattCharacteristic.PERMISSION_WRITE));
            if (server == null || !server.addService(s)) throw new IllegalStateException("Cannot register GATT service");
        }
        @Override public void onServiceAdded(int code, BluetoothGattService s) { main.post(() -> {
            if (receiver != this) return;
            try {
                if (code != OK) throw new IllegalStateException("GATT registration failed: " + code);
                byte[] header = {(byte)(id >>> 8), (byte)id, 0, 0, 0, 0};
                ShareDeviceProfile profile=ShareDeviceSettings.load(context);
                byte[] details = profile.details(id);
                // Device code and brand are display metadata; transport capability flags remain unchanged.
                AdvertiseData adv = new AdvertiseData.Builder().addServiceUuid(DISCOVERY)
                        .addServiceData(ParcelUuid.fromString(profile.brandService()), header).build();
                AdvertiseData rsp = new AdvertiseData.Builder().addServiceData(ParcelUuid.fromString(profile.modelService()), details).build();
                advertiser.startAdvertising(new AdvertiseSettings.Builder().setConnectable(true)
                        .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY).build(), adv, rsp, advertising);
            } catch (Exception e) { close(); listener.status(problem(e)); }
        }); }
        void close() {
            receiver = null; prepared.clear();
            if (advertiser != null) try { advertiser.stopAdvertising(advertising); } catch (RuntimeException ignored) {}
            if (server != null) try { server.close(); } catch (RuntimeException ignored) {}
        }
        void reply(BluetoothDevice d, int req, int code, int offset, byte[] value) {
            try { server.sendResponse(d, req, code, offset, value); } catch (RuntimeException e) { listener.status(problem(e)); }
        }
        @Override public void onCharacteristicReadRequest(BluetoothDevice d, int req, int off, BluetoothGattCharacteristic c) { main.post(() -> {
            if (receiver != this) return;
            if (!STATUS.equals(c.getUuid())) reply(d, req, BluetoothGatt.GATT_READ_NOT_PERMITTED, off, null);
            else if (off < 0 || off > status.length) reply(d, req, BluetoothGatt.GATT_INVALID_OFFSET, off, null);
            else reply(d, req, OK, off, Arrays.copyOfRange(status, off, status.length));
        }); }
        JSONObject parse(byte[] v) throws Exception {
            JSONObject p = new JSONObject(new String(v, StandardCharsets.UTF_8));
            if (!p.isNull("key")) transform(p, keys, p.getString("key"), false);
            validate(p); return p;
        }
        @Override public void onCharacteristicWriteRequest(BluetoothDevice d, int req, BluetoothGattCharacteristic c,
                boolean prepare, boolean respond, int off, byte[] fragment) {
            final byte[] v = fragment == null || fragment.length > MAX ? null : fragment.clone();
            main.post(() -> {
                if (receiver != this) return;
                JSONObject pending = null; int code = OK;
                byte[] prev = prepared.get(d); int length = prev == null ? 0 : prev.length;
                if (!OFFER.equals(c.getUuid())) code = BluetoothGatt.GATT_WRITE_NOT_PERMITTED;
                else if (v == null || off < 0 || off > MAX - v.length) code = BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH;
                else if (off != (prepare ? length : 0)) code = BluetoothGatt.GATT_INVALID_OFFSET;
                else if (prepare) {
                    if (prev == null && prepared.size() >= 8) code = FAIL;
                    else {
                        byte[] next = prev == null ? new byte[v.length] : Arrays.copyOf(prev, length + v.length);
                        System.arraycopy(v, 0, next, off, v.length); prepared.put(d, next);
                    }
                } else try { pending = parse(v); } catch (Exception e) { code = FAIL; listener.status("蓝牙邀请解析失败："+problem(e)); }
                if (code != OK || !prepare) prepared.remove(d);
                if (respond) reply(d, req, code, off, prepare && code == OK ? v : null);
                if (pending != null) { listener.status("已收到有效蓝牙连接邀请"); listener.incoming(pending); }
            });
        }
        @Override public void onExecuteWrite(BluetoothDevice d, int req, boolean execute) { main.post(() -> {
            if (receiver != this) return;
            byte[] v = prepared.remove(d); JSONObject p = null; int code = OK;
            if (execute) try { if (v == null) code = FAIL; else p = parse(v); } catch (Exception e) { code = FAIL; }
            reply(d, req, code, 0, null);
            if (p != null) { listener.status("已收到有效蓝牙连接邀请"); listener.incoming(p); }
        }); }
        @Override public void onConnectionStateChange(BluetoothDevice d, int code, int state) { main.post(() -> {
            if (receiver != this) return;
            if (state == BluetoothProfile.STATE_CONNECTED) listener.status("附近设备已建立蓝牙连接，等待邀请");
            if (state == BluetoothProfile.STATE_DISCONNECTED) {prepared.remove(d);listener.status("附近设备蓝牙连接已断开，状态码："+code);}
        }); }
    }
}
