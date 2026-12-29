// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.nio.ByteBuffer;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import javax.crypto.spec.IvParameterSpec;

final class WfdFixtures {
    static List<byte[]> packets(byte[] avc,byte[] key,int start,boolean bounded) throws Exception {
        byte[] iv = new byte[16];
        new java.security.SecureRandom().nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/CBC/NoPadding");
        c.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key,0,16,"AES"),new IvParameterSpec(iv));
        int n=avc.length & ~15;
        ByteBuffer pes=ByteBuffer.allocate(26+avc.length);
        pes.putInt(0x1e0).putShort((short)(bounded?avc.length+20:0))
            .put(new byte[]{(byte)128,1,17,(byte)128}).put(iv)
            .put(c.doFinal(avc,0,n)).put(avc,n,avc.length-n).flip();
        return split(pes,start);
    }
    static List<byte[]> pcPackets(byte[] avc,int start){
        ByteBuffer pes=ByteBuffer.allocate(9+avc.length);
        pes.putInt(0x1e0).putShort((short)(avc.length+3>65535?0:avc.length+3))
            .put(new byte[]{(byte)128,0,0}).put(avc).flip();
        return split(pes,start);
    }
    private static List<byte[]> split(ByteBuffer pes,int start){
        List<byte[]> result=new ArrayList<>();
        while(pes.hasRemaining()){
            int len=Math.min(184,pes.remaining()), seq=start+result.size();
            ByteBuffer out=ByteBuffer.allocate(12+188);
            out.put((byte)128).put((byte)33).putShort((short)seq).putInt(0).putInt(42);
            out.put((byte)0x47).put((byte)(result.isEmpty()?0x41:1)).put((byte)1);
            out.put((byte)((len==184?16:48)|(seq&15)));
            if(len<184){
                out.put((byte)(183-len));
                out.position(out.capacity()-len);
            }
            byte[] payload=new byte[len];pes.get(payload);out.put(payload);
            result.add(out.array());
        }
        return result;
    }
}
