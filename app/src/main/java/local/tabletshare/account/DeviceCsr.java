// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.account;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Base64;

public final class DeviceCsr {
 public static String discoveryDeviceId(String deviceId)throws GeneralSecurityException{
  byte[] hash=MessageDigest.getInstance("SHA-256").digest(deviceId.getBytes(StandardCharsets.UTF_8));
  StringBuilder out=new StringBuilder();for(int i=0;i<4;i++)out.append(String.format(java.util.Locale.ROOT,"%02X",hash[i]&255));return out.toString();
 }
 public static String certificateDeviceId(String installationId){
  if(installationId==null||!installationId.matches("[A-Za-z0-9_-]{8,64}"))throw new IllegalArgumentException("设备证书标识无效");
  try{return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(installationId.getBytes(StandardCharsets.UTF_8)));}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
 }
 public static String commonName(String uid,String certificateDid,int type)throws GeneralSecurityException{
  if(uid==null||!uid.matches("[0-9]{1,32}")||certificateDid==null||!certificateDid.matches("[A-Za-z0-9_-]{8,128}")||(type!=1&&type!=2&&type!=4&&type!=14&&type!=21))throw new IllegalArgumentException("设备证书标识无效");
  // Native GetCert3FromNetWork prepares these values before CryptoUtil.generateCsr:
  // b64url(SHA256(certificateDid + accountUid)), b64url(SHA256(installationId)), type.
  byte[] digest=MessageDigest.getInstance("SHA-256").digest((certificateDid+uid).getBytes(StandardCharsets.UTF_8));
  String accountBinding=Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
  return "lyra."+accountBinding+"."+certificateDid+"."+type;
 }
 static byte[] join(byte[]... parts){ByteArrayOutputStream out=new ByteArrayOutputStream();for(byte[] p:parts)out.write(p,0,p.length);return out.toByteArray();}
 static byte[] tlv(int tag,byte[] body){ByteArrayOutputStream out=new ByteArrayOutputStream();out.write(tag);if(body.length<128)out.write(body.length);else if(body.length<256){out.write(129);out.write(body.length);}else{out.write(130);out.write(body.length>>8);out.write(body.length);}out.write(body,0,body.length);return out.toByteArray();}
 public static String create(String uid,String did,int type,PublicKey publicKey,PrivateKey privateKey)throws GeneralSecurityException{
  if(type!=2)throw new IllegalArgumentException("本应用只申请平板设备证书");
  byte[] name=tlv(48,tlv(49,tlv(48,join(new byte[]{6,3,85,4,3},tlv(12,commonName(uid,did,type).getBytes(StandardCharsets.UTF_8))))));
  byte[] info=tlv(48,join(new byte[]{2,1,0},name,publicKey.getEncoded(),new byte[]{(byte)160,0}));
  Signature signature=Signature.getInstance("SHA256withECDSA");signature.initSign(privateKey);signature.update(info);
  byte[] algorithm=new byte[]{48,10,6,8,42,(byte)134,72,(byte)206,61,4,3,2};
  byte[] csr=tlv(48,join(info,algorithm,tlv(3,join(new byte[]{0},signature.sign()))));
  return "-----BEGIN CERTIFICATE REQUEST-----\n"+Base64.getMimeEncoder(64,new byte[]{10}).encodeToString(csr)+"\n-----END CERTIFICATE REQUEST-----\n";
 }
}
