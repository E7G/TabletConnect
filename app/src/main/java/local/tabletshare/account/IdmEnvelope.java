// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.account;

import javax.crypto.Cipher;
import javax.crypto.spec.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** miconnect DM/certificate request envelope reconstructed from original o3.a. */
public final class IdmEnvelope {
 public final String nonce,data,hash,signature;private final byte[] sessionKey;
 public IdmEnvelope(String path,String json,String security)throws GeneralSecurityException{
  SecureRandom random=new SecureRandom();byte[] n=new byte[12];random.nextBytes(n);ByteBuffer.wrap(n).putInt(8,(int)(System.currentTimeMillis()/60000));
  nonce=Base64.getEncoder().encodeToString(n);byte[] secret=Base64.getDecoder().decode(security);
  sessionKey=MessageDigest.getInstance("SHA-256").digest(ByteBuffer.allocate(secret.length+12).put(secret).put(n).array());Arrays.fill(secret,(byte)0);
  byte[] iv=new byte[12];random.nextBytes(iv);Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(sessionKey,"AES"),new GCMParameterSpec(128,iv));
  byte[] encrypted=cipher.doFinal(json.getBytes(StandardCharsets.UTF_8));data=Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length+encrypted.length).put(iv).put(encrypted).array());
  String alphabet="abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";StringBuilder text=new StringBuilder();for(int i=0;i<10;i++)text.append(alphabet.charAt(random.nextInt(alphabet.length())));hash=text.toString();
  String signed="POST&"+path+"&data="+data+"&rc4_hash__="+hash+"&"+Base64.getEncoder().encodeToString(sessionKey);
  signature=Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(signed.getBytes(StandardCharsets.UTF_8)));
 }
 public byte[] decrypt(byte[] response)throws GeneralSecurityException,IOException{
  byte[] raw;try{raw=Base64.getDecoder().decode(new String(response,StandardCharsets.UTF_8).trim());}catch(IllegalArgumentException e){throw new IOException("互联服务器返回了无效加密响应");}
  if(raw.length<28)throw new IOException("互联服务器响应不完整");Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(sessionKey,"AES"),new GCMParameterSpec(128,Arrays.copyOf(raw,12)));return cipher.doFinal(raw,12,raw.length-12);
 }
 public void clear(){Arrays.fill(sessionKey,(byte)0);}
}
