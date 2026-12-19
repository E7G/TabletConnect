// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;
import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.ECPoint;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import javax.crypto.spec.GCMParameterSpec;
import java.math.BigInteger;
import java.util.*;
import static local.tabletshare.lyra.LyraProtocol.*;

/** Implements the original normal key-agreement branch; no account credentials. */
class LyraAuth {
 private KeyPair pair;private final byte[] random=new byte[32];protected byte[] sessionKey;
 byte[] nextHandshake(){return null;}
 void clear(){if(sessionKey!=null)Arrays.fill(sessionKey,(byte)0);sessionKey=null;pair=null;Arrays.fill(random,(byte)0);}
 private static byte[] fixed(BigInteger value){byte[] source=value.toByteArray(),out=new byte[32];int count=Math.min(32,source.length);System.arraycopy(source,source.length-count,out,32-count,count);return out;}
 byte[] start() throws GeneralSecurityException {
  KeyPairGenerator generator=KeyPairGenerator.getInstance("EC");generator.initialize(new ECGenParameterSpec("secp256r1"));pair=generator.generateKeyPair();new SecureRandom().nextBytes(random);
  ECPublicKey pub=(ECPublicKey)pair.getPublic();
  byte[] publicKey=concat(new byte[]{4},fixed(pub.getW().getAffineX()),fixed(pub.getW().getAffineY()));
  byte[] genericKey=concat(number(1,1),bytes(2,publicKey));
  // HandshakeBase/KeyAgreeHandshake: version=1, random=32, cipher mask=2,
  // ordinary key-agreement protocol=0x20, ECDH P-256 uncompressed public key.
  byte[] suites=concat(number(1,1),bytes(2,random),number(3,32),number(4,2),bytes(5,genericKey));
  byte[] notify=bytes(1,suites);
  byte[] keyAgree=concat(number(1,1),bytes(2,notify));
  return concat(number(1,5),number(2,6),bytes(8,keyAgree));
 }
 String describe(byte[] message){
  Map<Integer,Object> f=fields(message);
  return "鉴权类型="+f.getOrDefault(1,0L)+"，消息类型="+f.getOrDefault(2,0L)+"，"+message.length+" 字节";
 }
 boolean ready(){return sessionKey!=null;}
 void accept(byte[] message) throws GeneralSecurityException {
  Map<Integer,Object> envelope=fields(message);
  if(!Long.valueOf(5).equals(envelope.get(1))||!Long.valueOf(6).equals(envelope.get(2))||!(envelope.get(8) instanceof byte[]))throw new GeneralSecurityException("Unexpected authentication response");
  Map<Integer,Object> agreement=fields((byte[])envelope.get(8));
  if(!Long.valueOf(2).equals(agreement.get(1))||!(agreement.get(3) instanceof byte[]))throw new GeneralSecurityException("Unexpected key agreement phase");
  Map<Integer,Object> notify=fields((byte[])agreement.get(3));
  if(!(notify.get(1) instanceof byte[]))throw new GeneralSecurityException("Missing selected cipher suite");
  Map<Integer,Object> suite=fields((byte[])notify.get(1));
  if(!Long.valueOf(1).equals(suite.get(1))||!Long.valueOf(32).equals(suite.get(3))||!Long.valueOf(2).equals(suite.get(4)))throw new GeneralSecurityException("Unsupported selected cipher suite");
  byte[] peerRandom=(byte[])suite.get(2);Map<Integer,Object> key=fields((byte[])suite.get(5));byte[] raw=(byte[])key.get(2);
  if(peerRandom==null||peerRandom.length!=32||!Long.valueOf(1).equals(key.get(1))||raw==null||raw.length!=65||raw[0]!=4)throw new GeneralSecurityException("Invalid ECDH public key");
  ECPublicKey local=(ECPublicKey)pair.getPublic();
  ECPoint point=new ECPoint(new BigInteger(1,Arrays.copyOfRange(raw,1,33)),new BigInteger(1,Arrays.copyOfRange(raw,33,65)));
  PublicKey peer=KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(point,local.getParams()));
  KeyAgreement ecdh=KeyAgreement.getInstance("ECDH");ecdh.init(pair.getPrivate());ecdh.doPhase(peer,true);
  byte[] salt=new byte[]{0x5e,(byte)0xd5,(byte)0xa3,(byte)0xf8,0x36,(byte)0xf6,(byte)0xb5,0x4f,0x7b,0x1e,(byte)0xfa,(byte)0xd0,0x27,0x14,(byte)0xd5,0x17,0x7b,(byte)0x8a,0x1f,0x0f,0x19,(byte)0xe3,0x69,(byte)0xcc,0x0b,(byte)0xe8,(byte)0xd9,(byte)0x8b,(byte)0xa6,0x29,0x73,0x17};
  sessionKey=hkdf(ecdh.generateSecret(),salt,concat(random,peerRandom));
 }
 static byte[] hkdf(byte[] secret,byte[] salt,byte[] info) throws GeneralSecurityException {
  Mac hmac=Mac.getInstance("HmacSHA256");hmac.init(new SecretKeySpec(salt,"HmacSHA256"));byte[] prk=hmac.doFinal(secret);hmac.init(new SecretKeySpec(prk,"HmacSHA256"));return hmac.doFinal(concat(info,new byte[]{1}));
 }
 byte[] encrypt(byte[] plain) throws GeneralSecurityException {
  if(!ready())throw new GeneralSecurityException("Authentication key unavailable");byte[] iv=new byte[12];new SecureRandom().nextBytes(iv);Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(sessionKey,"AES"),new GCMParameterSpec(128,iv));return concat(iv,cipher.doFinal(plain));
 }
 byte[] decrypt(byte[] encrypted) throws GeneralSecurityException {
  if(!ready()||encrypted.length<28)throw new GeneralSecurityException("Invalid authenticated ciphertext");Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(sessionKey,"AES"),new GCMParameterSpec(128,Arrays.copyOfRange(encrypted,0,12)));return cipher.doFinal(Arrays.copyOfRange(encrypted,12,encrypted.length));
 }
}
