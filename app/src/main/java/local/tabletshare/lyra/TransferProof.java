// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.concurrent.*;

/** Local byte evidence, not a claim about the peer's disk. Never persisted or logged. */
public final class TransferProof {
    public final String name, sha256;
    public final long size;
    /** True only after comparing a recognized manifest digest with the
     * bytes read back from the new Download row. Not a remote disk check. */
    public final boolean senderMatched;

    private final byte[] digest;

    private TransferProof(String name, long size, byte[] hash) {
        this(name,size,hash,false);
    }
    private TransferProof(String name,long size,byte[] hash,boolean matched) {
        senderMatched=matched;
        digest = hash.clone();
        this.name = name;
        this.size = size;
        char[] hex = "0123456789abcdef".toCharArray();
        StringBuilder text = new StringBuilder(64);
        for (byte b : hash) text.append(hex[(b & 255) >>> 4]).append(hex[b & 15]);
        sha256 = text.toString();
    }

    TransferProof compareSender(String declared) throws IOException {
        if(declared==null)return this;
        if(!sha256.equalsIgnoreCase(declared))throw new IOException("下载文件与发送清单的 SHA-256 不一致");
        return new TransferProof(name,size,digest,true);
    }

    static final class Counter {
        private final MessageDigest digest;
        private final long expected;
        private long written;

        Counter(long expected) throws IOException {
            if (expected < 0) throw new IOException("文件大小无效");
            this.expected = expected;
            try { digest = MessageDigest.getInstance("SHA-256"); }
            catch (NoSuchAlgorithmException e) { throw new IOException(e); }
        }
        void update(byte[] data, int size) throws IOException {
            if (size < 0 || size > expected - written) throw new IOException("文件长度已改变");
            digest.update(data,0,size);
            written += size;
        }
        TransferProof finish(String name) throws IOException {
            if (written != expected) throw new IOException("文件长度不一致");
            return new TransferProof(name,written,digest.digest());
        }
    }

    private static void allowed(Runnable check) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("校验已停止");
        check.run();
    }

    // Caller owns streams. Closing the output before opening readback is required.
    public static TransferProof copy(String name, long size, InputStream in, OutputStream out,
                                     Runnable check) throws IOException {
        return copy(name,size,in,out,check,null);
    }

    static TransferProof copy(String name,long size,InputStream in,OutputStream out,Runnable check,
                              java.util.function.LongConsumer readProgress)throws IOException {
        Counter counter = new Counter(size);
        byte[] buf = new byte[64 * 1024];
        for (;;) {
            allowed(check);
            int n = in.read(buf);
            allowed(check);
            if (n < 0) break;
            if (n == 0) throw new IOException("文件读取停滞");
            counter.update(buf,n);
            if (out != null) out.write(buf,0,n);
            if (readProgress!=null) readProgress.accept(counter.written);
        }
        return counter.finish(name);
    }

    public void checkDigest(byte[] expected) throws IOException {
        if (expected == null || !MessageDigest.isEqual(expected,digest))
            throw new IOException("文件 SHA-256 不一致");
    }

    /** The only readback is of the new, still-pending MediaStore URI. */
    public void verify(InputStream readback,Runnable check) throws IOException {
        TransferProof actual = copy(name,size,readback,null,check);
        checkDigest(actual.digest);
    }

    // A stream receipt and completion of our local writer are both required.
    // The peer may respond just as the writer is flushing its EOF marker.
    static TransferProof confirm(Future<TransferProof> writer, String name, long expected,
                                 long progressed) throws IOException {
        if (writer == null || !writer.isDone() || progressed != expected) throw new IOException("文件正文尚未完整写入");
        try {
            TransferProof p = writer.get(0,TimeUnit.MILLISECONDS);
            if (p == null || p.size != expected || !p.name.equals(name))
                throw new IOException("文件写入与回执不一致");
            return p;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("传输已取消");
        } catch (ExecutionException | TimeoutException | CancellationException e) {
            throw new IOException("未确认本地文件写入",e);
        }
    }

    static void requireBatch(List<TransferProof> proofs,int count,long bytes) throws IOException {
        if (count < 1 || proofs.size() != count) throw new IOException("缺少文件回执");
        for (TransferProof proof : proofs) {
            if (proof.size > bytes) throw new IOException("发送长度不一致");
            bytes -= proof.size;
        }
        if (bytes != 0) throw new IOException("发送总量不一致");
    }
}
