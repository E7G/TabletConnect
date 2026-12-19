// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.*;
import static local.tabletshare.lyra.LyraExpressSmoke.*;

final class TransferProofCheck {
    private static ByteArrayInputStream input(byte[] data) {return new ByteArrayInputStream(data);}
    static void run() throws Exception {
        byte[] data=new byte[311111];
        new Random(23).nextBytes(data);
        ByteArrayOutputStream sink=new ByteArrayOutputStream();
        TransferProof p=TransferProof.copy("sample.bin",data.length,input(data),sink,()->{});
        require(Arrays.equals(sink.toByteArray(),data),"copy");
        p.verify(input(sink.toByteArray()),()->{});
        p.checkDigest(java.security.MessageDigest.getInstance("SHA-256").digest(data));
        byte[] corrupt=data.clone();corrupt[65535]^=1;
        rejected(()->p.verify(input(corrupt),()->{}));
        rejected(()->p.verify(input(Arrays.copyOf(data,data.length-1)),()->{}));
        rejected(()->p.verify(input(Arrays.copyOf(data,data.length+1)),()->{}));
        rejected(()->p.checkDigest(new byte[32]));
        rejected(()->TransferProof.copy("bad",0,input(data),sink,()->{}));
        TransferProof empty=TransferProof.copy("empty",0,input(new byte[0]),null,()->{});
        require(empty.sha256.equals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),"empty hash");
        ByteArrayOutputStream aborted=new ByteArrayOutputStream();
        int[] visits={0};
        try{
            TransferProof.copy("stop",data.length,input(data),aborted,()->{
                if(++visits[0]==4)throw new CancellationException();
            });
            throw new AssertionError("grant revocation");
        }catch(CancellationException expected){require(aborted.size()==65536,"revoked before write");}
        Thread.currentThread().interrupt();
        try{rejected(()->p.verify(input(data),()->{}));}finally{Thread.interrupted();}
        CompletableFuture<TransferProof> done=CompletableFuture.completedFuture(p);
        require(TransferProof.confirm(done,p.name,p.size,p.size)==p,"writer receipt");
        rejected(()->TransferProof.confirm(done,p.name,p.size,p.size-1));
        rejected(()->TransferProof.confirm(done,"other",p.size,p.size));
        rejected(()->TransferProof.confirm(null,p.name,p.size,p.size));
        CompletableFuture<TransferProof> failed=new CompletableFuture<>();
        failed.completeExceptionally(new IOException("late close failure"));
        rejected(()->TransferProof.confirm(failed,p.name,p.size,p.size));
        CompletableFuture<TransferProof> cancelled=new CompletableFuture<>();
        cancelled.cancel(true);
        rejected(()->TransferProof.confirm(cancelled,p.name,p.size,p.size));
        rejected(()->TransferProof.requireBatch(Collections.singletonList(p),2,p.size));
        rejected(()->TransferProof.requireBatch(Collections.singletonList(p),1,p.size+1));
        TransferProof.requireBatch(Arrays.asList(p,empty),2,p.size);

        for(int size:new int[]{1,1099,1100,1101,1201,47003,65535}){
            int parts=LyraProtocol.segmentCount(size,0);
            require(parts==(size+1099)/1100,"fragment count");
            byte[] message=Arrays.copyOf(data,size);
            ByteArrayOutputStream joined=new ByteArrayOutputStream();
            for(int i=0;i<parts;i++){
                byte[] raw=LyraProtocol.segment(message,i,51+i,9);
                ByteBuffer b=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
                require(b.getInt()==0x12345678&&b.get()==81&&b.get()==parts-i-1&&b.getShort()==128,"KCP header");
                require(b.getInt()==0&&b.getInt()==51+i&&b.getInt()==9,"sequence");
                int n=b.getInt();require(n==b.remaining()&&n<=1100,"fragment size");
                joined.write(raw,24,n);
            }
            require(Arrays.equals(joined.toByteArray(),message),"reassembled");
        }
        rejected(()->LyraProtocol.segmentCount(65536,0));
        rejected(()->LyraProtocol.segmentCount(1101,127));
        System.out.println("PASS: SHA-256 readback, same-length corruption, cancellation, writer completion, batch totals, KCP split 1..65535");
    }
}
