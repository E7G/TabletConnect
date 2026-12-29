// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.*;
import java.security.cert.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;
import javax.net.ssl.*;

/** One-shot file transport. Call from a worker, use an app-controlled receive directory. */
public final class FileTransfer {
    private FileTransfer() {}
    private static final int IO_TIMEOUT = 20000, OFFER_TIMEOUT = 90000;
    private static final int MAX_HEAD = 16384, MAX_FRAME = 32768, MAX_FILES = 256;
    private static final long MAX_BYTES = 16L * 1024 * 1024 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Progress NO_PROGRESS = (bytes, total) -> {};

    public interface Opener { InputStream open() throws IOException; }
    public interface Acceptance { boolean accept(Offer offer); }
    /** Publish verified files to their final destination before telling the sender success. */
    public interface Commit { void save(List<File> verifiedFiles) throws IOException; }
    public interface Progress {
        void onProgress(long bytes, long total);
        /** Optional diagnostic milestones; byte progress alone does not imply sender confirmation. */
        default void onStage(String stage) {}
    }
    private static void stage(Progress progress, String message) {
        // Diagnostics must never change the transfer outcome.
        try { progress.onStage(message); } catch (RuntimeException ignored) {}
    }

    public static final class Source {
        public final String name, mimeType;
        public final long size;
        private final Opener opener;
        public Source(String name, String mimeType, long size, Opener opener) {
            this.name = name;
            this.mimeType = mimeType == null ? "application/octet-stream" : mimeType;
            this.size = size;
            this.opener = Objects.requireNonNull(opener);
        }
        public InputStream openStream() throws IOException { return opener.open(); }
    }

    public static final class Offer {
        public final String sessionId, displayName, name, mimeType;
        public final int count;
        public final long size;
        /** False for unpinned legacy sessions: encryption does not verify sender identity. */
        public final boolean authenticated;
        Offer(String sessionId, String displayName, String name, String mimeType,
                      int count, long size, boolean authenticated) {
            this.sessionId = sessionId;
            this.displayName = displayName;
            this.name = name;
            this.mimeType = mimeType;
            this.count = count;
            this.size = size;
            this.authenticated = authenticated;
        }
    }

    private static IOException invalid(String detail) { return new IOException(detail); }
    private static void check(boolean ok, String detail) throws IOException {
        if (!ok) throw invalid(detail);
    }

    private static byte[] digest(String algorithm, byte[] data) throws IOException {
        try { return MessageDigest.getInstance(algorithm).digest(data); }
        catch (GeneralSecurityException e) { throw new IOException(e); }
    }

    private static byte[] fingerprint(X509Certificate certificate) throws IOException {
        try { return digest("SHA-256", certificate.getEncoded()); }
        catch (CertificateEncodingException e) { throw new IOException(e); }
    }

