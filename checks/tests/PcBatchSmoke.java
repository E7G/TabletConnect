// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import local.tabletshare.FileTransfer.Source;
import local.tabletshare.PcFileBatch;
import java.io.*;
import java.net.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import static local.tabletshare.lyra.LyraExpressSmoke.*;

/** Synthetic data only. Never bind to the LAN or touch a document provider. */
public final class PcBatchSmoke {
    static int opens;
    static Source source(String name,long length,int salt) {
        return new Source(name,null,length,()->{
            opens++;
            return new InputStream(){
                long pos;
                public int read(){return pos==length?-1:(int)((pos++*31+salt)&255);}
                public int read(byte[] out,int off,int len){
                    if(len==0)return 0;
                    if(pos==length)return -1;
                    int n=(int)Math.min(length-pos,len);
                    for(int i=0;i<n;i++)out[off+i]=(byte)((pos+i)*31+salt);
                    pos+=n;
                    return n;
                }
            };
        });
    }
    static List<byte[]> invite(List<Source> files,boolean pc)throws Exception {
        return LyraExpress.invitation(files,"tablet","a","app",true,pc);
    }
    static void manifest(List<Source> files,int count)throws Exception {
        List<byte[]> frames=invite(files,true);
        require(frames.size()==count,"control frame count");
        ExpressInbox.Control c=new ExpressInbox.Control();
        for(int i=0;i<count;i++){
            byte[] frame=frames.get(i);
            boolean last=i==count-1;
            require(frame.length<=60000 && LyraExpress.completesBusiness(frame)==last,"one ACK per batch");
            LyraExpress.Frame joined=c.accept(LyraExpress.parse(frame));
            if(!last){require(joined==null,"no partial invitation");continue;}
            Map<Integer,Object> env=LyraProtocol.fields(joined.fields.get(1));
            require(Long.valueOf(1).equals(env.get(1))&&Long.valueOf(1).equals(env.get(3)),"verified invitation");
            List<ExpressInbox.Entry> rows=ExpressInbox.manifest((byte[])env.get(2));
            require(rows.size()==files.size(),"manifest count");
            for(int j=0;j<files.size();j++)
                require(rows.get(j).name.equals(files.get(j).name)&&rows.get(j).size==files.get(j).size,"manifest order");
        }
    }
    public static void main(String[] args)throws Exception{
        for(String name:List.of("../a","CON.txt","nul .txt","a?b","bad."))
            rejected(()->PcFileBatch.prepare(List.of(source(name,1,0))));
        rejected(()->PcFileBatch.prepare(Collections.nCopies(257,source("a",0,0))));
        rejected(()->PcFileBatch.prepare(List.of(source("a",16L<<30,0),source("b",1,0))));
        List<Source> nfc=PcFileBatch.prepare(List.of(source("é.txt",1,0),source("e\u0301.txt",1,1)));
        require(nfc.get(1).name.equals("e\u0301 (1).txt"),"NFC collision");
        List<Source> many=PcFileBatch.prepare(Collections.nCopies(256,source("测".repeat(78)+".bin",0,0)));
        manifest(many,2);
        List<byte[]> handheld=invite(many,false);
        require(handheld.size()==2 && !LyraExpress.completesBusiness(handheld.get(0))&&
            LyraExpress.completesBusiness(handheld.get(1)),"verified mobile split");
        ExpressInbox.Control mobile=new ExpressInbox.Control();
        require(mobile.accept(LyraExpress.parse(handheld.get(0)))==null,"no partial mobile invite");
        LyraExpress.Frame merged=mobile.accept(LyraExpress.parse(handheld.get(1)));
        require(ExpressInbox.manifest((byte[])LyraProtocol.fields(merged.fields.get(1)).get(2)).size()==256,"mobile reassembly");
        rejected(()->LyraExpress.invitation(many,"tablet","a","app",false,false));
        System.out.println("PASS: verified mobile 256-file split and reassembly; unpaired limit preserved");
        rejected(()->invite(List.of(new Source("a","a".repeat(110000),0,()->null)),true));
        System.out.println("PASS: PC batch preflight, 256 long names, split envelope, single ACK");
        long large=128L<<20;
        List<Source> files=PcFileBatch.prepare(List.of(source("report.txt",87,1),source("bulk.bin",large,2),
                source("REPORT.TXT",8193,3),source("Report (1).txt",0,4)));
        require(files.get(2).name.equals("REPORT (2).TXT"),"reserve original names");
        manifest(files,1);
        require(opens==0,"no pre-approval reads");
        byte[] key=new byte[16];new SecureRandom().nextBytes(key);
        InetAddress local=InetAddress.getLoopbackAddress();
        ExecutorService pool=Executors.newSingleThreadExecutor();
        try(ServerSocket server=new ServerSocket(0,1,local);LyraExpress sender=new LyraExpress(s->{})){
            Future<List<byte[]>> receiver=pool.submit(()->{
                List<byte[]> hashes=new ArrayList<>();
                try(Socket peer=server.accept();ExpressInbox.ChunkReader r=new ExpressInbox.ChunkReader()){
                    peer.setSoTimeout(10000);
                    DataInputStream in=new DataInputStream(peer.getInputStream());
                    int id=0;
                    for(Source file:files){
                        MessageDigest digest=MessageDigest.getInstance("SHA-256");
                        long offset=0;id++;
                        while(true){
                            int n=r.read(in,key,id,offset,file.size-offset);
                            if(n==0)break;
                            r.writeTo(OutputStream.nullOutputStream(),digest);
                            offset+=n;
                        }
                        require(offset==file.size,"length");
                        hashes.add(digest.digest());
                    }
                }
                return hashes;
            });
            sender.connect(local,LyraExpress.parse(LyraExpress.choice(1,LyraExpress.integer(3,server.getLocalPort()),
                    LyraExpress.node(5,4,key),LyraExpress.node(1,5,new byte[]{1}))));
            List<TransferProof> proofs=new ArrayList<>();
            int id=0;
            for(Source file:files){
                long[] progress={-1};
                proofs.add(sender.sendFile(++id,file,n->{
                    require(n>=progress[0]&&n<=file.size,"progress");progress[0]=n;
                }));
                require(progress[0]==file.size,"final progress");
            }
            TransferProof.requireBatch(proofs,4,large+87+8193);
            List<byte[]> hashes=receiver.get(12,TimeUnit.SECONDS);
            for(int i=0;i<files.size();i++)proofs.get(i).checkDigest(hashes.get(i));
            require(opens==4,"single read per document");
            System.out.println("PASS: PC batch loopback 128 MiB + two small + empty, SHA-256, progress and open count");
        }finally{pool.shutdownNow();}
    }
}
