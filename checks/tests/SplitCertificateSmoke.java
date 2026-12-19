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

/** Real JVM TLS regression: one loopback port, distinct WSS and HTTPS identities. */
public class SplitCertificateSmoke {
    private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();
    private static final int TIMEOUT = 10000;
    private static final String SENDER = "split-cert-sender";

    // Reuse production framing/JSON and ephemeral certificates, but script an independent sender.
    private static Class<?> nested(String name) throws ClassNotFoundException {
        return Class.forName("local.tabletshare.FileTransfer$" + name);
    }

    private static Object construct(String name, Class<?>[] types, Object... args) throws Exception {
        Constructor<?> constructor = nested(name).getDeclaredConstructor(types);
        constructor.setAccessible(true);
        try { return constructor.newInstance(args); }
        catch (InvocationTargetException e) { throw cause(e); }
    }

    private static Exception cause(InvocationTargetException e) throws Exception {
        Throwable cause = e.getCause();
        if (cause instanceof Error) throw (Error) cause;
        if (cause instanceof Exception) return (Exception) cause;
        throw new AssertionError(cause);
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
        return construct("Message", new Class<?>[] {String.class},
                call(ws, "read", new Class<?>[0]));
    }

    private static void expect(Object message, String type, String name, String id) throws Exception {
        check((Boolean) call(message, "is", new Class<?>[] {String.class, String.class}, type, name)
                && id.equals(field(message, "id")), "Unexpected control response: " + type + ":" + name);
    }

    private static long number(Object message, String key) throws Exception {
        return (Long) call(message, "number", new Class<?>[] {String.class}, key);
    }

    private static final class FakeSender implements AutoCloseable {
        final ServerSocket listener = new ServerSocket();
        final CompletableFuture<Void> completion = new CompletableFuture<>();
        final String task = FileTransfer.newSessionId();
        final SSLContext controlTls, downloadTls;
        final boolean accepted;
        final byte[][] payloads;
        final String[] names;
        volatile boolean downloadRequested;
        volatile SSLSocket control, download;
        final Thread worker;

        FakeSender(SSLContext controlTls, SSLContext downloadTls, boolean accepted,
                   String[] names, byte[][] payloads) throws IOException {
            this.controlTls = controlTls;
            this.downloadTls = downloadTls;
            this.accepted = accepted;
            this.names = names;
            this.payloads = payloads;
            listener.bind(new InetSocketAddress(LOOPBACK, 0));
            listener.setSoTimeout(TIMEOUT);
            worker = new Thread(() -> {
                try { serve(); completion.complete(null); }
                catch (Throwable e) { completion.completeExceptionally(e); }
            }, "split-certificate-fake-sender");
            worker.setDaemon(true);
            worker.start();
        }

        private SSLSocket accept(SSLContext context) throws IOException {
            Socket raw = listener.accept();
            check(raw.getInetAddress().isLoopbackAddress(), "Non-loopback client");
            try {
                SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket(
                        raw, raw.getInetAddress().getHostAddress(), raw.getPort(), true);
                socket.setUseClientMode(false);
                socket.setEnabledProtocols(new String[] {"TLSv1.2"});
                socket.setSoTimeout(TIMEOUT);
                return socket;
            } catch (IOException | RuntimeException e) { raw.close(); throw e; }
        }

