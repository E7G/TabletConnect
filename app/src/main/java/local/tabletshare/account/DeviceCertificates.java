// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.account;

import android.content.Context;
import android.security.keystore.*;
import android.util.AtomicFile;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.*;
import java.security.spec.ECGenParameterSpec;
import java.util.*;

/** Account-issued certificate for this installation and its own Keystore public key. */
public final class DeviceCertificates implements AutoCloseable {
 public interface Listener {void state(String text);}
 private final Context context;private final AccountHttp http=new AccountHttp();private volatile boolean closed;
 public DeviceCertificates(Context context){this.context=context.getApplicationContext();}
 public static boolean hasValidCertificate(Context context,MiCredential credential){
  if(credential==null)return false;
  try{
   byte[] saved=new AtomicFile(new File(context.getNoBackupFilesDir(),"lyra-certificates.json")).readFully();
   JSONObject value=new JSONObject(new String(saved,StandardCharsets.UTF_8));Arrays.fill(saved,(byte)0);
   if(!credential.userId.equals(value.getString("userId")))return false;
   String installationId=context.getSharedPreferences("mirror_device",0).getString("id","");
   String did=DeviceCsr.certificateDeviceId(installationId);
   if(!did.equals(value.getString("did")))return false;
   CertificateFactory factory=CertificateFactory.getInstance("X.509");
   X509Certificate parent=(X509Certificate)factory.generateCertificate(new ByteArrayInputStream(value.getString("parent").getBytes(StandardCharsets.UTF_8)));
   X509Certificate leaf=(X509Certificate)factory.generateCertificate(new ByteArrayInputStream(value.getString("leaf").getBytes(StandardCharsets.UTF_8)));
   parent.checkValidity();leaf.checkValidity();leaf.verify(parent.getPublicKey());
   KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
   java.security.cert.Certificate local=ks.getCertificate("tabletshare.lyra."+credential.userId);
   return local!=null&&Arrays.equals(local.getPublicKey().getEncoded(),leaf.getPublicKey().getEncoded())&&leaf.getSubjectX500Principal().getName().equals("CN="+DeviceCsr.commonName(credential.userId,did,2));
  }catch(Exception invalid){return false;}
 }
 public static void clear(Context context)throws Exception{
  new AtomicFile(new File(context.getNoBackupFilesDir(),"lyra-certificates.json")).delete();
  KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);Enumeration<String> names=ks.aliases();
  ArrayList<String> remove=new ArrayList<>();while(names.hasMoreElements()){String name=names.nextElement();if(name.startsWith("tabletshare.lyra."))remove.add(name);}for(String name:remove)ks.deleteEntry(name);
 }
 private void checkOpen()throws InterruptedIOException{if(closed||Thread.currentThread().isInterrupted())throw new InterruptedIOException("证书申请已取消");}
 private JSONObject request(String path,JSONObject body,MiCredential credential)throws Exception{
  IdmEnvelope envelope=new IdmEnvelope(path,body.toString(),credential.security);
  try{byte[] plain=envelope.decrypt(http.postIdm(path,credential,envelope).body);try{JSONObject value=new JSONObject(new String(plain,StandardCharsets.UTF_8));if(value.getInt("code")!=0)throw new IOException("互联证书申请失败（"+value.getInt("code")+"）");return value.getJSONObject("result");}finally{Arrays.fill(plain,(byte)0);}}
  catch(IOException e){String message=e.getMessage();if(message!=null&&message.startsWith("互联"))throw new IOException((path.endsWith("lv2Cert")?"互联证书链获取失败：":"设备证书签发失败：")+message,e);throw e;}
  finally{envelope.clear();}
 }
 public void enroll(MiCredential credential,Listener listener)throws Exception{
  checkOpen();
  String did=context.getSharedPreferences("mirror_device",0).getString("id","");
  if(did.isEmpty()){did=UUID.randomUUID().toString().replace("-","").substring(0,8).toUpperCase(Locale.ROOT);if(!context.getSharedPreferences("mirror_device",0).edit().putString("id",did).commit())throw new IOException("无法保存本平板设备标识");}
  String alias="tabletshare.lyra."+credential.userId;KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
  if(!ks.containsAlias(alias)){KeyPairGenerator g=KeyPairGenerator.getInstance("EC","AndroidKeyStore");g.initialize(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN|KeyProperties.PURPOSE_VERIFY).setDigests(KeyProperties.DIGEST_SHA256).setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1")).build());g.generateKeyPair();}
  KeyStore.PrivateKeyEntry entry=(KeyStore.PrivateKeyEntry)ks.getEntry(alias,null);
  String certificateDid=DeviceCsr.certificateDeviceId(did);
  String csr=DeviceCsr.create(credential.userId,certificateDid,2,entry.getCertificate().getPublicKey(),entry.getPrivateKey());
  listener.state("正在获取小米互联证书链");
  String parentPem=request("/appgateway/miot/miconnect_server/MiconnectService/common/lv2Cert",new JSONObject(),credential).getString("cert");
  checkOpen();
  listener.state("正在为本平板申请设备证书");
  String leafPem=request("/appgateway/miot/miconnect_server/MiconnectService/common/lyra/getCert",new JSONObject().put("did",certificateDid).put("deviceType",2).put("csr",csr),credential).getString("cert");
  CertificateFactory factory=CertificateFactory.getInstance("X.509");
  X509Certificate parent=(X509Certificate)factory.generateCertificate(new ByteArrayInputStream(parentPem.getBytes(StandardCharsets.UTF_8)));
  X509Certificate leaf=(X509Certificate)factory.generateCertificate(new ByteArrayInputStream(leafPem.getBytes(StandardCharsets.UTF_8)));
  parent.checkValidity();leaf.checkValidity();leaf.verify(parent.getPublicKey());
  if(!Arrays.equals(leaf.getPublicKey().getEncoded(),entry.getCertificate().getPublicKey().getEncoded()))throw new IOException("设备证书公钥与本平板不一致");
  if(!leaf.getSubjectX500Principal().getName().equals("CN="+DeviceCsr.commonName(credential.userId,certificateDid,2)))throw new IOException("设备证书账号或设备标识不一致");
  synchronized(this){if(closed)throw new InterruptedIOException("证书申请已取消");AtomicFile file=new AtomicFile(new File(context.getNoBackupFilesDir(),"lyra-certificates.json"));FileOutputStream out=null;
   try{out=file.startWrite();out.write(new JSONObject().put("userId",credential.userId).put("did",certificateDid).put("installationId",did).put("parent",parentPem).put("leaf",leafPem).toString().getBytes(StandardCharsets.UTF_8));file.finishWrite(out);}catch(Exception e){if(out!=null)file.failWrite(out);throw e;}
  }
 }
 @Override public synchronized void close(){closed=true;http.close();}
}
