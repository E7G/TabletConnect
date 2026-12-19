// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.math.BigInteger;
import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.security.spec.*;
import java.util.*;
import javax.crypto.*;
import static local.tabletshare.lyra.LyraProtocol.*;

/** Per-request authentication. Only the already certified active peer may open a new stream.
 * Wire reference: HyperClix transport/auth.rs (MIT). No key tickets or identity cache on disk. */
final class InboundPair extends LyraAuth {
 private final LyraAccountAuth.Identity identity;
 private final PublicKey pinned;
 private final byte[] fingerprint;
 private int phase;
 private boolean cached;
 private byte[] self,remote,secret,pending,embedded;
 InboundPair(LyraAccountAuth.Identity identity,PublicKey pinned,byte[] fingerprint){
  this.identity=Objects.requireNonNull(identity);this.pinned=Objects.requireNonNull(pinned);
  this.fingerprint=Objects.requireNonNull(fingerprint).clone();
 }
 private static void check(boolean ok)throws GeneralSecurityException{if(!ok)throw new GeneralSecurityException("电脑互传认证失败");}
 private static byte[] raw(Map<Integer,Object> f,int tag)throws GeneralSecurityException{
  Object v=f.get(tag);check(v instanceof byte[] && ((byte[])v).length>0);return (byte[])v;
 }
 private static boolean eq(Map<Integer,Object> f,int tag,long value){return Long.valueOf(value).equals(f.get(tag));}
 private byte[] wrap(int phase,byte[] payload){
  return concat(number(1,cached?4:2),number(2,cached?5:4),bytes(cached?7:6,concat(number(1,phase),bytes(phase+1,payload))));
 }
 private static byte[] fixed(BigInteger n){
  byte[] buf=n.toByteArray(),out=new byte[32];int size=Math.min(32,buf.length);
  System.arraycopy(buf,buf.length-size,out,32-size,size);return out;
 }
 byte[] step(byte[] request)throws GeneralSecurityException{
  try {
   check((phase==0||phase==1)&&request.length<=16384);
   Map<Integer,Object> top=fields(request);
   if(phase==0)cached=eq(top,1,4);
   check(eq(top,1,cached?4:2)&&eq(top,2,cached?5:4));
   Map<Integer,Object> frame=fields(raw(top,cached?7:6));
   check(eq(frame,1,phase==0?1:3));
   if(phase==0){
    Map<Integer,Object> hello=fields(raw(frame,2)),suite=fields(raw(hello,1));
    if(cached)check(eq(hello,2,4));
    int cap=cached?64:16,cipher=cached?2:8;
    check(eq(suite,1,1)&&eq(suite,3,cap)&&eq(suite,4,cipher));
    Map<Integer,Object> point=fields(raw(suite,5));remote=raw(point,2);
    byte[] remoteNonce=raw(suite,2),nonce=new byte[32];new SecureRandom().nextBytes(nonce);
    check(eq(point,1,1)&&remote.length==65&&remote[0]==4&&remoteNonce.length==32);
    KeyPairGenerator g=KeyPairGenerator.getInstance("EC");g.initialize(new ECGenParameterSpec("secp256r1"));
    KeyPair kp=g.generateKeyPair();ECPublicKey pub=(ECPublicKey)kp.getPublic();
    self=concat(new byte[]{4},fixed(pub.getW().getAffineX()),fixed(pub.getW().getAffineY()));
    PublicKey client=KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(
     new ECPoint(new BigInteger(1,Arrays.copyOfRange(remote,1,33)),new BigInteger(1,Arrays.copyOfRange(remote,33,65))),pub.getParams()));
    KeyAgreement agreement=KeyAgreement.getInstance("ECDH");agreement.init(kp.getPrivate());agreement.doPhase(client,true);
    secret=agreement.generateSecret();
    pending=hkdf(secret,LyraAccountAuth.serverSalt(cached),concat(remoteNonce,nonce));
    byte[] sign=identity.sign(concat(self,remote));
    byte[] plain=cached?sign:concat(bytes(1,identity.certificate()),bytes(2,sign));
    byte[] enc;
    try{enc=LyraAccountAuth.crypt(Cipher.ENCRYPT_MODE,secret,plain);}finally{Arrays.fill(plain,(byte)0);}
    byte[] ours=concat(number(1,1),bytes(2,nonce),number(3,cap),number(4,cipher),bytes(5,concat(number(1,1),bytes(2,self))));
    phase=1;
    return wrap(2,concat(bytes(1,ours),bytes(2,enc),bytes(cached?4:3,number(1,1)),bytes(cached?5:4,number(1,1))));
   }
   Map<Integer,Object> finished=fields(raw(frame,4));
   byte[] plain=LyraAccountAuth.crypt(Cipher.DECRYPT_MODE,secret,raw(finished,1));
   try{
    byte[] signature=plain;
    if(!cached){
     Map<Integer,Object> cred=fields(plain);
     check(MessageDigest.isEqual(fingerprint,MessageDigest.getInstance("SHA-256").digest(raw(cred,1))));
     signature=raw(cred,2);
    }
    Signature verify=Signature.getInstance("SHA256withECDSA");verify.initVerify(pinned);
    verify.update(concat(remote,self));check(verify.verify(signature));
   }finally{Arrays.fill(plain,(byte)0);}
   if(finished.containsKey(2))embedded=LyraAccountAuth.crypt(Cipher.DECRYPT_MODE,pending,raw(finished,2));
   byte[] proof=concat(secret,self);
   try{
    byte[] result=wrap(4,bytes(1,LyraAccountAuth.crypt(Cipher.ENCRYPT_MODE,pending,proof)));
    sessionKey=pending;pending=null;phase=2;Arrays.fill(secret,(byte)0);secret=null;return result;
   }finally{Arrays.fill(proof,(byte)0);}
  }catch(GeneralSecurityException | RuntimeException e){clear();throw new GeneralSecurityException("入站设备验证未通过",e);}
 }
 byte[] takeEmbedded(){byte[] data=embedded;embedded=null;return data;}
 @Override void clear(){
  super.clear();phase=-1;
  for(byte[] b:new byte[][]{secret,pending,embedded,fingerprint})if(b!=null)Arrays.fill(b,(byte)0);
  secret=pending=embedded=null;
 }
}