    private static final class Identity {
        final SSLContext context;
        final byte[] pin;
        Identity() throws IOException {
            char[] password = new char[32];
            Arrays.fill(password, 'x'); // Protects no persisted data; the keystore is in memory only.
            try {
                KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
                generator.initialize(2048, RANDOM);
                KeyPair pair = generator.generateKeyPair();
                byte[] alg = der(0x30, der(6, new byte[] {42, (byte)134, 72, (byte)134, (byte)247,
                        13, 1, 1, 11}), der(5)); // sha256WithRSAEncryption
                byte[] subject = der(0x30, der(0x31, der(0x30, der(6, new byte[] {85, 4, 3}),
                        der(12, ascii("TabletShare ephemeral")))));
                byte[] serial = new byte[16];
                RANDOM.nextBytes(serial);
                serial[0] = (byte)((serial[0] & 0x7f) | 1);
                long now = System.currentTimeMillis();
                byte[] tbs = der(0x30, der(2, serial), alg, subject,
                        der(0x30, certTime(now - 300000), certTime(now + 86400000)),
                        subject, pair.getPublic().getEncoded());
                Signature signature = Signature.getInstance("SHA256withRSA");
                signature.initSign(pair.getPrivate(), RANDOM);
                signature.update(tbs);
                byte[] encoded = der(0x30, tbs, alg, der(3, new byte[] {0}, signature.sign()));
                X509Certificate certificate = (X509Certificate) CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(encoded));
                pin = fingerprint(certificate);
                KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
                store.load(null, password);
                store.setKeyEntry("transfer", pair.getPrivate(), password,
                        new java.security.cert.Certificate[] {certificate});
                KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                factory.init(store, password);
                context = SSLContext.getInstance("TLS");
                context.init(factory.getKeyManagers(), null, RANDOM);
            } catch (GeneralSecurityException e) { throw new IOException("Cannot generate transfer TLS identity", e); }
            finally { Arrays.fill(password, '\0'); }
        }
    }

    private static byte[] certTime(long millis) {
        SimpleDateFormat format = new SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return der(24, ascii(format.format(new Date(millis))));
    }

    private static byte[] der(int tag, byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int length = 0;
        for (byte[] part : parts) length += part.length;
        out.write(tag);
        if (length < 128) out.write(length);
        else if (length < 256) { out.write(0x81); out.write(length); }
        else { out.write(0x82); out.write(length >>> 8); out.write(length); }
        for (byte[] part : parts) out.write(part, 0, part.length);
        return out.toByteArray();
    }

    private static SSLContext receiverTls(final byte[] expected, boolean legacy) throws IOException {
        check(expected == null ? legacy : expected.length == 32,
                "An authenticated certificate pin or explicit legacy TLS consent is required");
        final byte[] pin = expected == null ? null : expected.clone();
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[] {new X509TrustManager() {
                @Override public void checkServerTrusted(X509Certificate[] chain, String authType)
                        throws CertificateException {
                    if (chain == null || chain.length == 0) throw new CertificateException("Missing peer certificate");
                    try {
                        if (pin != null && !MessageDigest.isEqual(pin, fingerprint(chain[0]))) {
                            throw new CertificateException("Transfer certificate pin mismatch");
                        }
                    } catch (IOException e) { throw new CertificateException(e); }
                    // Unpinned mode is confined to a single negotiated endpoint and first connection.
                }
                @Override public void checkClientTrusted(X509Certificate[] chain, String authType)
                        throws CertificateException { throw new CertificateException("Not a server trust manager"); }
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }}, RANDOM);
            return context;
        } catch (GeneralSecurityException e) { throw new IOException(e); }
    }

    private static String[] tlsProtocols(String[] supported) throws IOException {
        List<String> entries = new ArrayList<>();
        for (String protocol : supported) {
            if ("TLSv1.3".equals(protocol) || "TLSv1.2".equals(protocol)) entries.add(protocol);
        }
        check(!entries.isEmpty(), "TLS 1.2 or newer is required");
        return entries.toArray(new String[0]);
    }

    private static SSLSocket dial(SSLContext tls, InetAddress local, InetAddress peer, int port)
            throws IOException {
        SSLSocket socket = (SSLSocket) tls.getSocketFactory().createSocket();
        boolean okay = false;
        try {
            socket.setEnabledProtocols(tlsProtocols(socket.getSupportedProtocols()));
            socket.bind(new InetSocketAddress(local, 0));
            socket.connect(new InetSocketAddress(peer, port), IO_TIMEOUT);
            socket.setSoTimeout(IO_TIMEOUT);
            socket.startHandshake();
            okay = true;
            return socket;
        } finally { if (!okay) socket.close(); }
    }

    private static byte[] ascii(String s) { return s.getBytes(StandardCharsets.US_ASCII); }
    private static void text(OutputStream out, String s) throws IOException { out.write(ascii(s)); }
    private static int octet(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) throw new EOFException("Peer disconnected");
        return b;
    }

    private static String line(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (;;) {
            int b = octet(in);
            if (b == '\r') {
                check(octet(in) == '\n', "Invalid HTTP line ending");
                return out.toString("US-ASCII");
            }
            check(out.size() < limit && (b == '\t' || (b >= 32 && b < 127)), "Invalid or oversized HTTP line");
            out.write(b);
        }
    }

    private static final class Http {
        final String start;
        final Map<String, String> fields = new HashMap<>();
        Http(InputStream in) throws IOException {
            start = line(in, 4096);
            int total = start.length() + 2;
            for (int i = 0; i < 64; i++) {
                String field = line(in, Math.min(4096, MAX_HEAD - total));
                total += field.length() + 2;
                check(total <= MAX_HEAD, "HTTP header too large");
                if (field.isEmpty()) return;
                int colon = field.indexOf(':');
                check(colon > 0 && field.substring(0, colon).matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+"),
                        "Invalid HTTP header");
                String key = field.substring(0, colon).toLowerCase(Locale.ROOT);
                check(fields.put(key, field.substring(colon + 1).trim()) == null, "Duplicate HTTP header");
            }
            throw invalid("Too many HTTP headers");
        }
        String get(String key) { return fields.get(key); }
        boolean hasToken(String name, String value) {
            String s = get(name);
            if (s != null) for (String part : s.split(",")) if (value.equalsIgnoreCase(part.trim())) return true;
            return false;
        }
        boolean status(int code) { return start.matches("HTTP/1\\.[01] " + code + "(?: .*)?"); }
        String getTarget() throws IOException {
            String[] parts = start.split(" ", -1);
            check(parts.length == 3 && "GET".equals(parts[0]) && "HTTP/1.1".equals(parts[2])
                    && parts[1].startsWith("/") && !parts[1].startsWith("//"), "Invalid request");
            check(get("transfer-encoding") == null
                    && (get("content-length") == null || "0".equals(get("content-length"))), "Unexpected request body");
            return parts[1];
        }
    }

    private static String host(InetAddress peer, int port) {
        String name = peer.getHostAddress();
        int percent = name.indexOf('%');
        if (percent != -1) name = name.substring(0, percent);
        return (name.contains(":") ? "[" + name + "]" : name) + ":" + port;
    }

    private static String webSocketAccept(String key) throws IOException {
        return Base64.getEncoder().encodeToString(digest("SHA-1",
                ascii(key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")));
    }

    private static final class Ws {
        final InputStream in;
        final OutputStream out;
        final boolean client;
        Ws(InputStream in, OutputStream out, boolean client) { this.in = in; this.out = out; this.client = client; }
        synchronized void write(int opcode, byte[] data) throws IOException {
            out.write(0x80 | opcode);
            int mask = client ? 0x80 : 0;
            if (data.length < 126) out.write(mask | data.length);
            else { out.write(mask | 126); out.write(data.length >>> 8); out.write(data.length); }
            if (client) {
                byte[] key = new byte[4];
                RANDOM.nextBytes(key);
                out.write(key);
                byte[] masked = data.clone();
                for (int i = 0; i < masked.length; i++) masked[i] ^= key[i % 4];
                out.write(masked);
            } else out.write(data);
            out.flush();
        }
        void send(String message) throws IOException {
            byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
            check(bytes.length <= MAX_FRAME, "WebSocket message too large");
            write(1, bytes);
        }
        String read() throws IOException {
            ByteArrayOutputStream message = new ByteArrayOutputStream();
            boolean fragmented = false;
            for (int frames = 0; frames < 128; frames++) {
                int first = octet(in), second = octet(in), op = first & 15;
                boolean fin = (first & 128) != 0, masked = (second & 128) != 0;
                check((first & 0x70) == 0 && masked != client, "Invalid WebSocket frame");
                int len = second & 127;
                if (len == 126) {
                    len = (octet(in) << 8) | octet(in);
                    check(len >= 126, "Invalid WebSocket length");
                } else check(len != 127, "WebSocket frame too large");
                check(len <= MAX_FRAME && (op < 8 || (fin && len <= 125)), "WebSocket frame too large");
                DataInputStream data = new DataInputStream(in);
                byte[] key = new byte[4], bytes = new byte[len];
                if (masked) data.readFully(key);
                data.readFully(bytes);
                if (masked) for (int i = 0; i < len; i++) bytes[i] ^= key[i % 4];
                if (op == 8) { write(8, bytes); throw new EOFException("Peer ended transfer"); }
                if (op == 9) { write(10, bytes); continue; }
                if (op == 10) continue;
                check(op == (fragmented ? 0 : 1), "Expected WebSocket text message");
                check(message.size() + len <= MAX_FRAME, "WebSocket message too large");
                message.write(bytes);
                if (fin) return StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(message.toByteArray())).toString();
                fragmented = true;
            }
            throw invalid("Too many WebSocket frames");
        }
    }

    private static Ws upgradeServer(Http request, InputStream in, OutputStream out) throws IOException {
        String key = request.get("sec-websocket-key");
        check(request.hasToken("upgrade", "websocket") && request.hasToken("connection", "upgrade")
                && "13".equals(request.get("sec-websocket-version")) && key != null
                && key.matches("[A-Za-z0-9+/]{22}==") && Base64.getDecoder().decode(key).length == 16,
                "Invalid WebSocket handshake");
        text(out, "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + webSocketAccept(key) + "\r\n\r\n");
        out.flush();
        return new Ws(in, out, false);
    }

    private static Ws upgradeClient(SSLSocket socket, String host, String path) throws IOException {
        byte[] nonce = new byte[16];
        RANDOM.nextBytes(nonce);
        String key = Base64.getEncoder().encodeToString(nonce);
        InputStream in = new BufferedInputStream(socket.getInputStream());
        OutputStream out = new BufferedOutputStream(socket.getOutputStream());
        text(out, "GET " + path + " HTTP/1.1\r\nHost: " + host + "\r\nUpgrade: websocket\r\n"
                + "Connection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: " + key + "\r\n\r\n");
        out.flush();
        Http response = new Http(in);
        check(response.status(101) && response.hasToken("upgrade", "websocket")
                && response.hasToken("connection", "upgrade")
                && webSocketAccept(key).equals(response.get("sec-websocket-accept"))
                && response.get("sec-websocket-extensions") == null, "Invalid WebSocket upgrade response");
        return new Ws(in, out, true);
    }

    /** A capability to share only via the user-selected peer's negotiation channel. */
    public static String newSessionId() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    public static final class RejectedException extends IOException {
        private static final long serialVersionUID = 1L;
        private RejectedException(String message) { super(message); }
    }

    /** Verified files remain available even though the sender did not acknowledge completion. */
    public static final class FilesSavedButUnconfirmedException extends IOException {
        private static final long serialVersionUID = 1L;
        public final List<File> files;
        private FilesSavedButUnconfirmedException(List<File> files, IOException cause) {
            super("Files were saved and verified, but sender completion was not confirmed", cause);
            this.files = Collections.unmodifiableList(new ArrayList<>(files));
        }
    }

    private static boolean validId(String id) {
        return id != null && id.matches("[A-Za-z0-9_-]{1,128}");
    }

    // Exclude separators, controls, deceptive formatting and cross-platform special names.
    static boolean safeName(String name) {
        if (name == null || name.isEmpty() || name.length() > 240 || !name.equals(name.trim())
                || name.endsWith(".") || name.getBytes(StandardCharsets.UTF_8).length > 240
                || name.matches("(?i)(CON|PRN|AUX|NUL|COM[1-9\u00b9\u00b2\u00b3]|LPT[1-9\u00b9\u00b2\u00b3])(?:\\..*)?")) return false;
        for (int i = 0; i < name.length();) {
            int cp = name.codePointAt(i);
            if (Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT
                    || Character.getType(cp) == Character.SURROGATE || "/\\:<>\"|?*".indexOf(cp) >= 0) return false;
            i += Character.charCount(cp);
        }
        return true;
    }

    private static boolean safeLabel(String s, int max) {
        if (s == null || s.isEmpty() || s.length() > max || s.trim().isEmpty()) return false;
        for (int i = 0; i < s.length();) {
            int cp = s.codePointAt(i);
            if (Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT
                    || Character.getType(cp) == Character.SURROGATE) return false;
            i += Character.charCount(cp);
        }
        return true;
    }

    private static boolean validEndpoint(InetAddress address) {
        return address != null && !address.isAnyLocalAddress() && !address.isMulticastAddress();
    }

    private static String quote(String s) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else if (c < 32 || c == 0x2028 || c == 0x2029) {
                out.append(String.format(Locale.ROOT, "\\u%04x", (int)c));
            } else out.append(c);
        }
        return out.append('"').toString();
    }

    private static final class Message {
        final String type, name, id;
        final Map<String, Object> fields;
        Message(String message) throws IOException {
            int q = message.indexOf('?');
            String[] words = (q == -1 ? message : message.substring(0, q)).split(":", -1);
            check(words.length == 3 && (words[0].equals("ack") || words[0].equals("action"))
                    && words[1].matches("[0-9]{1,9}") && words[2].matches("[A-Za-z][A-Za-z0-9_]{0,63}"),
                    "Invalid transfer control message");
            type = words[0];
            id = words[1];
            name = words[2];
            fields = q < 0 ? Collections.emptyMap() : new Json(message.substring(q + 1)).object();
        }
        boolean is(String kind, String verb) { return type.equals(kind) && name.equalsIgnoreCase(verb); }
        String str(String key) throws IOException {
            Object val = fields.get(key);
            check(val instanceof String, "Missing or invalid transfer field: " + key);
            return (String)val;
        }
        long number(String key) throws IOException {
            Object val = fields.get(key);
            check(val instanceof Long, "Missing or invalid transfer field: " + key);
            return (Long)val;
        }
        String task() throws IOException {
            String taskId = fields.containsKey("taskId") ? str("taskId") : str("id");
            check(validId(taskId) && (!fields.containsKey("id") || taskId.equals(str("id"))), "Invalid task ID");
            return taskId;
        }
        void ack(Ws ws, String fields) throws IOException {
            ws.send("ack:" + id + ":" + name + (fields == null ? "" : "?" + fields));
        }
    }

    /** Reuse the strict parser for small UTF-8 control replies on other Lyra services. */
    public static Map<String,Object> controlObject(byte[] packet) throws IOException {
        check(packet != null && packet.length > 0 && packet.length <= MAX_HEAD, "Invalid control message length");
        return new Json(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(packet)).toString()).object();
    }

    /** Strict, bounded JSON for control metadata, including safe skipping of extension fields. */
    private static final class Json {
        final String s;
        int i, values;
        Json(String s) { this.s = s; }
        @SuppressWarnings("unchecked") Map<String, Object> object() throws IOException {
            Object root = value(0);
            white();
            check(i == s.length() && root instanceof Map, "Expected JSON object");
            return (Map<String, Object>)root;
        }
        private void white() { while (i < s.length() && " \r\n\t".indexOf(s.charAt(i)) >= 0) i++; }
        private boolean eat(char c) { white(); if (i < s.length() && s.charAt(i) == c) { i++; return true; } return false; }
        private void expect(char c) throws IOException { check(eat(c), "Malformed JSON"); }
        private boolean take(String word) {
            if (!s.startsWith(word, i)) return false;
            i += word.length();
            return true;
        }
        private Object value(int depth) throws IOException {
            white();
            check(depth <= 12 && ++values <= 512 && i < s.length(), "JSON nesting or size limit exceeded");
            char c = s.charAt(i);
            if (c == '"') return string();
            if (eat('{')) {
                Map<String, Object> map = new HashMap<>();
                if (eat('}')) return map;
                do {
                    white();
                    String key = string();
                    check(!map.containsKey(key), "Duplicate JSON key");
                    expect(':');
                    map.put(key, value(depth + 1));
                } while (eat(','));
                expect('}');
                return map;
            }
            if (eat('[')) {
                List<Object> list = new ArrayList<>();
                if (eat(']')) return list;
                do { list.add(value(depth + 1)); } while (eat(','));
                expect(']');
                return list;
            }
            if (take("true")) return Boolean.TRUE;
            if (take("false")) return Boolean.FALSE;
            if (take("null")) return null;
            int start = i;
            if (c == '-') i++;
            check(i < s.length() && digit(s.charAt(i)), "Malformed JSON value");
            if (s.charAt(i) == '0') i++;
            else digits();
            boolean whole = true;
            if (i < s.length() && s.charAt(i) == '.') { i++; digits(); whole = false; }
            if (i < s.length() && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
                i++;
                if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) i++;
                digits();
                whole = false;
            }
            if (!whole) return Boolean.FALSE; // Extension fields may contain real numbers; protocol integers may not.
            try { return Long.parseLong(s.substring(start, i)); }
            catch (NumberFormatException e) { throw invalid("JSON integer out of range"); }
        }
        private static boolean digit(char c) { return c >= '0' && c <= '9'; }
        private void digits() throws IOException {
            int start = i;
            while (i < s.length() && digit(s.charAt(i))) i++;
            check(i > start, "Malformed JSON number");
        }
        private String string() throws IOException {
            check(i < s.length() && s.charAt(i++) == '"', "Expected JSON string");
            StringBuilder out = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return out.toString();
                check(c >= 32, "Invalid JSON string");
                if (c == '\\') {
                    check(i < s.length(), "Truncated JSON escape");
                    c = s.charAt(i++);
                    switch (c) {
                        case '"': case '\\': case '/': break;
                        case 'b': c = '\b'; break;
                        case 'f': c = '\f'; break;
                        case 'n': c = '\n'; break;
                        case 'r': c = '\r'; break;
                        case 't': c = '\t'; break;
                        case 'u':
                            check(i + 4 <= s.length(), "Truncated JSON escape");
                            int cp = 0;
                            for (int n = 0; n < 4; n++) {
                                int hex = "0123456789abcdef".indexOf(Character.toLowerCase(s.charAt(i++)));
                                check(hex >= 0, "Malformed JSON escape");
                                cp = (cp << 4) | hex;
                            }
                            c = (char)cp;
                            break;
                        default: throw invalid("Malformed JSON escape");
                    }
                }
                out.append(c);
            }
            throw invalid("Unterminated JSON string");
        }
    }

    private static String status(String task, int code, String reason) {
        return "action:99:status?{\"taskId\":" + quote(task) + ",\"id\":" + quote(task)
                + ",\"type\":" + code + ",\"reason\":" + quote(reason) + "}";
    }

    public static Sender startSender(InetAddress local, InetAddress peer, String sessionId,
                                     String displayName, List<Source> sources, Progress progress) throws IOException {
        return startSender(local, peer, sessionId, sessionId, displayName, sources, progress);
    }

    /** Starts a user-authorized offer. A null peer requires an exclusive, fresh P2P group with a private PSK. */
    public static Sender startSender(InetAddress local, InetAddress peer, String sessionId,
                                     String senderId, String displayName, List<Source> sources, Progress progress)
            throws IOException {
        check(validEndpoint(local) && (peer == null || validEndpoint(peer)), "A specific P2P interface is required");
        check(validId(sessionId) && validId(senderId) && safeLabel(displayName, 256), "Invalid sender metadata");
        check(sources != null && !sources.isEmpty() && sources.size() <= MAX_FILES, "Invalid file count");
        List<Source> files = new ArrayList<>(sources);
        long size = 0;
        String mimeType = files.get(0) == null ? null : files.get(0).mimeType;
        for (Source source : files) {
            check(source != null && safeName(source.name) && safeLabel(source.mimeType, 128)
                    && source.size >= 0 && source.size <= MAX_BYTES - size, "Invalid or oversized file source");
            size += source.size;
            if (!source.mimeType.equals(mimeType)) mimeType = "*/*";
        }
        String task = quote(sessionId);
        String offer = "{\"taskId\":" + task + ",\"id\":" + task + ",\"senderId\":" + quote(senderId)
                + ",\"senderName\":" + quote(displayName) + ",\"fileName\":" + quote(files.get(0).name)
                + ",\"mimeType\":" + quote(mimeType) + ",\"fileCount\":" + files.size() + ",\"totalSize\":" + size + "}";
        return new Sender(local, peer, sessionId, offer, files, size, progress == null ? NO_PROGRESS : progress);
    }

    private static Thread launch(String name, Runnable work) {
        Thread thread = new Thread(work, name);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static final long TRANSFER_MILLIS = TimeUnit.MINUTES.toMillis(30);
    private static final ScheduledExecutorService DEADLINES = Executors.newSingleThreadScheduledExecutor(work -> {
        Thread thread = new Thread(work, "TabletShare transfer deadlines");
        thread.setDaemon(true);
        return thread;
    });

    public static final class Sender implements Closeable {
        private final SSLServerSocket server;
        private final byte[] pin;
        private final CompletableFuture<Void> completion = new CompletableFuture<>();
        private final Set<Socket> sockets = new HashSet<>();
        private final ScheduledFuture<?> deadline;
        private boolean closed;
        private Sender(InetAddress local, InetAddress peer, String id, String offer,
                       List<Source> sources, long size, Progress progress) throws IOException {
            Identity identity = new Identity();
            pin = identity.pin;
            server = (SSLServerSocket) identity.context.getServerSocketFactory().createServerSocket();
            try {
                server.setEnabledProtocols(tlsProtocols(server.getSupportedProtocols()));
                server.bind(new InetSocketAddress(local, 0), 4);
                server.setSoTimeout(OFFER_TIMEOUT);
            } catch (IOException | RuntimeException e) { quietClose(server); throw e; }
            deadline = DEADLINES.schedule(this::close, TRANSFER_MILLIS, TimeUnit.MILLISECONDS);
            launch("TabletShare sender", () -> run(peer, id, offer, sources, size, progress));
        }
        public int port() { return server.getLocalPort(); }
        public byte[] certificateSha256() { return pin.clone(); }
        public void await() throws IOException { awaitFuture(completion, 0); }

        private synchronized void track(Socket socket) throws IOException {
            if (closed) { quietClose(socket); throw invalid("Transfer closed"); }
            sockets.add(socket);
        }
        private synchronized void release(Socket socket) { sockets.remove(socket); quietClose(socket); }
        @Override public synchronized void close() {
            if (closed) return;
            closed = true;
            deadline.cancel(false);
            quietClose(server);
            for (Socket socket : sockets) quietClose(socket);
            sockets.clear();
            completion.completeExceptionally(invalid("Transfer closed"));
        }
        private SSLSocket candidate(InetAddress peer, long until) throws IOException {
            for (;;) {
                long remaining = until - System.nanoTime();
                check(remaining > 0, "Timed out waiting for the selected peer");
                server.setSoTimeout((int)Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining)));
                SSLSocket socket = (SSLSocket)server.accept();
                if (peer == null || peer.equals(socket.getInetAddress())) {
                    track(socket);
                    return socket;
                }
                quietClose(socket);
            }
        }
        private void run(InetAddress peer, String id, String offer, List<Source> sources,
                         long size, Progress progress) {
            try {
                long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(OFFER_TIMEOUT);
                Ws ws = null;
                SSLSocket control = null;
                for (int i = 0; i < 8 && ws == null; i++) {
                    control = candidate(peer, until);
                    try {
                        control.setSoTimeout(IO_TIMEOUT);
                        InputStream in = new BufferedInputStream(control.getInputStream());
                        OutputStream out = new BufferedOutputStream(control.getOutputStream());
                        Http request = new Http(in);
                        check("/websocket".equals(request.getTarget()), "Invalid control endpoint");
                        ws = upgradeServer(request, in, out);
                    } catch (IOException e) { release(control); }
                }
                check(ws != null && control != null, "No valid control connection from the selected peer");
                ws.send("action:0:versionNegotiation?{\"version\":1,\"versions\":[1]}");
                Message version = new Message(ws.read());
                check(version.is("ack", "versionNegotiation") && version.id.equals("0")
                        && version.number("version") == 1, "Unsupported transfer protocol version");
                ws.send("action:1:sendRequest?" + offer);
                Message offerAck = new Message(ws.read());
                check(offerAck.is("ack", "sendRequest") && offerAck.id.equals("1"), "Missing offer acknowledgement");
                control.setSoTimeout((int)TRANSFER_MILLIS);
                final InetAddress chosen = control.getInetAddress();
                CompletableFuture<Void> downloaded = new CompletableFuture<>();
                launch("TabletShare ZIP sender", () -> {
                    try {
                        serveDownload(chosen, id, sources, size, progress);
                        downloaded.complete(null);
                    } catch (IOException | RuntimeException e) {
                        downloaded.completeExceptionally(e);
                        completion.completeExceptionally(e);
                        close();
                    }
                });
                Message result = new Message(ws.read());
                check(result.is("action", "status") && id.equals(result.task()), "Invalid transfer status");
                long type = result.number("type");
                if (type == 3 && "user refuse".equals(result.str("reason"))) {
                    result.ack(ws, null);
                    throw new RejectedException("Peer declined the file offer");
                }
                if(type != 1){result.ack(ws,null);throw invalid("Peer reported that the transfer failed");}
                awaitFuture(downloaded, IO_TIMEOUT);
                result.ack(ws, null);
                completion.complete(null);
            } catch (IOException | RuntimeException e) { completion.completeExceptionally(e); }
            finally { close(); }
        }
        private void serveDownload(InetAddress peer, String id, List<Source> sources, long size,
                                   Progress progress) throws IOException {
            long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(OFFER_TIMEOUT);
            String wanted = "/download?taskId=" + id;
            for (int attempt = 0; attempt < 8; attempt++) {
                SSLSocket socket = candidate(peer, until);
                try {
                    socket.setSoTimeout(IO_TIMEOUT);
                    InputStream in = new BufferedInputStream(socket.getInputStream());
                    OutputStream out = new BufferedOutputStream(socket.getOutputStream());
                    String target;
                    try { target = new Http(in).getTarget(); }
                    catch (IOException badRequest) { continue; }
                    if (!MessageDigest.isEqual(ascii(wanted), ascii(target))) {
                        text(out, "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
                        out.flush();
                        continue;
                    }
                    sendArchive(out, sources, size, progress);
                    return;
                } finally { synchronized(this){sockets.remove(socket);} launch("TabletShare download TLS close",()->quietClose(socket)); }
            }
            throw invalid("No matching download request from the selected peer");
        }
    }

    private static void quietClose(Closeable c) { try { c.close(); } catch (IOException ignored) {} }

    private static void awaitFuture(CompletableFuture<Void> future, long millis) throws IOException {
        try {
            if (millis == 0) future.get();
            else future.get(millis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Transfer interrupted");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException) throw (IOException)cause;
            throw new IOException("Transfer failed", cause);
        } catch (TimeoutException e) { throw new SocketTimeoutException("Timed out waiting for transfer"); }
    }

    private static final class ChunkOutput extends OutputStream {
        final OutputStream out;
        ChunkOutput(OutputStream out) { this.out = out; }
        @Override public void write(int b) throws IOException { write(new byte[] {(byte)b}, 0, 1); }
        @Override public void write(byte[] b, int off, int len) throws IOException {
            if (len == 0) return;
            text(out, Integer.toHexString(len) + "\r\n");
            out.write(b, off, len);
            text(out, "\r\n");
        }
        void finish() throws IOException { text(out, "0\r\n\r\n"); out.flush(); }
    }

    private static void sendArchive(OutputStream out, List<Source> sources, long size, Progress progress)
            throws IOException {
        text(out, "HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n");
        ChunkOutput chunks = new ChunkOutput(out);
        BufferedOutputStream buffer = new BufferedOutputStream(chunks, 32768);
        long bytes = 0;
        try (ZipOutputStream zip = new ZipOutputStream(buffer)) {
            byte[] block = new byte[65536];
            for (int i = 0; i < sources.size(); i++) {
                Source source = sources.get(i);
                zip.putNextEntry(new ZipEntry(i + "/" + source.name));
                long remaining = source.size;
                try (InputStream in = Objects.requireNonNull(source.opener.open(), "File could not be opened")) {
                    for (int n; (n = in.read(block)) != -1;) {
                        check(n > 0 && n <= remaining, "Source changed size during transfer");
                        zip.write(block, 0, n);
                        remaining -= n;
                        bytes += n;
                        progress.onProgress(bytes, size);
                    }
                }
                check(remaining == 0, "Source changed size during transfer");
                zip.closeEntry();
            }
            zip.finish();
        }
        chunks.finish();
    }

    /** Owns the only control reader after the offer has been acknowledged. */
    private static final class ReceiveControl implements Closeable {
        private static final int MAX_MESSAGES = 512;
        private static final long ACK_MILLIS = 5000, GRACE_MILLIS = 3000;
        private final SSLSocket socket;
        private final Ws ws;
        private final Progress observer;
        private final CompletableFuture<Void> completionAck = new CompletableFuture<>();
        private final CompletableFuture<Void> readerDone = new CompletableFuture<>();
        private volatile boolean expectingCompletionAck, closing;
        private volatile String phase = "consent";

        ReceiveControl(SSLSocket socket, Ws ws, Progress observer) throws IOException {
            this.socket = socket;
            this.ws = ws;
            this.observer = observer;
            // A quiet control channel is normal during consent and HTTPS transfer.
            socket.setSoTimeout((int)TRANSFER_MILLIS);
            launch("TabletShare receive control", this::readControls);
        }

        private void readControls() {
            IOException failure = invalid("Control reader stopped");
            try {
                for (int messages = 0; !closing; messages++) {
                    // Ws.read also serves ping/pong/close and bounds frames per text message.
                    Message message = new Message(ws.read());
                    check(messages < MAX_MESSAGES, "Too many transfer control messages");
                    if (message.type.equals("action")) {
                        message.ack(ws, null);
                        if (message.is("action", "status")) {
                            Object code = message.fields.get("type");
                            if (Long.valueOf(1).equals(code) || Long.valueOf(2).equals(code)
                                    || Long.valueOf(3).equals(code)) {
                                stage(observer, "Peer sent terminal status type " + code + " during " + phase);
                            }
                        }
                    } else if (expectingCompletionAck && message.is("ack", "status") && message.id.equals("99")) {
                        completionAck.complete(null);
                    }
                }
            } catch (IOException | RuntimeException e) {
                failure = e instanceof IOException ? (IOException)e : new IOException("Control reader failed", e);
                if (!closing) {
                    String event = e instanceof EOFException ? "Peer closed control connection"
                            : e instanceof SocketTimeoutException ? "Control connection timed out"
                            : e instanceof SocketException ? "Control socket disconnected"
                            : "Control reader failed";
                    stage(observer, event + " during " + phase);
                }
            } finally {
                completionAck.completeExceptionally(failure);
                readerDone.complete(null);
            }
        }

        void sendStatus(String task, int code, String reason) throws IOException {
            if (code == 1) expectingCompletionAck = true;
            ws.send(status(task, code, reason));
        }

        void awaitCompletionAck() throws IOException { awaitFuture(completionAck, ACK_MILLIS); }

        void waitForPeerShutdown() {
            phase = "completion grace";
            stage(observer, "Sender acknowledged completion; waiting for peer shutdown");
            // Only reader termination (normally peer EOF/close), not another control message,
            // ends grace early. A silent peer cannot delay a confirmed transfer indefinitely.
            try { awaitFuture(readerDone, GRACE_MILLIS); }
            catch (IOException ignored) { /* Bounded grace or interrupted caller. */ }
            stage(observer, "Completion grace period ended");
        }

        @Override public void close() {
            closing = true;
            // Interrupt blocking TLS reads without starting another reader or changing its timeout.
            quietClose(socket);
        }
    }

    public static List<File> receive(InetAddress local, InetAddress peer, int port, String sessionId,
                                     byte[] certificateSha256, boolean allowLegacyTls, File destination,
                                     Acceptance acceptance, Progress progress) throws IOException {
        return receive(local, peer, port, sessionId, null, certificateSha256, allowLegacyTls,
                destination, acceptance, progress);
    }

    /** The expected IDs and pin must originate from the selected peer's negotiation, not the offer. */
    public static List<File> receive(InetAddress local, InetAddress peer, int port, String expectedTaskId,
                                     String expectedSenderId, byte[] certificateSha256, boolean allowLegacyTls,
                                     File destination, Acceptance acceptance, Progress progress) throws IOException {
        return receive(local,peer,port,expectedTaskId,expectedSenderId,certificateSha256,allowLegacyTls,destination,acceptance,progress,false);
    }

    /** Explicitly consented legacy peers may use separate ephemeral control/download certificates. */
    public static List<File> receive(InetAddress local, InetAddress peer, int port, String expectedTaskId,
                                      String expectedSenderId, byte[] certificateSha256, boolean allowLegacyTls,
                                      File destination, Acceptance acceptance, Progress progress,
                                      boolean separateLegacyDownloadCertificate) throws IOException {
        return receive(local,peer,port,expectedTaskId,expectedSenderId,certificateSha256,allowLegacyTls,
                destination,acceptance,progress,separateLegacyDownloadCertificate,files -> {});
    }

    public static List<File> receive(InetAddress local, InetAddress peer, int port, String expectedTaskId,
                                      String expectedSenderId, byte[] certificateSha256, boolean allowLegacyTls,
                                      File destination, Acceptance acceptance, Progress progress,
                                      boolean separateLegacyDownloadCertificate, Commit commit) throws IOException {
        check(!separateLegacyDownloadCertificate || (allowLegacyTls && certificateSha256==null), "Separate certificates require explicit legacy mode");
        check(validEndpoint(local) && validEndpoint(peer) && port > 0 && port <= 65535, "Invalid P2P endpoint");
        check((expectedTaskId != null || expectedSenderId != null || certificateSha256 != null)
                && (expectedTaskId == null || validId(expectedTaskId))
                && (expectedSenderId == null || validId(expectedSenderId)), "Negotiated session identity required");
        Objects.requireNonNull(acceptance, "A user acceptance callback is required");
        Objects.requireNonNull(destination, "A destination directory is required");
        Objects.requireNonNull(commit, "A final destination callback is required");
        SSLContext tls = receiverTls(certificateSha256, allowLegacyTls);
        String address = host(peer, port);
        List<SSLSocket> downloadSockets=new ArrayList<>();
        try (SSLSocket control = dial(tls, local, peer, port)) {
            ScheduledFuture<?> controlDeadline = DEADLINES.schedule(() -> quietClose(control), TRANSFER_MILLIS,
                    TimeUnit.MILLISECONDS);
            try {
                Ws ws = upgradeClient(control, address, "/websocket");
                Message version = new Message(ws.read());
                check(version.is("action", "versionNegotiation") && version.number("version") >= 1,
                        "Unsupported transfer protocol version");
                version.ack(ws, "{\"version\":1,\"threadLimit\":5}");
                Message request = new Message(ws.read());
                check(request.is("action", "sendRequest"), "Expected a file offer");
                String task = request.task();
                check((expectedTaskId == null || expectedTaskId.equals(task))
                        && (expectedSenderId == null || expectedSenderId.equals(request.str("senderId"))),
                        "Offer does not match the negotiated peer/session");
                String name = request.str("fileName"), sender = request.str("senderName");
                String mime = request.fields.containsKey("mimeType") ? request.str("mimeType") : "application/octet-stream";
                long count = request.number("fileCount"), size = request.number("totalSize");
                check(!request.fields.containsKey("catShareText") && safeName(name) && safeLabel(sender, 256)
                        && safeLabel(mime, 128) && count > 0 && count <= MAX_FILES && size >= 0 && size <= MAX_BYTES,
                        "Invalid or unsupported file offer");
                Progress observer = progress == null ? NO_PROGRESS : progress;
                // Capture the pin before the reader can observe a peer disconnect.
                byte[] sessionPin = fingerprint((X509Certificate)control.getSession().getPeerCertificates()[0]);
                request.ack(ws, null);
                try (ReceiveControl pump = new ReceiveControl(control, ws, observer)) {
                    Offer offer = new Offer(task, sender, name, mime, (int)count, size, certificateSha256 != null);
                    long began = System.nanoTime();
                    if (!acceptance.accept(offer) || System.nanoTime() - began > TimeUnit.MILLISECONDS.toNanos(OFFER_TIMEOUT)) {
                        pump.phase = "offer refusal";
                        try { pump.sendStatus(task, 3, "user refuse"); } catch (IOException ignored) {}
                        throw new RejectedException("File offer declined or expired");
                    }
                    pump.phase = "download and verification";
                    List<File> files;
                    try {
                        files = download(receiverTls(separateLegacyDownloadCertificate ? null : sessionPin,
                                separateLegacyDownloadCertificate), local, peer, port, address, offer, destination, observer, downloadSockets);
                        pump.phase = "saving verified files";
                        commit.save(files);
                    } catch (IOException | RuntimeException e) {
                        pump.phase = "transfer failure";
                        try { pump.sendStatus(task, 2, "transfer failed"); } catch (IOException ignored) {}
                        throw e;
                    }
                    // Never report extraction failure after verified files have been committed.
                    pump.phase = "completion acknowledgement";
                    try {
                        stage(observer, "Files verified; sending completion status");
                        pump.sendStatus(task, 1, "ok");
                        pump.awaitCompletionAck();
                    } catch (IOException e) {
                        stage(observer, "Files saved; sender completion unconfirmed");
                        throw new FilesSavedButUnconfirmedException(files, e);
                    }
                    pump.waitForPeerShutdown();
                    return files;
                }
            } finally { controlDeadline.cancel(false); for(SSLSocket download:downloadSockets)quietClose(download); }
        }
    }

    private static final class HttpBody extends InputStream {
        final InputStream in;
        final boolean chunked;
        long remaining, limit;
        int chunks;
        boolean last, needEnding;
        HttpBody(Http response, InputStream in, long limit) throws IOException {
            this.in = in;
            this.limit = limit;
            String transfer = response.get("transfer-encoding"), length = response.get("content-length");
            check(transfer == null || (length == null && "chunked".equalsIgnoreCase(transfer)), "Invalid HTTP framing");
            chunked = transfer != null;
            if (length == null) { remaining = -1; return; }
            check(length.matches("[0-9]{1,12}"), "Invalid archive length");
            remaining = Long.parseLong(length);
            check(remaining <= limit, "Compressed archive exceeds limit");
        }
        @Override public int read() throws IOException {
            byte[] b = new byte[1];
            return read(b, 0, 1) == -1 ? -1 : b[0] & 255;
        }
        @Override public int read(byte[] b, int offset, int length) throws IOException {
            if (length == 0) return 0;
            if (last) return -1;
            if (chunked && remaining <= 0) {
                if (needEnding) check(octet(in) == '\r' && octet(in) == '\n', "Invalid HTTP chunk ending");
                check(++chunks <= 2_000_000, "Too many HTTP chunks");
                String header = line(in, 256);
                String hex = header.split(";", 2)[0];
                check(hex.matches("[0-9A-Fa-f]{1,10}"), "Invalid HTTP chunk length");
                remaining = Long.parseLong(hex, 16);
                if (remaining == 0) {
                    int total = 0;
                    for (int i = 0; i < 32; i++) {
                        String trailer = line(in, 1024);
                        total += trailer.length() + 2;
                        check(total <= MAX_HEAD, "Invalid HTTP trailers");
                        if (trailer.isEmpty()) { last = true; return -1; }
                    }
                    throw invalid("Too many HTTP trailers");
                }
                check(remaining <= limit, "Compressed archive exceeds limit");
                needEnding = true;
            }
            if (remaining == 0) return -1;
            int count = remaining < 0 ? length : (int)Math.min(remaining, length);
            count = (int)Math.min(limit + 1, count);
            int n = in.read(b, offset, count);
            check(n != -1 || remaining < 0, "Truncated HTTP archive");
            if (n > 0) {
                limit -= n;
                check(limit >= 0, "Compressed archive exceeds limit");
                if (remaining > 0) remaining -= n;
            }
            return n;
        }
    }

    private static List<File> download(SSLContext tls, InetAddress local, InetAddress peer, int port,
                                       String host, Offer offer, File destination, Progress progress, List<SSLSocket> downloadSockets)
            throws IOException {
        File dir = destination.getCanonicalFile();
        check(dir.isDirectory() || (dir.mkdirs() && dir.isDirectory()), "Cannot create destination directory");
        File staged = Files.createTempDirectory(dir.toPath(), "TabletShare-").toFile();
        File archive = null;
        List<File> files = new ArrayList<>(), cleanup = new ArrayList<>();
        boolean okay = false;
        try {
            SSLSocket socket = dial(tls, local, peer, port);
            downloadSockets.add(socket);
            {
                ScheduledFuture<?> deadline = DEADLINES.schedule(() -> quietClose(socket), TRANSFER_MILLIS,
                        TimeUnit.MILLISECONDS);
                try {
                    OutputStream out = socket.getOutputStream();
                    text(out, "GET /download?taskId=" + offer.sessionId + " HTTP/1.1\r\nHost: " + host
                            + "\r\nAccept: application/zip\r\nConnection: close\r\n\r\n");
                    out.flush();
                    InputStream in = new BufferedInputStream(socket.getInputStream());
                    Http response = new Http(in);
                    check(response.status(200) && (response.get("content-encoding") == null
                            || "identity".equalsIgnoreCase(response.get("content-encoding"))), "Invalid HTTPS download response");
                    long compressedLimit = offer.size + offer.size / 100 + 8L * 1024 * 1024;
                    BufferedInputStream body = new BufferedInputStream(new HttpBody(response, in, compressedLimit), 65536);
                    body.mark(4);
                    boolean zip = body.read() == 'P' && body.read() == 'K';
                    body.reset();
                    if (zip) {
                        stage(progress, "Streaming ZIP receive and verification");
                        extractZipStream(body, staged, offer, progress, files, cleanup);
                    } else {
                        stage(progress, "Receiving staged TAR archive");
                        archive = File.createTempFile("incoming-", ".tar", staged);
                        try (OutputStream file = new BufferedOutputStream(new FileOutputStream(archive))) {
                            byte[] b = new byte[65536];
                            for (int n; (n = body.read(b)) != -1;) file.write(b, 0, n);
                        }
                        extractTar(archive, staged, offer, progress, files, cleanup);
                        Files.delete(archive.toPath());
                    }
                } finally { deadline.cancel(false); }
            }
            stage(progress, "Archive verified: " + files.size() + " files, " + offer.size + " bytes");
            okay = true;
            return Collections.unmodifiableList(files);
        } finally {
            if (!okay) {
                for (int i = cleanup.size() - 1; i >= 0; i--) cleanup.get(i).delete();
                if (archive != null) archive.delete();
                staged.delete();
            }
        }
    }

    /** Retain only the bounded ZIP directory/trailer, including bytes read ahead by the inflater. */
    private static final class ZipTail extends FilterInputStream {
        final byte[] ring = new byte[2 * 1024 * 1024 + 65557 + 76];
        long total;
        int next, retained;
        ZipTail(InputStream in) { super(in); }
        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
        }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            int n = in.read(b, off, len);
            if (n > 0) {
                total += n;
                int start = off, left = n;
                while (left > 0) {
                    int part = Math.min(left, ring.length - next);
                    System.arraycopy(b, start, ring, next, part);
                    next = (next + part) % ring.length;
                    retained = Math.min(ring.length, retained + part);
                    start += part;
                    left -= part;
                }
            }
            return n;
        }
        ByteBuffer bytes() {
            byte[] tail = new byte[retained];
            int first = (next - retained + ring.length) % ring.length;
            int part = Math.min(retained, ring.length - first);
            System.arraycopy(ring, first, tail, 0, part);
            System.arraycopy(ring, 0, tail, part, retained - part);
            return ByteBuffer.wrap(tail).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        }
    }

    private static void extractZipStream(InputStream body, File staged, Offer offer, Progress progress,
                                         List<File> files, List<File> cleanup) throws IOException {
        ZipTail tail = new ZipTail(body);
        List<ZipEntry> entries = new ArrayList<>();
        long bytes = 0;
        boolean[] seen = new boolean[offer.count];
        byte[] buffer = new byte[65536];
        // ZipInputStream verifies data descriptors and CRC even when local sizes are unknown.
        try (ZipInputStream zip = new ZipInputStream(tail, StandardCharsets.UTF_8)) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {
                check(entries.size() < offer.count, "Too many ZIP files");
                String path = entry.getName();
                int slash = path.indexOf('/');
                check(slash > 0 && slash <= 3 && !entry.isDirectory()
                        && path.substring(0, slash).matches("[0-9]+"), "Invalid archive path");
                int index = Integer.parseInt(path.substring(0, slash));
                String name = path.substring(slash + 1);
                check(index < seen.length && !seen[index] && safeName(name)
                        && (index != 0 || offer.name.equals(name)), "Invalid archive filename or index");
                seen[index] = true;
                check(entry.getSize() < 0 || entry.getSize() <= offer.size - bytes, "Archive exceeds accepted size");
                File item = new File(staged, name);
                if (item.exists()) {
                    File sub = Files.createTempDirectory(staged.toPath(), "item-").toFile();
                    cleanup.add(sub);
                    item = new File(sub, name);
                }
                check(item.createNewFile(), "A destination file with that name already exists");
                cleanup.add(item);
                long actual = 0;
                CRC32 crc = new CRC32();
                try (OutputStream out = new BufferedOutputStream(new FileOutputStream(item), 65536)) {
                    for (int n; (n = zip.read(buffer)) != -1;) {
                        check(n > 0 && n <= offer.size - bytes, "Archive exceeds accepted size");
                        out.write(buffer, 0, n);
                        crc.update(buffer, 0, n);
                        actual += n;
                        bytes += n;
                        progress.onProgress(bytes, offer.size);
                    }
                }
                check(entry.getSize() == actual && entry.getCrc() == crc.getValue(),
                        "Archive entry is incomplete or corrupt");
                entries.add(entry);
                files.add(item);
            }
            check(entries.size() == offer.count && bytes == offer.size, "Archive does not match accepted offer");
            // Consume HTTP framing to EOF too; an incomplete final chunk is not a successful transfer.
            for (int n; (n = tail.read(buffer)) != -1;) {}
            checkStreamZipDirectory(tail, entries);
        }
    }

    private static void checkStreamZipDirectory(ZipTail tail, List<ZipEntry> entries) throws IOException {
        ByteBuffer b = tail.bytes();
        int length = b.limit();
        long base = tail.total - length;
        int end = -1;
        for (int i = length - 22; i >= 0; i--) {
            if (b.getInt(i) == 0x06054b50 && (b.getShort(i + 20) & 65535) == length - i - 22) {
                end = i;
                break;
            }
        }
        check(end >= 0, "Missing ZIP end record");
        check(b.getInt(end + 4) == 0, "Multi-disk ZIP archives are unsupported");
        int count = b.getShort(end + 10) & 65535, diskCount = b.getShort(end + 8) & 65535;
        long size = b.getInt(end + 12) & 0xffffffffL, offset = b.getInt(end + 16) & 0xffffffffL;
        if (count == 65535 || diskCount == 65535 || size == 0xffffffffL || offset == 0xffffffffL) {
            check(end >= 20 && b.getInt(end - 20) == 0x07064b50 && b.getInt(end - 16) == 0
                    && b.getInt(end - 4) == 1, "Invalid ZIP64 locator");
            long record = b.getLong(end - 12) - base;
            check(record >= 0 && record <= end - 76, "Invalid ZIP64 directory bounds");
            int r = (int)record;
            check(b.getInt(r) == 0x06064b50 && b.getLong(r + 4) == end - 32L - r
                    && b.getLong(r + 16) == 0 && b.getLong(r + 24) == entries.size()
                    && b.getLong(r + 32) == entries.size(), "Invalid ZIP64 directory");
            size = b.getLong(r + 40);
            offset = b.getLong(r + 48);
            end = r;
        } else check(count == entries.size() && diskCount == count, "Unexpected ZIP entry count");
        check(size >= 46L * entries.size() && size <= 2L * 1024 * 1024 && offset >= base
                && offset == base + end - size, "Invalid ZIP directory bounds");
        int pos = (int)(offset - base);
        for (ZipEntry entry : entries) {
            check(pos <= end - 46 && b.getInt(pos) == 0x02014b50, "Invalid ZIP directory entry");
            int nameLength = b.getShort(pos + 28) & 65535, extraLength = b.getShort(pos + 30) & 65535;
            int commentLength = b.getShort(pos + 32) & 65535;
            int next = pos + 46 + nameLength + extraLength + commentLength;
            check(next <= end && b.getShort(pos + 34) == 0 && (b.getShort(pos + 8) & 1) == 0,
                    "Invalid ZIP directory entry bounds or encryption");
            byte[] name = new byte[nameLength];
            ByteBuffer names = b.duplicate();
            names.position(pos + 46);
            names.get(name);
            check(Arrays.equals(name, entry.getName().getBytes(StandardCharsets.UTF_8))
                    && (b.getShort(pos + 10) & 65535) == entry.getMethod()
                    && (b.getInt(pos + 16) & 0xffffffffL) == entry.getCrc(), "ZIP directory metadata mismatch");
            long packed = b.getInt(pos + 20) & 0xffffffffL, unpacked = b.getInt(pos + 24) & 0xffffffffL;
            boolean needUnpacked = unpacked == 0xffffffffL, needPacked = packed == 0xffffffffL;
            if (needUnpacked || needPacked) {
                boolean found = false;
                for (int x = pos + 46 + nameLength, stop = x + extraLength; x <= stop - 4;) {
                    int tag = b.getShort(x) & 65535, len = b.getShort(x + 2) & 65535;
                    check(x + 4 + len <= stop, "Invalid ZIP extra field");
                    if (tag == 1) {
                        check(!found && len >= (needUnpacked ? 8 : 0) + (needPacked ? 8 : 0), "Invalid ZIP64 sizes");
                        found = true;
                        int v = x + 4;
                        if (needUnpacked) { unpacked = b.getLong(v); v += 8; }
                        if (needPacked) packed = b.getLong(v);
                    }
                    x += 4 + len;
                }
                check(found, "Missing ZIP64 sizes");
            }
            check(unpacked == entry.getSize() && packed == entry.getCompressedSize(), "ZIP directory size mismatch");
            pos = next;
        }
        check(pos == end, "Unexpected ZIP directory data");
    }

    // Bound the central directory before ZipFile indexes untrusted entries in memory.
    private static void checkZipDirectory(File archive, int expectedEntries) throws IOException {
        try (RandomAccessFile input = new RandomAccessFile(archive, "r")) {
            long length = input.length();
            check(length >= 22, "Truncated ZIP directory");
            byte[] tail = new byte[(int)Math.min(length, 65557)];
            long base = length - tail.length;
            input.seek(base);
            input.readFully(tail);
            ByteBuffer view = ByteBuffer.wrap(tail).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            for (int i = tail.length - 22; i >= 0; i--) {
                if (view.getInt(i) != 0x06054b50 || (view.getShort(i + 20) & 65535) != tail.length - i - 22) continue;
                check(view.getInt(i + 4) == 0, "Multi-disk ZIP archives are unsupported");
                int onDisk = view.getShort(i + 8) & 65535, total = view.getShort(i + 10) & 65535;
                long size = view.getInt(i + 12) & 0xffffffffL, offset = view.getInt(i + 16) & 0xffffffffL;
                long end = base + i;
                if (total == 65535 || onDisk == 65535 || size == 0xffffffffL || offset == 0xffffffffL) {
                    check(end >= 20, "Missing ZIP64 locator");
                    byte[] extra = new byte[56];
                    ByteBuffer data = ByteBuffer.wrap(extra).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    input.seek(end - 20);
                    input.readFully(extra, 0, 20);
                    long record = data.getLong(8);
                    check(data.getInt(0) == 0x07064b50 && data.getInt(4) == 0 && data.getInt(16) == 1
                            && record >= 0 && record <= end - 76, "Invalid ZIP64 locator");
                    input.seek(record);
                    input.readFully(extra);
                    check(data.getInt(0) == 0x06064b50 && data.getLong(4) == end - 32 - record
                            && data.getLong(16) == 0 && data.getLong(24) == expectedEntries
                            && data.getLong(32) == expectedEntries, "Invalid ZIP64 directory");
                    size = data.getLong(40);
                    offset = data.getLong(48);
                    end = record;
                } else check(total == expectedEntries && onDisk == total, "Unexpected ZIP entry count");
                check(size >= 46L * expectedEntries && size <= 2L * 1024 * 1024
                        && offset >= 0 && offset == end - size, "ZIP directory exceeds limits or has invalid bounds");
                return;
            }
            throw invalid("Missing ZIP end record");
        }
    }

    private static long tarNumber(byte[] b, int off, int len) throws IOException {
        long n=0; boolean ended=false;
        for(int i=off;i<off+len;i++){int c=b[i]&255;if(c==0||c==32){if(n!=0)ended=true;continue;}
            check(!ended&&c>='0'&&c<='7'&&n<=(MAX_BYTES>>>3),"Invalid TAR number");n=(n<<3)+(c-'0');}
        return n;
    }
    private static String tarText(byte[] b,int off,int len) throws IOException {
        int end=off;while(end<off+len&&b[end]!=0)end++;
        try{return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(b,off,end-off)).toString();}catch(java.nio.charset.CharacterCodingException e){throw invalid("Invalid TAR filename");}
    }
    private static void extractTar(File archive,File staged,Offer offer,Progress progress,
                                   List<File> files,List<File> cleanup) throws IOException {
        long bytes=0;boolean[] seen=new boolean[offer.count];int count=0;
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(archive)))){
            byte[] header=new byte[512],buffer=new byte[65536];
            while(true){in.readFully(header);boolean zero=true;for(byte b:header)if(b!=0){zero=false;break;}
                if(zero){byte[] end=new byte[512];in.readFully(end);for(byte b:end)check(b==0,"Invalid TAR ending");
                    int extra=0;for(int n;(n=in.read())!=-1;){check(n==0&&++extra<=65536,"Invalid TAR trailing bytes");}break;}
                check(++count<=offer.count,"Too many TAR files");long sum=0;for(int i=0;i<512;i++)sum+=(i>=148&&i<156)?32:header[i]&255;
                check(tarNumber(header,148,8)==sum,"Invalid TAR checksum");
                check(header[156]==0||header[156]=='0',"Only regular TAR files are supported");
                String name=tarText(header,0,100),prefix=tarText(header,345,155);check(prefix.isEmpty(),"TAR prefix unsupported");
                int slash=name.indexOf('/');check(slash>0&&slash<=3&&name.substring(0,slash).matches("[0-9]+"),"Invalid TAR index");
                int index=Integer.parseInt(name.substring(0,slash));name=name.substring(slash+1);
                check(index<seen.length&&!seen[index]&&safeName(name)&&(index!=0||offer.name.equals(name)),"Invalid TAR filename");seen[index]=true;
                long size=tarNumber(header,124,12);check(size<=offer.size-bytes,"TAR exceeds accepted size");
                File item=new File(staged,name);if(item.exists()){File sub=Files.createTempDirectory(staged.toPath(),"item-").toFile();cleanup.add(sub);item=new File(sub,name);}
                check(item.createNewFile(),"Destination exists");cleanup.add(item);
                try(OutputStream out=new BufferedOutputStream(new FileOutputStream(item))){long left=size;while(left>0){int n=in.read(buffer,0,(int)Math.min(buffer.length,left));check(n>0,"Truncated TAR");out.write(buffer,0,n);left-=n;bytes+=n;progress.onProgress(bytes,offer.size);}}
                int pad=(int)((512-size%512)%512);for(int i=0;i<pad;i++)check(in.read()==0,"Invalid TAR padding");files.add(item);
            }
        }
        check(count==offer.count&&bytes==offer.size,"TAR does not match accepted offer");
    }

    private static void extract(File archive, File staged, Offer offer, Progress progress,
                                List<File> files, List<File> cleanup) throws IOException {
        try (InputStream probe = new FileInputStream(archive)) {
            if (probe.read() != 'P' || probe.read() != 'K') {
                extractTar(archive, staged, offer, progress, files, cleanup);
                return;
            }
        }
        checkZipDirectory(archive, offer.count);
        try (ZipFile zip = new ZipFile(archive, StandardCharsets.UTF_8)) {
            check(zip.size() == offer.count, "Archive file count does not match accepted offer");
            Enumeration<? extends ZipEntry> entries = zip.entries();
            long bytes = 0;
            boolean[] seen = new boolean[offer.count];
            byte[] buffer = new byte[65536];
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String path = entry.getName();
                int slash = path.indexOf('/');
                check(slash > 0 && slash <= 3 && !entry.isDirectory() && path.substring(0, slash).matches("[0-9]+"),
                        "Invalid archive path");
                int index = Integer.parseInt(path.substring(0, slash));
                String name = path.substring(slash + 1);
                check(index < seen.length && !seen[index] && safeName(name)
                        && (index != 0 || offer.name.equals(name)), "Invalid archive filename or index");
                seen[index] = true;
                long size = entry.getSize();
                check(size >= 0 && size <= offer.size - bytes && entry.getCrc() >= 0, "Archive exceeds accepted size");
                // Preserve basenames if two user-selected files came from different folders.
                File item = new File(staged, name);
                if (item.exists()) {
                    File sub = Files.createTempDirectory(staged.toPath(), "item-").toFile();
                    cleanup.add(sub);
                    item = new File(sub, name);
                }
                check(item.createNewFile(), "A destination file with that name already exists");
                cleanup.add(item);
                CRC32 crc = new CRC32();
                long remaining = size;
                try (InputStream in = zip.getInputStream(entry);
                     OutputStream out = new BufferedOutputStream(new FileOutputStream(item))) {
                    for (int n; (n = in.read(buffer)) != -1;) {
                        check(n > 0 && n <= remaining, "Archive entry exceeds its declared size");
                        out.write(buffer, 0, n);
                        crc.update(buffer, 0, n);
                        remaining -= n;
                        bytes += n;
                        progress.onProgress(bytes, offer.size);
                    }
                }
                check(remaining == 0 && crc.getValue() == entry.getCrc(), "Archive entry is incomplete or corrupt");
                files.add(item);
            }
            check(bytes == offer.size, "Archive size does not match accepted offer");
        }
    }
}
