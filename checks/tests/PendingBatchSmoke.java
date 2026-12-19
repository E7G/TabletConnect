// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.*;
import java.security.*;
import java.util.*;
import static local.tabletshare.lyra.LyraExpressSmoke.*;

/** A provider fake. Never enumerates downloads or stores any personal data. */
public final class PendingBatchSmoke {
    static final long HEADROOM=16L<<20;
    static final ExpressInbox.Entry first=new ExpressInbox.Entry("check.txt","17",3,null);
    static final ExpressInbox.Entry empty=new ExpressInbox.Entry("zero.bin","9",0,null);
    static final List<ExpressInbox.Entry> manifest=List.of(first,empty);
    static final byte[] bytes={4,2,1};
    enum Mode { PASS, SPACE, OPEN, WRITE, READ, ALTER, TRUNCATE, REVOKE, CANCEL, COMMIT, WRONG_HASH, INCOMPLETE, REUSE }
    static class Memory implements PendingBatch.Store<Integer> {
        final Mode mode;
        boolean revoked,published;
        int next=0,reads=0,deletes=0;
        final Map<Integer,ByteArrayOutputStream> rows=new HashMap<>();
        Memory(Mode mode){this.mode=mode;rows.put(0,new ByteArrayOutputStream());}
        public long available(){return HEADROOM+(mode==Mode.SPACE?2:3);}
        public void checkGrant(){if(revoked)throw new IllegalStateException("revoked");}
        public Integer insert(String name){
            int id=++next;
            require(id<=2&&name.equals(id==1?empty.name:first.name),"arrival order");
            rows.put(id,new ByteArrayOutputStream());return id;
        }
        public OutputStream write(Integer id)throws IOException{
            if(mode==Mode.OPEN&&id==2)throw new IOException("open failed");
            if(mode==Mode.WRITE&&id==2)return new OutputStream(){
                public void write(int b)throws IOException{throw new IOException("full");}
            };
            return rows.get(id);
        }
        public InputStream read(Integer id)throws IOException{
            require(!published&&id==2-reads++,"read only new rows in manifest order");
            byte[] data=rows.get(id).toByteArray();
            if(id==2){
                if(mode==Mode.ALTER)data[1]^=1;
                if(mode==Mode.TRUNCATE)data=Arrays.copyOf(data,2);
                if(mode==Mode.READ)throw new IOException("read failure");
            }
            return new ByteArrayInputStream(data);
        }
        public void publish(List<Integer> order)throws IOException{
            require(!revoked&&!published&&reads==2&&order.equals(List.of(2,1)),"one ordered publish");
            if(mode==Mode.COMMIT)throw new IOException("provider failed");
            published=true;
        }
        public void discard(Integer id){
            require(!published&&id>0&&rows.remove(id)!=null,"delete only pending batch rows");deletes++;
        }
    }
    static void scenario(Mode mode)throws Exception{
        Memory db=new Memory(mode);
        Map<ExpressInbox.Entry,byte[]> hashes=new IdentityHashMap<>();
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        hashes.put(first,sha.digest(bytes));hashes.put(empty,sha.digest());
        if(mode==Mode.WRONG_HASH)hashes.get(empty)[0]^=1;
        try(PendingBatch<Integer> tx=new PendingBatch<>(db,manifest,3)){
            try(OutputStream out=tx.open(empty)){out.flush();}
            if(mode==Mode.REUSE)tx.open(empty);
            if(mode!=Mode.INCOMPLETE)try(OutputStream out=tx.open(first)){out.write(bytes);}
            List<TransferProof> proofs=tx.commit(hashes,n->{
                require(n==(mode==Mode.TRUNCATE?2:3),"aggregate progress");
                if(mode==Mode.REVOKE)db.revoked=true;
                if(mode==Mode.CANCEL)Thread.currentThread().interrupt();
            });
            require(mode==Mode.PASS&&proofs.size()==2&&proofs.get(0).name.equals(first.name),"unexpected commit");
            rejected(()->tx.commit(hashes,n->{}));
        }catch(PendingBatch.SpaceException e){require(mode==Mode.SPACE&&db.next==0,"preflight before insert");}
        catch(IllegalStateException e){require(mode==Mode.REVOKE,"unexpected revocation");}
        catch(InterruptedIOException e){require(mode==Mode.CANCEL&&Thread.interrupted(),"cancel survives rollback");}
        catch(IOException e){require(mode!=Mode.PASS&&mode!=Mode.CANCEL&&mode!=Mode.REVOKE&&mode!=Mode.SPACE,"wrong failure");}
        require(db.published==(mode==Mode.PASS)&&db.rows.containsKey(0),"preserve existing download");
        require(db.published?db.deletes==0:db.deletes==db.next&&db.rows.size()==1,"rollback entire batch");
    }
    static void large()throws Exception{
        long size=128L<<20;
        ExpressInbox.Entry item=new ExpressInbox.Entry("large.bin","4",size,null);
        // Virtual provider retains one repeatable block, not an in-memory file.
        byte[] block=new byte[65536];new Random(4).nextBytes(block);
        MessageDigest hash=MessageDigest.getInstance("SHA-256");
        long[] written={0},progress={0};
        PendingBatch.Store<String> db=new PendingBatch.Store<String>(){
            public void checkGrant(){}
            public long available(){return size+HEADROOM;}
            public String insert(String name){return "pending";}
            public OutputStream write(String row){return new OutputStream(){
                public void write(int b){throw new AssertionError("bulk writes only");}
                public void write(byte[] b,int offset,int length){
                    hash.update(b,offset,length);written[0]+=length;
                }
            };}
            public InputStream read(String row){return new InputStream(){
                long left=written[0];
                public int read(){throw new AssertionError("bulk reads only");}
                public int read(byte[] b,int off,int len){
                    if(left==0)return -1;
                    int n=(int)Math.min(Math.min(left,len),block.length);
                    System.arraycopy(block,0,b,off,n);left-=n;return n;
                }
            };}
            public void publish(List<String> rows){
                require(progress[0]==size&&written[0]==size&&rows.equals(List.of("pending")),"publish after full readback");
            }
            public void discard(String row){throw new AssertionError("rolled back valid transfer");}
        };
        try(PendingBatch<String> tx=new PendingBatch<>(db,List.of(item),size)){
            try(OutputStream out=tx.open(item)){while(written[0]<size)out.write(block);}
            List<TransferProof> proofs=tx.commit(Map.of(item,hash.digest()),n->{
                require(n>progress[0]&&n<=size,"monotone progress");progress[0]=n;
            });
            require(proofs.size()==1&&proofs.get(0).size==size,"large receipt");
        }
    }
    static void boundary()throws Exception{
        Memory db=new Memory(Mode.PASS){
            public long available(){return Long.MAX_VALUE;}
        };
        ExpressInbox.Entry large=new ExpressInbox.Entry("test","2",Long.MAX_VALUE,null);
        try(PendingBatch<Integer> tx=new PendingBatch<>(db,List.of(large),large.size)){
            throw new AssertionError("reserve overflow should not admit the batch");
        }catch(PendingBatch.SpaceException expected){require(db.next==0,"no insert");}
        for(long value:new long[]{-1,0,HEADROOM-1,HEADROOM,HEADROOM+87,HEADROOM+88}){
            Memory store=new Memory(Mode.PASS){public long available(){return value;}};
            ExpressInbox.Entry test=new ExpressInbox.Entry("probe.txt","3",88,null);
            try(PendingBatch<Integer> tx=new PendingBatch<>(store,List.of(test),88)){
                require(value==HEADROOM+88,"admitted too early");
            }catch(PendingBatch.UnavailableException e){require(value<0,"unknown volume");}
             catch(PendingBatch.SpaceException e){require(value>=0&&value<HEADROOM+88,"low space");}
            require(store.next==0,"preflight must be read only");
        }
        Memory revoked=new Memory(Mode.PASS){public long available(){revoked=true;return Long.MAX_VALUE;}};
        try(PendingBatch<Integer> tx=new PendingBatch<>(revoked,manifest,3)){
            throw new AssertionError("lost authorization during probe");
        }catch(IllegalStateException expected){require(revoked.next==0,"no insert on revoke");}
        System.out.println("PASS: volume preflight unknown vs low, exact reserve, overflow and revocation");
    }
    public static void main(String[] args)throws Exception{
        boundary();
        for(Mode mode:Mode.values())scenario(mode);
        large();
        System.out.println("PASS: pending rows, 128 MiB + 16 MiB space budget, ordered SHA-256 readback, rollback on I/O, revoke, cancel and commit failure");
    }
}
