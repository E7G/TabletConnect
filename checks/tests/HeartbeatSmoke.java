// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
import local.tabletshare.FileTransfer;
import java.io.*;
import java.lang.reflect.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;
import javax.net.ssl.*;

/** Real loopback WSS heartbeat coverage while a separate HTTPS ZIP is still streaming. */
public class HeartbeatSmoke {
    private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();
    private static final int TIMEOUT = 10000;
    private static final int PONG_MILLIS = 750;
    private static final String SENDER = "heartbeat-sender";
    private static final String NAME = "heartbeat.bin";
    private static final byte[] PING = "during-https-download".getBytes(StandardCharsets.US_ASCII);

    // Match SplitCertificateSmoke's access to production framing and ephemeral TLS identities.
    private static Class<?> nested(String name) throws ClassNotFoundException {
        return Class.forName("local.tabletshare.FileTransfer$" + name);
    }
    private static Exception cause(InvocationTargetException e) throws Exception {
        Throwable cause = e.getCause();
        if (cause instanceof Error) throw (Error) cause;
        if (cause instanceof Exception) return (Exception) cause;
        throw new AssertionError(cause);
    }
    private static Object construct(String name, Class<?>[] types, Object... args) throws Exception {
        Constructor<?> constructor = nested(name).getDeclaredConstructor(types);
        constructor.setAccessible(true);
        try { return constructor.newInstance(args); }
        catch (InvocationTargetException e) { throw cause(e); }
    }
    private static Object call(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = (target == null ? FileTransfer.class : target.getClass()).getDeclaredMethod(name, types);
        method.setAccessible(true);
        try { return method.invoke(target, args); }
        catch (InvocationTargetException e) { throw cause(e); }
    }
    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }
    private static void check(boolean okay, String detail) {
        if (!okay) throw new AssertionError(detail);
    }
    private static void send(Object ws, String text) throws Exception {
        call(ws, "send", new Class<?>[] {String.class}, text);
    }
    private static Object message(Object ws) throws Exception {
        return construct("Message", new Class<?>[] {String.class}, call(ws, "read", new Class<?>[0]));
    }
    private static void expect(Object message, String type, String name, String id) throws Exception {
        check((Boolean) call(message, "is", new Class<?>[] {String.class, String.class}, type, name)
                && id.equals(field(message, "id")), "Unexpected control response: " + type + ":" + name);
    }
    private static long number(Object message, String key) throws Exception {
        return (Long) call(message, "number", new Class<?>[] {String.class}, key);
    }

    private enum Mode { HEARTBEAT, DISCONNECT_VALID, DISCONNECT_TRUNCATED }

    private static final class FakeSender implements AutoCloseable {
        final ServerSocket listener = new ServerSocket();
        final CompletableFuture<Void> completion = new CompletableFuture<>();
        final CompletableFuture<Void> bodyCompletion = new CompletableFuture<>();
        final CountDownLatch bodyStarted = new CountDownLatch(1);
        final String task = FileTransfer.newSessionId();
        final SSLContext tls;
        final byte[] payload, archive;
        final Mode mode;
        final Thread worker;
        volatile Thread bodyWorker;
        volatile SSLSocket control, download;
        volatile boolean bodyFinished;
        volatile long pongMillis = -1;

        FakeSender(SSLContext tls, byte[] payload, Mode mode) throws Exception {
            this.tls = tls;
            this.payload = payload;
            this.mode = mode;
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
                zip.putNextEntry(new ZipEntry("0/" + NAME));
                zip.write(payload);
                zip.closeEntry();
            }
            archive = bytes.toByteArray();
            listener.bind(new InetSocketAddress(LOOPBACK, 0));
            listener.setSoTimeout(TIMEOUT);
            worker = new Thread(() -> {
                try { serve(); completion.complete(null); }
                catch (Throwable e) { completion.completeExceptionally(e); }
            }, "heartbeat-fake-sender");
            worker.setDaemon(true);
            worker.start();
        }
        private SSLSocket accept() throws IOException {
            Socket raw = listener.accept();
            check(raw.getInetAddress().isLoopbackAddress(), "Non-loopback client");
            try {
                SSLSocket socket = (SSLSocket) tls.getSocketFactory().createSocket(
                        raw, raw.getInetAddress().getHostAddress(), raw.getPort(), true);
                socket.setUseClientMode(false);
                socket.setEnabledProtocols(new String[] {"TLSv1.2"});
                socket.setSoTimeout(TIMEOUT);
                return socket;
            } catch (IOException | RuntimeException e) { raw.close(); throw e; }
        }
        private void streamBody(SSLSocket https) {
            try (SSLSocket socket = https) {
                OutputStream out = socket.getOutputStream();
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\nContent-Length: "
                        + archive.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                int limit = mode == Mode.DISCONNECT_TRUNCATED ? archive.length / 2 : archive.length;
                // Twenty writes over about two seconds keep the HTTP body active across the pong deadline.
                int chunk = (limit + 19) / 20;
                for (int offset = 0; offset < limit; offset += chunk) {
                    if (offset != 0) Thread.sleep(100);
                    out.write(archive, offset, Math.min(chunk, limit - offset));
                    out.flush();
                    bodyStarted.countDown();
                }
                bodyFinished = true;
                bodyCompletion.complete(null);
            } catch (Throwable e) {
                bodyCompletion.completeExceptionally(e);
                bodyStarted.countDown();
            }
        }
        private void serve() throws Exception {
            try (SSLSocket socket = accept()) {
                control = socket;
                socket.startHandshake();
                InputStream in = new BufferedInputStream(socket.getInputStream());
                OutputStream out = new BufferedOutputStream(socket.getOutputStream());
                Object request = construct("Http", new Class<?>[] {InputStream.class}, in);
                check("/websocket".equals(call(request, "getTarget", new Class<?>[0])), "Wrong WSS endpoint");
                Object ws = call(null, "upgradeServer", new Class<?>[] {
                        nested("Http"), InputStream.class, OutputStream.class}, request, in, out);
                send(ws, "action:0:versionNegotiation?{\"version\":1,\"versions\":[1]}");
                Object version = message(ws);
                expect(version, "ack", "versionNegotiation", "0");
                check(number(version, "version") == 1, "Wrong negotiated version");
                send(ws, "action:1:sendRequest?{\"taskId\":\"" + task + "\",\"id\":\"" + task
                        + "\",\"senderId\":\"" + SENDER + "\",\"senderName\":\"Heartbeat fixture\","
                        + "\"fileName\":\"" + NAME + "\",\"mimeType\":\"application/octet-stream\","
                        + "\"fileCount\":1,\"totalSize\":" + payload.length + "}");
                expect(message(ws), "ack", "sendRequest", "1");
                SSLSocket https = accept();
                download = https;
                https.startHandshake();
                Object get = construct("Http", new Class<?>[] {InputStream.class},
                        new BufferedInputStream(https.getInputStream()));
                check(("/download?taskId=" + task).equals(call(get, "getTarget", new Class<?>[0])),
                        "Wrong HTTPS task endpoint");
                bodyWorker = new Thread(() -> streamBody(https), "heartbeat-slow-https");
                bodyWorker.setDaemon(true);
                bodyWorker.start();
                check(bodyStarted.await(TIMEOUT, TimeUnit.MILLISECONDS), "HTTPS body never started");
                check(!bodyFinished, "HTTPS body finished before heartbeat/disconnect");
                if (mode != Mode.HEARTBEAT) {
                    // Lose control while HTTPS is in flight; verification must still determine the result.
                    socket.close();
                    awaitBody();
                    return;
                }
                socket.setSoTimeout(PONG_MILLIS);
                long began = System.nanoTime();
                call(ws, "write", new Class<?>[] {int.class, byte[].class}, 9, PING);
                try {
                    // Ws.read intentionally consumes pong internally, so inspect the wire independently.
                    DataInputStream frame = new DataInputStream(in);
                    check(frame.readUnsignedByte() == 0x8a, "Expected a final pong frame during download");
                    check(frame.readUnsignedByte() == (0x80 | PING.length), "Pong must be masked with exact length");
                    byte[] mask = new byte[4], pong = new byte[PING.length];
                    frame.readFully(mask);
                    frame.readFully(pong);
                    for (int i = 0; i < pong.length; i++) pong[i] ^= mask[i % mask.length];
                    check(Arrays.equals(PING, pong), "Pong did not echo the ping payload");
                } catch (SocketTimeoutException e) {
                    throw new AssertionError("No pong within " + PONG_MILLIS + "ms while HTTPS ZIP is downloading", e);
                }
                long elapsed = System.nanoTime() - began;
                pongMillis = TimeUnit.NANOSECONDS.toMillis(elapsed);
                check(elapsed < TimeUnit.MILLISECONDS.toNanos(PONG_MILLIS), "Pong exceeded latency budget");
                check(!bodyFinished, "Pong arrived only after HTTPS download ended");
                socket.setSoTimeout(TIMEOUT);
                awaitBody();
                Object status = message(ws);
                expect(status, "action", "status", "99");
                check(task.equals(call(status, "task", new Class<?>[0])), "Wrong completion task");
                check(number(status, "type") == 1, "Receiver did not report verified success");
                call(status, "ack", new Class<?>[] {nested("Ws"), String.class}, ws, null);
            }
        }
        private void awaitBody() throws Exception {
            try { bodyCompletion.get(TIMEOUT, TimeUnit.MILLISECONDS); }
            catch (ExecutionException e) { throw new AssertionError("HTTPS body failed", e.getCause()); }
        }
        void await() throws Exception {
            try { completion.get(TIMEOUT * 2L, TimeUnit.MILLISECONDS); }
            catch (ExecutionException e) { throw new AssertionError("Fake sender failed", e.getCause()); }
        }
        @Override public void close() throws Exception {
            listener.close();
            if (download != null) download.close();
            if (control != null) control.close();
            worker.join(TIMEOUT);
            if (bodyWorker != null) bodyWorker.join(TIMEOUT);
            check(!worker.isAlive() && (bodyWorker == null || !bodyWorker.isAlive()), "Sender thread leaked");
        }
    }

    private static void verify(List<File> files, byte[] payload) throws Exception {
        check(files.size() == 1 && NAME.equals(files.get(0).getName()), "Wrong verified file list");
        check(Arrays.equals(payload, Files.readAllBytes(files.get(0).toPath())), "Verified file bytes differ");
    }
    private static void run(SSLContext tls, byte[] payload, Mode mode) throws Exception {
        Path destination = Files.createTempDirectory("heartbeat-smoke-");
        boolean[] offered = {false};
        try (FakeSender sender = new FakeSender(tls, payload, mode)) {
            try {
                List<File> files = FileTransfer.receive(LOOPBACK, LOOPBACK, sender.listener.getLocalPort(), null,
                        SENDER, null, true, destination.toFile(), offer -> {
                            check(!offered[0], "Repeated acceptance callback");
                            offered[0] = true;
                            check(offer.count == 1 && offer.size == payload.length && NAME.equals(offer.name),
                                    "Wrong offer metadata");
                            return true;
                        }, null);
                check(mode == Mode.HEARTBEAT, "Disconnected control unexpectedly reported confirmed success");
                verify(files, payload);
            } catch (FileTransfer.FilesSavedButUnconfirmedException e) {
                check(mode == Mode.DISCONNECT_VALID, "Unverified/truncated files reported as saved");
                verify(e.files, payload);
            } catch (IOException e) {
                if (mode != Mode.DISCONNECT_TRUNCATED) throw e;
                try (java.util.stream.Stream<Path> entries = Files.list(destination)) {
                    check(!entries.findAny().isPresent(), "Failed download published files or left staging artifacts");
                }
            }
            check(offered[0], "Acceptance callback was not reached");
            sender.await();
            System.out.println("PASS: " + (mode == Mode.HEARTBEAT
                    ? "pong in " + sender.pongMillis + "ms during slow HTTPS ZIP; status99 acknowledged; exact bytes"
                    : mode == Mode.DISCONNECT_VALID
                    ? "early WSS disconnect preserves verified files as FilesSavedButUnconfirmedException"
                    : "early WSS disconnect with truncated ZIP remains download failure and publishes no files"));
        } finally {
            // Deletion is confined to this test's freshly allocated temporary directory.
            try (java.util.stream.Stream<Path> paths = Files.walk(destination)) {
                for (Path path : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) Files.delete(path);
            }
        }
    }
    public static void main(String[] args) throws Exception {
        SSLContext tls = (SSLContext) field(construct("Identity", new Class<?>[0]), "context");
        byte[] payload = new byte[128000];
        new Random(73).nextBytes(payload);
        for (Mode mode : Mode.values()) run(tls, payload, mode);
    }
}
