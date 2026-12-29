// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.*;
import java.util.*;

/** Only the inbox worker touches these rows. A row is private to the receiver
 * until every stream and the authenticated completion have been checked. */
public final class PendingBatch<R> implements AutoCloseable {
    /** A provider can commit before its IPC reply is lost. Only a positive
     * observation of every exact row can turn that failure into success. */
    public enum State { PENDING, PUBLISHED, UNKNOWN }
    public static final class PublicationUnknown extends IOException {
        public static final String MESSAGE="保存结果待确认，请先查看 Download，避免重复接收";
        PublicationUnknown(Exception cause){super(MESSAGE,cause);}
    }
    public interface Publication<T> {
        State state(T row);
        void deleteIfPending(T row);
        default void discard(T row){
            if(state(row)==State.PENDING)deleteIfPending(row);
        }
        default void reconcile(List<T> rows,Exception failure)throws PublicationUnknown {
            if(rows.isEmpty())throw new PublicationUnknown(failure);
            for(T row:rows)if(state(row)!=State.PUBLISHED)throw new PublicationUnknown(failure);
        }
    }
    public interface Store<R> {
        void checkGrant();
        /** Bytes available on the destination volume, negative for unavailable. */
        long available();
        R insert(String name) throws IOException;
        // Closing the output must flush and sync it before readback.
        OutputStream write(R row) throws IOException;
        InputStream read(R row) throws IOException;
        void publish(List<R> rows) throws IOException;
        // Optional in-memory UI association only. Never do provider I/O here.
        default void rememberPublished(R row,TransferProof proof) {}
        void discard(R row) throws IOException;
    }
    private static final long RESERVE = 16L << 20;
    private final Store<R> store;
    private final Map<ExpressInbox.Entry,R> created=new IdentityHashMap<>();
    private final Set<R> uniqueRows=new HashSet<>();
    private final List<ExpressInbox.Entry> entries;
    private boolean committed,closed;

    PendingBatch(Store<R> store,List<ExpressInbox.Entry> items,long total)throws IOException{
        this.store=store;
        entries=new ArrayList<>(items);
        check();
        long bytes=total;
        for(ExpressInbox.Entry entry:entries){
            if(entry.size<0 || entry.size>bytes)throw new IOException("文件大小不符");
            bytes-=entry.size;
        }
        if(bytes!=0 || entries.isEmpty())throw new IOException("清单不完整");
        long available=store.available();
        if(available<0)throw new UnavailableException();
        if(available<RESERVE || total>available-RESERVE)throw new SpaceException();
        check();
    }
    static final class SpaceException extends IOException {}
    static final class UnavailableException extends IOException {}
    private void check()throws IOException {
        if(closed||committed||Thread.currentThread().isInterrupted())throw new InterruptedIOException("下载已停止");
        store.checkGrant();
    }
    OutputStream open(ExpressInbox.Entry entry)throws IOException{
        check();
        if(!entries.contains(entry)||created.containsKey(entry))throw new IOException("文件流不匹配");
        R row=store.insert(entry.name);
        if(row==null||!uniqueRows.add(row))throw new IOException("下载项无效");
        created.put(entry,row);
        check();
        return store.write(row);
    }
    List<TransferProof> commit(Map<ExpressInbox.Entry,byte[]> hashes,
                               java.util.function.LongConsumer progress)throws IOException{
        check();
        if(created.size()!=entries.size()||hashes.size()!=entries.size())throw new IOException("缺少文件");
        List<R> order=new ArrayList<>();
        List<TransferProof> proofs=new ArrayList<>();
        long complete=0;
        // Never use names, file paths or a sender-controlled stream ID for
        // readback. The sender may stream files in any order.
        for(ExpressInbox.Entry entry:entries){
            check();
            R row=created.get(entry);
            try(InputStream input=store.read(row)){
                long before=complete;
                TransferProof proof=TransferProof.copy(entry.name,entry.size,input,null,
                        store::checkGrant,n->progress.accept(before+n));
                proof.checkDigest(hashes.get(entry));
                complete+=proof.size;
                order.add(row);
                proofs.add(entry.readback(proof));
            }
        }
        check();
        store.publish(Collections.unmodifiableList(order));
        committed=true;
        for(int i=0;i<order.size();i++){
            try{store.rememberPublished(order.get(i),proofs.get(i));}
            catch(RuntimeException ignored){/* publication has already succeeded */}
        }
        return Collections.unmodifiableList(proofs);
    }
    @Override public void close(){
        if(closed)return;
        closed=true;
        if(!committed){
            // A cancel can interrupt readback; still attempt every deletion.
            boolean interrupted=Thread.interrupted();
            try{
                for(R row:created.values()){
                    try{store.discard(row);}catch(Exception ignored){}
                }
            }finally{if(interrupted)Thread.currentThread().interrupt();}
        }
        created.clear();
        uniqueRows.clear();
    }
}
