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
        final Map<Integer,TransferProof> links=new HashMap<>();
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
        public void rememberPublished(Integer row,TransferProof proof){
            require(published&&links.put(row,proof)==null,"no links before commit or duplicates");
            if(row==2)throw new IllegalStateException("optional UI unavailable");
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
            require(db.links.get(2)==proofs.get(0)&&db.links.get(1)==proofs.get(1),"match exact proof identities");
            rejected(()->tx.commit(hashes,n->{}));
        }catch(PendingBatch.SpaceException e){require(mode==Mode.SPACE&&db.next==0,"preflight before insert");}
        catch(IllegalStateException e){require(mode==Mode.REVOKE,"unexpected revocation");}
        catch(InterruptedIOException e){require(mode==Mode.CANCEL&&Thread.interrupted(),"cancel survives rollback");}
        catch(IOException e){require(mode!=Mode.PASS&&mode!=Mode.CANCEL&&mode!=Mode.REVOKE&&mode!=Mode.SPACE,"wrong failure");}
        require(db.published==(mode==Mode.PASS)&&db.rows.containsKey(0),"preserve existing download");
        require(db.links.size()==(db.published?2:0),"only committed receipts get links");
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
    static void lostPublicationReply()throws Exception {
        for(PendingBatch.State firstState:PendingBatch.State.values()){
            for(PendingBatch.State secondState:PendingBatch.State.values()){
                Map<Integer,PendingBatch.State> states=Map.of(1,firstState,2,secondState);
                Set<Integer> removed=new HashSet<>();
                PendingBatch.Publication<Integer> provider=new PendingBatch.Publication<Integer>(){
                    public PendingBatch.State state(Integer n){return states.get(n);}
                    public void deleteIfPending(Integer n){
                        require(states.get(n)==PendingBatch.State.PENDING&&removed.add(n),"never delete visible or unknown");
                    }
                };
                boolean all=!states.containsValue(PendingBatch.State.PENDING)&&!states.containsValue(PendingBatch.State.UNKNOWN);
                try{
                    provider.reconcile(List.of(1,2),new IOException("lost response"));
                    require(all,"no success without positive evidence for each row");
                }catch(PendingBatch.PublicationUnknown uncertain){
                    require(!all,"recover committed publication");
                    provider.discard(1);provider.discard(2);
                }
                for(Integer n:states.keySet())
                    require(removed.contains(n)==(states.get(n)==PendingBatch.State.PENDING),"conditional rollback");
            }
        }
        System.out.println("PASS: lost provider reply, 9 pairs of pending, visible and unknown rows, conditional rollback");
    }
    static void recentDeliveries()throws Exception{
        ExpressInbox.ScreenWindow<Object> w=new ExpressInbox.ScreenWindow<>();
        var epoch=w.epoch();
        TransferProof first=TransferProof.copy("same.txt",3,new ByteArrayInputStream(bytes),null,()->{});
        TransferProof second=TransferProof.copy("same.txt",3,new ByteArrayInputStream(bytes),null,()->{});
        TransferProof empty=TransferProof.copy("zero",0,new ByteArrayInputStream(new byte[0]),null,()->{});
        Object a=new Object(),b=new Object();
        List<TransferProof> saved=new ArrayList<>(List.of(first,empty));
        require(w.admit(epoch,a,"a")&&!w.finish(b,epoch,"a",saved,1,0)&&w.current()==a,"wrong worker");
        require(w.finish(a,epoch,"a",saved,1,10),"commit A");
        var privateTap=w.receipt(epoch,"a",saved,10);
        saved.clear();
        var one=w.recent(10).get(0);
        require(one.bytes==3&&one.count==2&&one.source==1,"immutable batch");
        require(w.admit(epoch,b,"b")&&w.details(one,true,11).get(1)==empty,"before UI post");
        require(privateTap.resolve(privateTap.token,true,11).isEmpty(),"notification not extended");
        require(w.finish(b,epoch,"b",List.of(second),3,12),"commit B");
        var two=w.recent(12).get(0);
        require(w.details(one,true,13).get(0)==first&&w.details(two,true,13).get(0)==second,"identity");
        require(w.details(two,false,13).isEmpty()&&w.details(null,true,13).isEmpty(),"locked or unknown");
        try{w.details(one,true,13).clear();throw new AssertionError("mutable");}catch(UnsupportedOperationException expected){}
        require(w.admit(epoch,a,"bad")&&w.finish(a,epoch,"bad",List.of(),2,14),"failed transfer");
        require(w.recent(300009).size()==2&&w.details(one,true,300010).isEmpty()&&
            w.recent(300010).get(0)==two&&w.recent(300012).isEmpty(),"independent expiry");
        for(int i=0;i<6;i++){
            require(w.admit(epoch,a,"c")&&w.finish(a,epoch,"c",List.of(first),2,400000+i),"burst");
        }
        var rows=w.recent(400006);
        require(rows.size()==5&&rows.get(0).created==400005&&rows.get(4).created==400001,"bounded newest first");
        w.clearRecent();
        require(w.details(rows.get(0),true,400007).isEmpty()&&w.recent(400007).isEmpty(),"forget without deleting");
        for(int i=0;i<200;i++){
            var e=w.epoch();
            require(w.admit(e,a,"x"),"admit");
            Thread done=new Thread(()->w.finish(a,e,"x",List.of(first),1,1));
            done.start();
            w.revoke();
            done.join();
            require(w.current()==null&&w.recent(2).isEmpty(),"screen-off during finish");
        }
        require(w.admit(w.epoch(),b,"d")&&w.finish(b,w.epoch(),"d",List.of(second),3,4),"new unlock");
        var d=w.recent(4).get(0);
        w.revoke();
        require(w.details(d,true,5).isEmpty(),"old unlock");
        System.out.println("PASS: recent automatic deliveries, exact batches, capacity, clear, expiry, 200 revoke races");
    }
    static void receiptAction()throws Exception{
        ExpressInbox.ScreenWindow<Object> w=new ExpressInbox.ScreenWindow<>();
        ExpressInbox.ScreenWindow.Epoch epoch=w.epoch();
        TransferProof first=TransferProof.copy("test.txt",3,new ByteArrayInputStream(bytes),null,()->{});
        TransferProof duplicate=TransferProof.copy("test.txt",3,new ByteArrayInputStream(bytes),null,()->{});
        List<TransferProof> two=new ArrayList<>(List.of(first,duplicate));
        Object a=new Object(), b=new Object();
        require(w.receipt(epoch,null,two,1)==null,"missing batch");
        require(w.admit(epoch,a,"stop-a")&&w.receipt(epoch,"stop-a",two,1)==null,"in progress");
        require(w.release(a)&&w.receipt(epoch,"stop-b",two,1)==null,"foreign action");
        require(w.receipt(epoch,"stop-a",List.of(),1)==null,"no readback");
        ExpressInbox.ScreenWindow.Receipt r=w.receipt(epoch,"stop-a",two,2);
        two.clear();
        String token=r.token;
        require(r.resolve(null,true,3).isEmpty()&&r.resolve("stop-a",true,3).isEmpty(),"not the stop token");
        require(r.resolve(token,true,1).isEmpty()&&r.resolve(token,false,3).isEmpty(),"clock or lock");
        List<TransferProof> seen=r.resolve(token,true,30001);
        require(seen.size()==2&&seen.get(0)==first&&seen.get(1)==duplicate,"identity and order");
        try{seen.clear();throw new AssertionError("mutable receipt");}catch(UnsupportedOperationException expected){}
        require(r.resolve(token,true,30002).isEmpty(),"deadline");
        ExpressInbox.ScreenWindow.Receipt newer=w.receipt(epoch,"stop-a",seen,30003);
        require(w.admit(epoch,b,"stop-b")&&newer.resolve(newer.token,true,30004).isEmpty(),"before new UI callback");
        require(w.release(b)&&newer.resolve(newer.token,true,30005).isEmpty(),"replaced batch");
        ExpressInbox.ScreenWindow.Receipt second=w.receipt(epoch,"stop-b",List.of(duplicate),30006);
        require(second.resolve(token,true,30006).isEmpty()&&second.resolve(newer.token,true,30006).isEmpty(),"stale tap");
        require(second.resolve(second.token,true,30007).get(0)==duplicate,"fresh batch");
        w.revoke();
        require(second.resolve(second.token,true,30008).isEmpty()&&w.receipt(epoch,"stop-b",seen,30008)==null,"revoked");
        require(w.admit(w.epoch(),a,"stop-b")&&w.release(a)&&second.resolve(second.token,true,30009).isEmpty(),"epoch");
        System.out.println("PASS: private receipt action, exact published identities, timeout, replacement and lock epoch");
    }
    static void senderHashes()throws Exception{
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        String checksum=TransferProof.copy(first.name,3,new ByteArrayInputStream(bytes),null,()->{}).sha256;
        for(String hash:new String[]{null,checksum.toUpperCase(Locale.ROOT),"0".repeat(64)}){
            boolean invalid=hash!=null&&!checksum.equalsIgnoreCase(hash);
            ExpressInbox.Entry item=new ExpressInbox.Entry(first.name,"first",3,hash);
            Memory store=new Memory(Mode.PASS);
            try(PendingBatch<Integer> tx=new PendingBatch<>(store,List.of(item,empty),3)){
                tx.open(empty).close();
                try(OutputStream output=tx.open(item)){output.write(bytes);}
                List<TransferProof> receipts=tx.commit(Map.of(item,digest.digest(bytes),empty,digest.digest()),n->{});
                require(!invalid,"publisher accepted different sender digest despite matching local bytes");
                require(receipts.get(0).sha256.equals(checksum),"wrong readback");
                require(receipts.get(0).senderMatched==(hash!=null)&&!receipts.get(1).senderMatched,
                        "sender evidence must be per row, never inferred");
            }catch(IOException e){require(invalid,"unexpected local save error");}
            require(store.published!=invalid&&store.deletes==(invalid?2:0),"publisher rollback");
        }
        System.out.println("PASS: mixed sender/local SHA-256 evidence, mismatched manifest rejected before publishing");
    }
    public static void main(String[] args)throws Exception{
        receiptAction();
        recentDeliveries();
        senderHashes();
        lostPublicationReply();
        boundary();
        for(Mode mode:Mode.values())scenario(mode);
        large();
        System.out.println("PASS: pending rows, 128 MiB + 16 MiB space budget, ordered SHA-256 readback, rollback on I/O, revoke, cancel and commit failure");
    }
}
