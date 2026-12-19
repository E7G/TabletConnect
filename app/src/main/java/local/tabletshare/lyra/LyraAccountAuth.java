// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.math.BigInteger;
import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.security.spec.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import static local.tabletshare.lyra.LyraProtocol.*;

/** AccountPairHandshake client, reconstructed from the locally installed MiConnect.
 * Certificate validation and signing stay with the installation's identity provider.
 * No channel is ready until the authenticated server-finished challenge is checked.
 */
public final class LyraAccountAuth extends LyraAuth {
 public interface Identity {
  default byte[] accountFeature() throws GeneralSecurityException {throw new GeneralSecurityException("缺少同账号发现信息");}
  byte[] certificate() throws GeneralSecurityException;
  byte[] sign(byte[] challenge) throws GeneralSecurityException;
  PublicKey verifyPeer(byte[] certificate) throws GeneralSecurityException;
 }
 private static final byte[] HANDSHAKE_SALT=hex("329bfc53393655d75ab08398ca9191effaa337f2e0beb573b1f9a3d015576480");
 private final Identity identity;
 private volatile byte[] certifiedDigest;
 boolean sameVerifiedPeer(LyraAccountAuth other){
  if(other==null||other==this)return false;
  byte[] a=certifiedDigest,b=other.certifiedDigest;
  return a!=null&&b!=null&&phase==4&&other.phase==4&&ready()&&other.ready()&&MessageDigest.isEqual(a,b);
 }
 private PublicKey certifiedKey;
 static byte[] serverSalt(boolean cached){
  return cached?hex("5ed5a3f836f6b54f7b1efad02714d5177b8a1f0f19e369cc0be8d98ba6297317"):HANDSHAKE_SALT.clone();
 }
 InboundPair inbound()throws GeneralSecurityException{
  if(!ready()||phase!=4||certifiedKey==null)throw new GeneralSecurityException("设备会话未完成验证");
  return new InboundPair(identity,certifiedKey,certifiedDigest);
 }
 private KeyPair ephemeral;
 private byte[] random,peerRandom,publicKey,peerPublic,secret,handshakeKey,next;
 private int phase;
 public LyraAccountAuth(Identity identity){this.identity=Objects.requireNonNull(identity);}
 byte[] accountFeature()throws GeneralSecurityException{return identity.accountFeature();}
 private static byte[] hex(String text){byte[] b=new byte[text.length()/2];for(int i=0;i<b.length;i++)b[i]=(byte)Integer.parseInt(text.substring(i*2,i*2+2),16);return b;}
 private static byte[] fixed(BigInteger n){byte[] src=n.toByteArray(),out=new byte[32];int count=Math.min(32,src.length);System.arraycopy(src,src.length-count,out,32-count,count);return out;}
 private static byte[] required(Map<Integer,Object> f,int tag)throws GeneralSecurityException{Object v=f.get(tag);if(!(v instanceof byte[])||((byte[])v).length==0)throw new GeneralSecurityException("配对响应缺少字段 "+tag);return (byte[])v;}
 private static void equalNumber(Map<Integer,Object> f,int tag,int expected)throws GeneralSecurityException{if(!Long.valueOf(expected).equals(f.get(tag)))throw new GeneralSecurityException("配对协议字段 "+tag+" 预期 "+expected+"，实际 "+(f.get(tag) instanceof Long?f.get(tag):"缺少数值")+"；结构 "+shape(f));}
 private static String shape(Map<Integer,Object> fields){StringBuilder out=new StringBuilder();for(Map.Entry<Integer,Object> e:new TreeMap<>(fields).entrySet()){out.append(e.getKey()).append(':');Object v=e.getValue();out.append(v instanceof byte[]?"bytes["+((byte[])v).length+"]":v instanceof Long?v:"unknown").append(' ');}return out.toString();}
 private static byte[] envelope(int phase,int field,byte[] data){return concat(number(1,2),number(2,4),bytes(6,concat(number(1,phase),bytes(field,data))));}
 @Override byte[] start()throws GeneralSecurityException{
  if(phase!=0)throw new GeneralSecurityException("配对握手已启动");
  KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(new ECGenParameterSpec("secp256r1"));ephemeral=gen.generateKeyPair();
  ECPublicKey pub=(ECPublicKey)ephemeral.getPublic();publicKey=concat(new byte[]{4},fixed(pub.getW().getAffineX()),fixed(pub.getW().getAffineY()));
  random=new byte[32];new SecureRandom().nextBytes(random);
  byte[] suites=concat(number(1,1),bytes(2,random),number(3,16),number(4,8),bytes(5,concat(number(1,1),bytes(2,publicKey))));
  // Native ClientNotify carries SupportedCipherSuites and both key-derivation flags.
  phase=1;return envelope(1,2,concat(bytes(1,suites),bytes(2,number(1,1)),bytes(3,number(1,1))));
 }
 @Override void accept(byte[] message)throws GeneralSecurityException{
  String parsing="envelope";Map<Integer,Object> last=Collections.emptyMap();
  try{
   Map<Integer,Object> outer=fields(message);last=outer;equalNumber(outer,1,2);
   if(Long.valueOf(1).equals(outer.get(2))){Map<Integer,Object> error=fields(required(outer,3));throw new GeneralSecurityException("手机拒绝账号配对，错误码 "+error.getOrDefault(1,0L));}
   equalNumber(outer,2,4);
   parsing="account-frame";Map<Integer,Object> frame=fields(required(outer,6));last=frame;
   if(phase==1){
    equalNumber(frame,1,2);parsing="server-notify";Map<Integer,Object> notify=fields(required(frame,3));last=notify;parsing="selected-suite";Map<Integer,Object> suite=fields(required(notify,1));last=suite;
    equalNumber(suite,1,1);equalNumber(suite,3,16);equalNumber(suite,4,8);
    peerRandom=required(suite,2);parsing="public-key";Map<Integer,Object> key=fields(required(suite,5));last=key;equalNumber(key,1,1);peerPublic=required(key,2);
    if(peerRandom.length!=32||MessageDigest.isEqual(random,peerRandom)||peerPublic.length!=65||peerPublic[0]!=4)throw new GeneralSecurityException("手机配对随机量或公钥无效");
    ECPublicKey local=(ECPublicKey)ephemeral.getPublic();
    PublicKey peer=KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(new BigInteger(1,Arrays.copyOfRange(peerPublic,1,33)),new BigInteger(1,Arrays.copyOfRange(peerPublic,33,65))),local.getParams()));
    KeyAgreement ecdh=KeyAgreement.getInstance("ECDH");ecdh.init(ephemeral.getPrivate());ecdh.doPhase(peer,true);secret=ecdh.generateSecret();ephemeral=null;
    byte[] plain=crypt(Cipher.DECRYPT_MODE,secret,required(notify,2));
    try{
     parsing="credential";Map<Integer,Object> credential=fields(plain);last=credential;PublicKey certified=identity.verifyPeer(required(credential,1));
     Signature signature=Signature.getInstance("SHA256withECDSA");signature.initVerify(certified);signature.update(concat(peerPublic,publicKey));
     if(!signature.verify(required(credential,2)))throw new GeneralSecurityException("手机设备证书挑战签名无效");
     certifiedDigest=MessageDigest.getInstance("SHA-256").digest(required(credential,1));
     certifiedKey=certified;
    }finally{Arrays.fill(plain,(byte)0);}
    // Require the current original protocol's derivation flags; no weaker fallback.
    equalNumber(fields(required(notify,3)),1,1);equalNumber(fields(required(notify,4)),1,1);
    byte[] ownCredential=concat(bytes(1,identity.certificate()),bytes(2,identity.sign(concat(publicKey,peerPublic))));
    try{next=envelope(3,4,bytes(1,crypt(Cipher.ENCRYPT_MODE,secret,ownCredential)));}finally{Arrays.fill(ownCredential,(byte)0);}
    handshakeKey=hkdf(secret,HANDSHAKE_SALT,concat(random,peerRandom));phase=3;
   }else if(phase==3){
    equalNumber(frame,1,4);Map<Integer,Object> finished=fields(required(frame,5));byte[] challenge=crypt(Cipher.DECRYPT_MODE,handshakeKey,required(finished,1));
    try{if(!MessageDigest.isEqual(challenge,concat(secret,peerPublic)))throw new GeneralSecurityException("手机配对结束挑战不匹配");}finally{Arrays.fill(challenge,(byte)0);}
    // GetAuthResult returns this+0x70 (handshake SecretKey). The second salt
    // derives this+0xb0, the reconnect ticket key, not the live connection key.
    sessionKey=handshakeKey.clone();phase=4;wipeTransient();
   }else throw new GeneralSecurityException("配对握手顺序无效");
  }catch(IllegalArgumentException e){throw new GeneralSecurityException("配对格式 "+parsing+"："+e.getMessage()+"，上层 "+shape(last),e);}catch(GeneralSecurityException e){throw new GeneralSecurityException("配对阶段 "+phase+"："+e.getMessage(),e);}
 }
 @Override byte[] nextHandshake(){byte[] value=next;next=null;return value;}
 static byte[] crypt(int mode,byte[] key,byte[] data)throws GeneralSecurityException{
  byte[] iv=new byte[12];Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
  if(mode==Cipher.ENCRYPT_MODE)new SecureRandom().nextBytes(iv);else{if(data.length<28)throw new GeneralSecurityException("配对加密报文过短");System.arraycopy(data,0,iv,0,12);}
  c.init(mode,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,iv));
  return mode==Cipher.ENCRYPT_MODE?concat(iv,c.doFinal(data)):c.doFinal(data,12,data.length-12);
 }
 private void wipeTransient(){for(byte[] b:new byte[][]{random,peerRandom,secret,handshakeKey})if(b!=null)Arrays.fill(b,(byte)0);random=peerRandom=secret=handshakeKey=null;ephemeral=null;}
 @Override void clear(){super.clear();wipeTransient();certifiedKey=null;certifiedDigest=null;if(next!=null)Arrays.fill(next,(byte)0);next=null;phase=-1;}
}
