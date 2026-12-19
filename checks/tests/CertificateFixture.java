// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
import local.tabletshare.account.*;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Only synthetic credentials and ephemeral test keys; verified independently by Python. */
public final class CertificateFixture {
 public static void main(String[] args)throws Exception{
  Path out=Paths.get(args[0]);Files.createDirectories(out);
  KeyPairGenerator generator=KeyPairGenerator.getInstance("EC");generator.initialize(new ECGenParameterSpec("secp256r1"));KeyPair key=generator.generateKeyPair();
  String certificateDid=DeviceCsr.certificateDeviceId("TESTDID1");
  if(!certificateDid.equals("PByVcpasfJggc2zU0mBKYRGUCXA6taAoNmbkx9KPKOM"))throw new AssertionError("Device id must hash installation ID before Base64URL");
  Files.write(out.resolve("request.pem"),DeviceCsr.create("123456789",certificateDid,2,key.getPublic(),key.getPrivate()).getBytes(StandardCharsets.US_ASCII));
  Files.write(out.resolve("public.der"),key.getPublic().getEncoded());
  String path="/appgateway/miot/miconnect_server/MiconnectService/common/lv2Cert";
  String security=Base64.getEncoder().encodeToString(new byte[32]);
  IdmEnvelope e=new IdmEnvelope(path,"{}",security);
  Files.write(out.resolve("envelope.txt"),Arrays.asList(path,security,e.nonce,e.data,e.hash,e.signature),StandardCharsets.US_ASCII);
  if(!new String(e.decrypt(e.data.getBytes(StandardCharsets.US_ASCII)),StandardCharsets.UTF_8).equals("{}"))throw new AssertionError("decrypt failed");
  byte[] tampered=Base64.getDecoder().decode(e.data);tampered[tampered.length-1]^=1;
  try{e.decrypt(Base64.getEncoder().encode(tampered));throw new AssertionError("accepted invalid tag");}catch(javax.crypto.AEADBadTagException expected){}
  e.clear();System.out.println("PASS: authenticated decrypt rejects tampering; synthetic CSR/envelope fixtures written");
 }
}
