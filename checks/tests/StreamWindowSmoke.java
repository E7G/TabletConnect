// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.*;
import java.nio.ByteBuffer;
import java.security.*;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** No network, files, credentials or Android storage. Drive the production
 * decoder with generated in-memory TCP frames under a restricted Java heap. */
public final class StreamWindowSmoke {
    static final int MIB=1024*1024;
    static final int STREAM=-7;
    static void ok(boolean b) { if(!b)throw new AssertionError(); }
    static final class Generator {
        final byte[] key=new byte[16];
        int seq;
        Generator(){new SecureRandom().nextBytes(key);}
        byte[] frame(int n,long pos,MessageDigest expected)throws Exception{
            byte[] meta=LyraExpress.streamlet(STREAM,pos,n);
            byte[] input=new byte[n+meta.length+2];
            for(int j=0;j<n;j++)input[j]=(byte)((j*31)^(pos>>>12)^seq);
            if(expected!=null)expected.update(input,0,n);
            System.arraycopy(meta,0,input,n,meta.length);
            ByteBuffer.wrap(input).putShort(input.length-2,(short)meta.length);
            byte[] iv=ByteBuffer.allocate(12).putLong(0).putInt(++seq).array();
            Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
            aes.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,iv));
            byte[] encrypted=aes.doFinal(input);
            int bytes=encrypted.length-16;
            return ByteBuffer.allocate(10+12+encrypted.length).putShort((short)0)
                .putInt(seq).putInt(12+encrypted.length).put(iv)
                .put(encrypted,bytes,16).put(encrypted,0,bytes).array();
        }
    }
    static DataInputStream in(byte[] bytes){
        return new DataInputStream(new ByteArrayInputStream(bytes));
    }
    static void reject(ExpressInbox.ChunkReader r,Generator g,byte[] frame,int id,long offset,long left)throws Exception{
        try{r.read(in(frame),g.key,id,offset,left);throw new AssertionError("invalid frame");}
        catch(IOException|GeneralSecurityException expected){}
        try{r.writeTo(OutputStream.nullOutputStream(),MessageDigest.getInstance("SHA-256"));throw new AssertionError("stale data");}
        catch(IOException expected){}
    }
    public static void main(String[] args)throws Exception{
        Generator g=new Generator();
        long bytes=0;
        try(ExpressInbox.ChunkReader r=new ExpressInbox.ChunkReader()){
            // Reuse the same buffers across full-size chunks, a short final
            // chunk, an empty stream and a different stream starting at zero.
            for(int size:new int[]{128*MIB,0,88,3*MIB+3}){
                MessageDigest expected=MessageDigest.getInstance("SHA-256");
                MessageDigest got=MessageDigest.getInstance("SHA-256");
                int cursor=0;
                while(cursor<size){
                    int n=Math.min(4*MIB,size-cursor);
                    byte[] packet=g.frame(n,cursor,expected);
                    ok(r.read(in(packet),g.key,STREAM,cursor,size-cursor)==n);
                    r.writeTo(OutputStream.nullOutputStream(),got);
                    cursor+=n;bytes+=n;
                }
                ok(r.read(in(g.frame(0,cursor,null)),g.key,STREAM,cursor,0)==0);
                ok(Arrays.equals(expected.digest(),got.digest()));
            }
            long offset=(1L<<32)+11;
            byte[] frame=g.frame(29,offset,null);
            ok(r.read(in(frame),g.key,STREAM,offset,29)==29);
            reject(r,g,frame,STREAM,11,29);
            reject(r,g,frame,STREAM+1,offset,29);
            reject(r,g,frame,STREAM,offset,28);
            reject(r,g,Arrays.copyOf(frame,frame.length-1),STREAM,offset,29);
            reject(r,g,g.frame(0,offset,null),STREAM,offset,29);
            frame[22]^=1;
            reject(r,g,frame,STREAM,offset,29);
            reject(r,g,ByteBuffer.allocate(10).putInt(6,Integer.MAX_VALUE).array(),STREAM,offset,29);
        }
        System.out.println("PASS: in-memory MiExpress SHA-256 for 4 streams ("+bytes+
            " bytes), including 128 MiB and empty; 64-bit offsets, GCM, truncation, stale data rejection");
    }
}
