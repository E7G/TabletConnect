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

/** Independent peer fixture for transcript binding, challenge authentication and state order. */
public final class AccountPairSmoke {
 static byte[] raw(PublicKey key){ECPublicKey p=(ECPublicKey)key;byte[] b=new byte[65];b[0]=4;put(b,1,p.getW().getAffineX());put(b,33,p.getW().getAffineY());return b;}
 static void put(byte[] out,int at,BigInteger v){byte[] b=v.toByteArray();System.arraycopy(b,Math.max(0,b.length-32),out,at+Math.max(0,32-b.length),Math.min(32,b.length));}
 static KeyPair key()throws Exception{KeyPairGenerator g=KeyPairGenerator.getInstance("EC");g.initialize(new ECGenParameterSpec("secp256r1"));return g.generateKeyPair();}
 static byte[] get(Map<Integer,Object> f,int n){return (byte[])f.get(n);}
 static byte[] sign(KeyPair p,byte[] data)throws Exception{Signature s=Signature.getInstance("SHA256withECDSA");s.initSign(p.getPrivate());s.update(data);return s.sign();}
 static byte[] aes(int mode,byte[] key,byte[] value)throws Exception{Cipher c=Cipher.getInstance("AES/GCM/NoPadding");byte[] iv=mode==Cipher.ENCRYPT_MODE?new byte[12]:Arrays.copyOf(value,12);c.init(mode,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,iv));return mode==Cipher.ENCRYPT_MODE?concat(iv,c.doFinal(value)):c.doFinal(value,12,value.length-12);}
 static byte[] hkdf(byte[] secret,String salt,byte[] info)throws Exception{byte[] s=new byte[32];for(int i=0;i<32;i++)s[i]=(byte)Integer.parseInt(salt.substring(i*2,i*2+2),16);Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(s,"HmacSHA256"));byte[] prk=m.doFinal(secret);m.init(new SecretKeySpec(prk,"HmacSHA256"));return m.doFinal(concat(info,new byte[]{1}));}
 static byte[] message(int state,int tag,byte[] payload){return concat(number(1,2),number(2,4),bytes(6,concat(number(1,state),bytes(tag,payload))));}
 static void run(int tamper)throws Exception{
  KeyPair phone=key(),tablet=key(),ephemeral=key();byte[] phoneRandom=new byte[32];new SecureRandom().nextBytes(phoneRandom);
  LyraAccountAuth client=new LyraAccountAuth(new LyraAccountAuth.Identity(){public byte[] certificate(){return tablet.getPublic().getEncoded();}public byte[] sign(byte[] value)throws GeneralSecurityException{try{return AccountPairSmoke.sign(tablet,value);}catch(Exception e){throw new GeneralSecurityException(e);}}public PublicKey verifyPeer(byte[] cert)throws GeneralSecurityException{if(!Arrays.equals(cert,phone.getPublic().getEncoded())||tamper==3)throw new GeneralSecurityException("untrusted certificate");return phone.getPublic();}});
  try{
   Map<Integer,Object> envelope=fields(client.start());if(!Long.valueOf(2).equals(envelope.get(1))||!Long.valueOf(4).equals(envelope.get(2)))throw new AssertionError("original envelope constants");
   Map<Integer,Object> notify=fields(get(fields(get(envelope,6)),2)),suite=fields(get(notify,1));
   if(!Long.valueOf(16).equals(suite.get(3))||!Long.valueOf(8).equals(suite.get(4)))throw new AssertionError("original account suites");
   byte[] tabletPublic=get(fields(get(suite,5)),2),random=get(suite,2),phonePublic=raw(ephemeral.getPublic());
   ECPublicKey p=(ECPublicKey)ephemeral.getPublic();PublicKey clientKey=KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(new BigInteger(1,Arrays.copyOfRange(tabletPublic,1,33)),new BigInteger(1,Arrays.copyOfRange(tabletPublic,33,65))),p.getParams()));
   KeyAgreement a=KeyAgreement.getInstance("ECDH");a.init(ephemeral.getPrivate());a.doPhase(clientKey,true);byte[] secret=a.generateSecret();
   byte[] signature=sign(phone,concat(phonePublic,tabletPublic));if(tamper==1)signature[signature.length-1]^=1;
   byte[] credential=concat(bytes(1,phone.getPublic().getEncoded()),bytes(2,signature));
   byte[] selected=concat(number(1,1),bytes(2,phoneRandom),number(3,16),number(4,8),bytes(5,concat(number(1,1),bytes(2,phonePublic))));
   byte[] response=message(2,3,concat(bytes(1,selected),bytes(2,aes(Cipher.ENCRYPT_MODE,secret,credential)),bytes(3,number(1,1)),bytes(4,number(1,1))));
   client.accept(response);if(client.ready())throw new AssertionError("ready before server finish");
   if(tamper==4){client.accept(response);throw new AssertionError("duplicate accepted");}
   byte[] finish=client.nextHandshake();Map<Integer,Object> own=fields(aes(Cipher.DECRYPT_MODE,secret,get(fields(get(fields(get(fields(finish),6)),4)),1)));
   Signature verify=Signature.getInstance("SHA256withECDSA");verify.initVerify(tablet.getPublic());verify.update(concat(tabletPublic,phonePublic));if(!verify.verify(get(own,2)))throw new AssertionError("client transcript signature");
   byte[] key=hkdf(secret,"329bfc53393655d75ab08398ca9191effaa337f2e0beb573b1f9a3d015576480",concat(random,phoneRandom));
   byte[] challenge=concat(secret,phonePublic);if(tamper==2)challenge[0]^=1;
   client.accept(message(4,5,bytes(1,aes(Cipher.ENCRYPT_MODE,key,challenge))));if(tamper!=0)throw new AssertionError("tamper accepted");
   byte[] session=key;
   if(!client.ready()||!Arrays.equals(aes(Cipher.DECRYPT_MODE,session,client.encrypt(new byte[]{7,8})),new byte[]{7,8}))throw new AssertionError("session key mismatch");
  }catch(GeneralSecurityException expected){if(tamper==0)throw expected;if(client.ready())throw new AssertionError("failed peer marked ready");}
  finally{client.clear();if(client.ready())throw new AssertionError("key retained after close");}
 }
 public static void main(String[] args)throws Exception{InboxCheck.run();for(int i=0;i<5;i++)run(i);System.out.println("AccountPairSmoke PASS: success, signature, challenge, trust, replay, key cleanup");}
}

