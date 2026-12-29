// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.account;

import android.content.Context;
import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.*;
import java.util.*;
import org.json.JSONObject;
import local.tabletshare.lyra.LyraSender;

/** A validated account certificate and a non-exportable Keystore signing handle. */
public final class PairingIdentity implements LyraSender.Identity {
 @Override public String discoveryId(){return discoveryId;}
 public final String installationId,discoveryId;
 private final String userId,expectedPeer;
 private final int expectedType;
 private String verifiedPeer;
 private String pinned;
 public void requireFullId(String selected) { pinned=Objects.requireNonNull(selected); }
 public String verifiedPeer() { return verifiedPeer; }
 private final X509Certificate issuer;
 private final byte[] leafPem;
 private final PrivateKey key;
 public PairingIdentity(Context context,MiCredential credential,String expectedPeer)throws Exception{
  this(context,credential,expectedPeer,1);
 }
 public PairingIdentity(Context context,MiCredential credential,String expectedPeer,int expectedType)throws Exception{
  this.expectedType=expectedType;
  if(!DeviceCertificates.hasValidCertificate(context,credential))throw new GeneralSecurityException("本平板设备证书不可用，请先申请设备证书");
  userId=credential.userId;this.expectedPeer=Objects.requireNonNull(expectedPeer);
  installationId=context.getSharedPreferences("mirror_device",0).getString("id","");
  discoveryId=DeviceCsr.discoveryDeviceId(installationId);
  byte[] saved=new AtomicFile(new File(context.getNoBackupFilesDir(),"lyra-certificates.json")).readFully();
  try{JSONObject value=new JSONObject(new String(saved,StandardCharsets.UTF_8));issuer=parse(value.getString("parent").getBytes(StandardCharsets.UTF_8));leafPem=value.getString("leaf").getBytes(StandardCharsets.UTF_8);}finally{Arrays.fill(saved,(byte)0);}
  KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);key=(PrivateKey)store.getKey("tabletshare.lyra."+userId,null);
  if(key==null)throw new GeneralSecurityException("本平板配对密钥不存在");
 }
 private static X509Certificate parse(byte[] bytes)throws CertificateException{return (X509Certificate)CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(bytes));}
 @Override public byte[] certificate(){return leafPem.clone();}
 @Override public byte[] accountFeature()throws GeneralSecurityException{return local.tabletshare.lyra.LyraProtocol.accountFeature(userId);}
 @Override public byte[] sign(byte[] challenge)throws GeneralSecurityException{
  Signature sign=Signature.getInstance("SHA256withECDSA");sign.initSign(key);sign.update(challenge);return sign.sign();
 }
 @Override public PublicKey verifyPeer(byte[] encoded)throws GeneralSecurityException{
  X509Certificate peer=parse(encoded);issuer.checkValidity();peer.checkValidity();peer.verify(issuer.getPublicKey());
  String subject=peer.getSubjectX500Principal().getName();
  verifiedPeer=PeerBinding.verify(subject,userId,expectedType,expectedPeer);
  if(pinned!=null && !pinned.equals(verifiedPeer))
    throw new GeneralSecurityException("设备证书与已记住的设备不符");
  return peer.getPublicKey();
 }
}
