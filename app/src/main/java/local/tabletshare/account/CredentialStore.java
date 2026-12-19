// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.account;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import org.json.JSONObject;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;

/** Device-local authenticated encryption; no passToken or plaintext credential backups. */
public final class CredentialStore {
 private static final String ALIAS="tabletshare.miconnect.v1";
 private final AtomicFile file;
 public CredentialStore(Context context){file=new AtomicFile(new File(context.getNoBackupFilesDir(),"miconnect.enc"));}
 private SecretKey key()throws Exception{
  KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);
  if(!store.containsAlias(ALIAS)){KeyGenerator generator=KeyGenerator.getInstance("AES","AndroidKeyStore");generator.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());generator.generateKey();}
  return (SecretKey)store.getKey(ALIAS,null);
 }
 public synchronized void save(MiCredential value)throws Exception{
  byte[] plain=new JSONObject().put("userId",value.userId).put("cUserId",value.cUserId).put("serviceToken",value.serviceToken).put("security",value.security).put("displayName",value.displayName).put("avatarUrl",value.avatarUrl).toString().getBytes(StandardCharsets.UTF_8);
  Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key());byte[] encrypted;
  try{encrypted=cipher.doFinal(plain);}finally{Arrays.fill(plain,(byte)0);}
  FileOutputStream out=null;try{out=file.startWrite();out.write(cipher.getIV());out.write(encrypted);file.finishWrite(out);}catch(Exception e){if(out!=null)file.failWrite(out);throw e;}
 }
 public synchronized MiCredential load()throws Exception{
  if(!file.getBaseFile().exists())return null;
  if(file.getBaseFile().length()>65536)throw new IOException("本地账号数据大小无效");byte[] data=file.readFully();if(data.length<28)throw new IOException("本地账号数据不完整");
  Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Arrays.copyOf(data,12)));
  byte[] plain=cipher.doFinal(data,12,data.length-12);try{JSONObject value=new JSONObject(new String(plain,StandardCharsets.UTF_8));return new MiCredential(value.getString("userId"),value.getString("cUserId"),value.getString("serviceToken"),value.getString("security"),value.optString("displayName",""),value.optString("avatarUrl",""));}finally{Arrays.fill(plain,(byte)0);}
 }
 public synchronized void clear(){file.delete();}
}