        private void serve() throws Exception {
            try (SSLSocket socket = accept(controlTls)) {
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
                check(number(version, "version") == 1, "Receiver did not negotiate ordinary v1");
                long size = 0;
                for (byte[] payload : payloads) size += payload.length;
                String name = (String) call(null, "quote", new Class<?>[] {String.class}, names[0]);
                send(ws, "action:1:sendRequest?{\"taskId\":\"" + task + "\",\"id\":\"" + task
                        + "\",\"senderId\":\"" + SENDER + "\",\"senderName\":\"Split certificate fixture\","
                        + "\"fileName\":" + name + ",\"mimeType\":\"application/octet-stream\","
                        + "\"fileCount\":" + payloads.length + ",\"totalSize\":" + size + "}");
                expect(message(ws), "ack", "sendRequest", "1");
                try (SSLSocket https = accept(downloadTls)) {
                    download = https;
                    try {
                        https.startHandshake();
                        check(accepted, "Default receiver accepted the distinct download certificate");
                        Object get = construct("Http", new Class<?>[] {InputStream.class},
                                new BufferedInputStream(https.getInputStream()));
                        check(("/download?taskId=" + task).equals(call(get, "getTarget", new Class<?>[0])),
                                "Wrong HTTPS task endpoint");
                        downloadRequested = true;
                        ByteArrayOutputStream archive = new ByteArrayOutputStream();
                        try (ZipOutputStream zip = new ZipOutputStream(archive)) {
                            for (int i = 0; i < payloads.length; i++) {
                                zip.putNextEntry(new ZipEntry(i + "/" + names[i]));
                                zip.write(payloads[i]);
                                zip.closeEntry();
                            }
                        }
                        byte[] body = archive.toByteArray();
                        OutputStream response = https.getOutputStream();
                        response.write(("HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\nContent-Length: "
                                + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                        response.write(body);
                        response.flush();
                    } catch (IOException expected) {
                        // Windows may report the client's rejected handshake as a TCP reset.
                        // The receiver separately asserts the exact certificate-pin failure.
                        if (accepted) throw expected;
                    }
                }
                Object status = message(ws);
                expect(status, "action", "status", "99");
                check(task.equals(call(status, "task", new Class<?>[0])), "Wrong status task");
                check(number(status, "type") == (accepted ? 1 : 2), "Wrong transfer status");
                call(status, "ack", new Class<?>[] {nested("Ws"), String.class}, ws, null);
            }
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
            check(!worker.isAlive(), "Fake sender thread leaked");
        }
    }

    private static void run(SSLContext controlTls, SSLContext downloadTls, int mode,
                            String[] names, byte[][] payloads) throws Exception {
        Path destination = Files.createTempDirectory("split-certificate-smoke-");
        boolean[] offered = {false};
        FileTransfer.Acceptance acceptance = offer -> {
            check(!offered[0], "Repeated acceptance callback");
            offered[0] = true;
            check(!offer.authenticated && offer.count == payloads.length && offer.name.equals(names[0]),
                    "Unexpected legacy offer");
            long total = 0;
            for (byte[] payload : payloads) total += payload.length;
            check(offer.size == total, "Wrong offer size");
            return true;
        };
        try (FakeSender sender = new FakeSender(controlTls, downloadTls, mode == 2, names, payloads)) {
            try {
                List<File> files = mode == 0
                        ? FileTransfer.receive(LOOPBACK, LOOPBACK, sender.listener.getLocalPort(), null,
                                SENDER, null, true, destination.toFile(), acceptance, null)
                        : FileTransfer.receive(LOOPBACK, LOOPBACK, sender.listener.getLocalPort(), null,
                                SENDER, null, true, destination.toFile(), acceptance, null, mode == 2);
                check(mode == 2, "Split certificates accepted without opt-in");
                check(files.size() == payloads.length, "Wrong received file count");
                for (int i = 0; i < files.size(); i++) {
                    check(files.get(i).getName().equals(names[i]), "Wrong received filename");
                    check(Arrays.equals(payloads[i], Files.readAllBytes(files.get(i).toPath())), "Received bytes differ");
                }
            } catch (SSLHandshakeException expected) {
                if (mode == 2) throw expected;
                boolean mismatch = false;
                for (Throwable cause = expected; cause != null; cause = cause.getCause()) {
                    if (String.valueOf(cause.getMessage()).contains("certificate pin mismatch")) mismatch = true;
                }
                check(mismatch, "TLS failed for a reason other than the download pin mismatch");
                try (java.util.stream.Stream<Path> entries = Files.list(destination)) {
                    check(!entries.findAny().isPresent(), "Rejected transfer left files behind");
                }
            }
            check(offered[0], "Did not reach the ordinary v1 offer");
            sender.await();
            check(sender.downloadRequested == (mode == 2), "Unexpected HTTPS application request");
            System.out.println("PASS: " + (mode == 0 ? "default overload rejects download pin mismatch"
                    : mode == 1 ? "explicit false rejects download pin mismatch"
                    : "explicit legacy opt-in accepts distinct WSS/HTTPS certificates and exact ZIP bytes"));
        } finally {
            // The only deletion root is this test's freshly created temporary directory.
            try (java.util.stream.Stream<Path> paths = Files.walk(destination)) {
                for (Path path : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) Files.delete(path);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        Object wssIdentity = construct("Identity", new Class<?>[0]);
        Object httpsIdentity = construct("Identity", new Class<?>[0]);
        check(!Arrays.equals((byte[]) field(wssIdentity, "pin"), (byte[]) field(httpsIdentity, "pin")),
                "Fixture certificates must differ");
        SSLContext controlTls = (SSLContext) field(wssIdentity, "context");
        SSLContext downloadTls = (SSLContext) field(httpsIdentity, "context");
        byte[] binary = new byte[120000];
        new Random(42).nextBytes(binary);
        String[] names = {"sample.bin", "empty.txt", "unicode.txt"};
        byte[][] payloads = {binary, new byte[0], "Exact UTF-8 bytes: \u4f60\u597d\n".getBytes(StandardCharsets.UTF_8)};
        for (int mode = 0; mode < 3; mode++) run(controlTls, downloadTls, mode, names, payloads);
    }
}
