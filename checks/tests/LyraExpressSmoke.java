// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import local.tabletshare.FileTransfer;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Cipher;
import javax.crypto.spec.*;

/** Synthetic control fields plus an independent TCP receiver for file framing. */
public final class LyraExpressSmoke {
 static void require(boolean ok,String detail){if(!ok)throw new AssertionError(detail);}
 static byte[] unhex(String value){byte[] b=new byte[value.length()/2];for(int i=0;i<b.length;i++)b[i]=(byte)Integer.parseInt(value.substring(i*2,i*2+2),16);return b;}
 interface Checked {void run() throws Exception;}
 static LyraExpress.Frame reply(String hex)throws IOException{
  return LyraExpress.parse(LyraExpress.business(0,unhex(hex)));
 }
 static void rejected(Checked task) throws Exception {try{task.run();throw new AssertionError("Malformed input accepted");}catch(IOException expected){}}
 public static void main(String[] args) throws Exception {
  TransferProofCheck.run();
  ByteBuffer control=ByteBuffer.allocate(54);
  control.putInt(0x0101ffff).putInt(46).putShort((short)4).putInt(0x01000004).putInt(36);
  for(int tag=0;tag<3;tag++)control.putShort((short)3).putShort((short)tag).putInt(4).putInt(tag);
  byte[] fixture=control.array();
  LyraExpress.Frame begin=LyraExpress.parse(fixture);
  require(begin.branch==4&&LyraExpress.intField(begin,1)==1&&LyraExpress.intField(begin,2)==2,"Synthetic file-mode fixture");
  rejected(()->LyraExpress.parse(Arrays.copyOf(fixture,fixture.length-1)));
  byte[] invalid=fixture.clone();invalid[25]=127;rejected(()->LyraExpress.parse(invalid));
  rejected(()->LyraExpress.parse(LyraExpress.choice(2,LyraExpress.integer(1,1),LyraExpress.integer(1,2))));
  rejected(()->LyraExpress.intField(LyraExpress.parse(LyraExpress.choice(2,LyraExpress.node(5,1,new byte[4]))),1));
  LyraExpress.requireRequestId(LyraProtocol.fields(unhex("0802")),2);
  rejected(()->LyraExpress.requireRequestId(LyraProtocol.fields(unhex("0801")),2));
  System.out.println("PASS: synthetic receive mode, malformed TLV, field types, request correlation");
  java.util.Map<Integer,Object> startup=LyraProtocol.fields(LyraExpress.profile(LyraProtocol.channelUserInfo("self","identity")));
  byte[] data=(byte[])startup.get(4);
  require(data[data.length-1]==0 && Long.valueOf(1L).equals(startup.get(6)),"Express startup");
  byte[] link=java.util.Base64.getDecoder().decode(Arrays.copyOf(data,data.length-1));
  require(Arrays.equals(link,unhex("0101ffff0000001b000101000001000000110005000000000000000100010000000100")),"single-link descriptor");
  LyraExpress.PcReplies pc=new LyraExpress.PcReplies();
  rejected(()->pc.accept(reply("0802")));
  rejected(()->pc.sent(7));pc.sent(1);
  for(String bad:new String[]{"","08","0808","0803","0805","08021200","080212020802","0802120408011801","08021801"})
   rejected(()->pc.accept(reply(bad)));
  require(pc.accept(reply("0802"))==2,"two-byte offer response");
  rejected(()->pc.accept(reply("0802")));rejected(()->pc.accept(reply("0808")));
  pc.sent(7);rejected(()->pc.accept(reply("080212020801")));
  require(pc.accept(reply("0808"))==8,"two-byte completion");
  rejected(()->pc.sent(1));rejected(()->pc.accept(reply("0808")));
  LyraExpress.PcReplies full=new LyraExpress.PcReplies();
  full.sent(1);require(full.accept(reply("0802120408011800"))==2,"typed offer");
  full.sent(7);require(full.accept(reply("080812020802"))==8,"typed finish");
  LyraExpress.PcReplies badReason=new LyraExpress.PcReplies();
  badReason.sent(1);
  try{badReason.accept(reply("0802120408011a00"));throw new AssertionError("invalid reason");}
  catch(LyraExpress.Declined e){throw new AssertionError("malformed reply classified as rejection");}
  catch(IOException expected){}
  try{badReason.accept(reply("0802120408011801"));throw new AssertionError("negative reply accepted");}
  catch(LyraExpress.Declined expected){}
  System.out.println("PASS: PC compact and typed responses, reject wrong phase, rejection, replay and ID mismatch");
  byte[] key=new byte[16],file=new byte[700013];new Random(72).nextBytes(file);
  ExecutorService pool=Executors.newSingleThreadExecutor();
  try(ServerSocket server=new ServerSocket(0,1,InetAddress.getLoopbackAddress());LyraExpress sender=new LyraExpress(s->{})){
   Future<Void> receiver=pool.submit(()->{
    try(Socket peer=server.accept()){
     peer.setSoTimeout(5000);DataInputStream in=new DataInputStream(peer.getInputStream());
     for(int id=1;id<=2;id++){
      ByteArrayOutputStream received=new ByteArrayOutputStream();int chunks=0;
      while(true){
       require(in.readUnsignedShort()==0&&in.readInt()==0,"TCP header");int length=in.readInt();require(length>=28&&length<300000,"Encoded length");
       byte[] frame=new byte[length];in.readFully(frame);
       Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,Arrays.copyOf(frame,12)));
       byte[] body=new byte[length-12];System.arraycopy(frame,28,body,0,length-28);System.arraycopy(frame,12,body,length-28,16);
       byte[] plain=cipher.doFinal(body);int metaSize=ByteBuffer.wrap(plain,plain.length-2,2).getShort()&65535;
       require(metaSize==66,"Native streamlet metadata length");int dataSize=plain.length-2-metaSize;ByteBuffer meta=ByteBuffer.wrap(plain,dataSize,metaSize);
       require(meta.getInt()==0x0101ffff&&meta.getInt()==58&&meta.getShort()==256,"Streamlet root");
       require(meta.getInt()==0x01000100&&meta.getInt()==48,"Streamlet group");
       require(meta.getInt()==0x00050000&&meta.getInt()==0,"External payload marker");
       require(meta.getInt()==0x00030001&&meta.getInt()==4&&meta.getInt()==id,"Stream id");
       require(meta.getInt()==0x00040002&&meta.getInt()==8&&meta.getLong()==received.size(),"File offset");
       require(meta.getInt()==0x00030003&&meta.getInt()==4&&meta.getInt()==dataSize,"Chunk size");
       if(dataSize==0)break;chunks++;received.write(plain,0,dataSize);
      }
      require(Arrays.equals(received.toByteArray(),id==1?file:new byte[0]),"Received file contents");
      require(id!=1||chunks>=3,"Multiple chunks exercised");
     }
    }return null;
   });
   LyraExpress.Frame handshake=LyraExpress.parse(LyraExpress.choice(1,LyraExpress.integer(3,server.getLocalPort()),LyraExpress.node(5,4,key),LyraExpress.node(1,5,new byte[]{1})));
   sender.connect(InetAddress.getLoopbackAddress(),handshake);
   rejected(()->sender.sendFile(77,new FileTransfer.Source("never.bin",null,1,
       ()->{throw new AssertionError("opened source without a current session");}),n->{},false,()->false));
   PcSendRoute consent=new PcSendRoute(21,"12345678","12345678"+"B".repeat(56));
   rejected(()->sender.sendFile(78,new FileTransfer.Source("withdrawn.bin",null,1,
       ()->new ByteArrayInputStream(new byte[]{1}){
           public synchronized int read(byte[] bytes,int off,int len){
               int n=super.read(bytes,off,len);consent.revoke();return n;
           }
       }),n->{throw new AssertionError("sent after session loss");},true,consent::live));
   require(!consent.live(),"withdrawal inside read");
   // The receiver below expects stream 1 first: any leaked prefix from
   // either denied source would break the authenticated frame checks.
   TransferProof sample=sender.sendFile(1,new FileTransfer.Source("sample.bin",null,file.length,()->new ByteArrayInputStream(file)),n->{});
   TransferProof empty=sender.sendFile(2,new FileTransfer.Source("empty.bin",null,0,()->new ByteArrayInputStream(new byte[0])),n->{});
   receiver.get(10,TimeUnit.SECONDS);
   sample.checkDigest(java.security.MessageDigest.getInstance("SHA-256").digest(file));
   empty.checkDigest(java.security.MessageDigest.getInstance("SHA-256").digest(new byte[0]));
   TransferProof.requireBatch(Arrays.asList(sample,empty),2,file.length);
   System.out.println("PASS: directed send cancelled before open and during read; no bytes reached loopback receiver");
   rejected(()->sender.sendFile(3,new FileTransfer.Source("changed.bin",null,1,()->new ByteArrayInputStream(new byte[2])),n->{}));
   sender.close();rejected(()->sender.sendFile(4,new FileTransfer.Source("closed.bin",null,0,()->new ByteArrayInputStream(new byte[0])),n->{}));
   System.out.println("PASS: native TCP framing, AES-GCM tag order, multi-chunk contents, empty EOF, changed source, closed connection");
  }finally{pool.shutdownNow();}
 }
}
