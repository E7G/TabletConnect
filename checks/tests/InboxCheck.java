// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.*;
import java.nio.*;
import java.security.*;
import java.util.*;
import static local.tabletshare.lyra.LyraProtocol.*;
import static local.tabletshare.lyra.AccountPairSmoke.*;

final class InboxCheck {
 static void hashClaims()throws Exception{
  byte[] info=concat(text(1,"a.txt"),text(3,"id"));
  TransferProof empty=new TransferProof.Counter(0).finish("a.txt");
  String sha=empty.sha256;
  for(byte[] absent:new byte[][]{new byte[0],text(4,"")}){
   ExpressInbox.Entry e=ExpressInbox.manifest(bytes(5,concat(info,absent))).get(0);
   ok(!e.readback(empty).senderMatched);
  }
  for(String valid:new String[]{sha,sha.toUpperCase(Locale.ROOT)}){
   byte[] row=concat(info,text(4,valid),text(5,"text/plain"),number(9,0),number(9,1));
   ok(ExpressInbox.manifest(bytes(5,row)).get(0).readback(empty).senderMatched);
  }
  byte[] good=text(4,sha);
  for(byte[] bad:new byte[][]{text(4,sha.substring(1)),text(4,sha+"0"),text(4,"g".repeat(64)),
      bytes(4,new byte[64]),number(4,0),new byte[]{37,0,0,0,0},new byte[]{33,0,0,0,0,0,0,0,0},
      concat(good,text(4,"")),concat(text(4,""),good),concat(good,good),concat(number(4,0),good),
      concat(good,text(4,"0".repeat(64))),concat(good,new byte[]{37,0,0,0,0})}){
   try{ExpressInbox.manifest(bytes(5,concat(info,bad)));throw new AssertionError("invalid claim accepted");}
   catch(IOException expected){}
  }
  System.out.println("PASS: manifest hash absent, empty, lower/uppercase and 13 invalid wire or digest claims");
 }
 static void repeatedNames()throws Exception{
  String[] original={"报告.txt","报告.TXT","报告 (1).txt","报告.txt","e\u0301.txt","é.txt","报告 (3).TXT"};
  String[] wanted={"报告.txt","报告 (2).TXT","报告 (1).txt","报告 (4).txt","e\u0301.txt","é (1).txt","报告 (3).TXT"};
  ByteArrayOutputStream parts=new ByteArrayOutputStream();
  for(int i=0;i<original.length;i++)parts.write(bytes(5,concat(text(1,original[i]),text(3,"id"+i))));
  List<ExpressInbox.Entry> got=ExpressInbox.manifest(parts.toByteArray());
  for(int i=0;i<wanted.length;i++)ok(wanted[i].equals(got.get(i).name));
  parts.write(bytes(5,concat(text(1,"other.txt"),text(3,"id0"))));
  try{ExpressInbox.manifest(parts.toByteArray());throw new AssertionError("reused file id");}catch(IOException expected){}
  parts.reset();
  String name="测".repeat(78)+".bin";
  for(int i=0;i<256;i++)parts.write(bytes(5,concat(text(1,name),text(3,"id"+i))));
  Set<String> unique=new HashSet<>();
  for(ExpressInbox.Entry e:ExpressInbox.manifest(parts.toByteArray()))
   ok(e.name.endsWith(".bin")&&e.name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=240&&unique.add(e.name));
  ok(unique.size()==256);
  parts.write(bytes(5,concat(text(1,name),text(3,"overflow"))));
  try{ExpressInbox.manifest(parts.toByteArray());throw new AssertionError("257 files");}catch(IOException expected){}
  System.out.println("PASS: incoming repeated names, reserved suffixes, NFC, case, long names and unique ids");
 }
 static void ok(boolean value){if(!value)throw new AssertionError();}
 static LyraSender.Identity id(KeyPair me,KeyPair peer){
  return new LyraSender.Identity(){
   public String discoveryId(){return "A1234567";}
   public byte[] accountFeature(){return new byte[]{42};}
   public byte[] certificate(){return me.getPublic().getEncoded();}
   public byte[] sign(byte[] data)throws GeneralSecurityException{
    try{return AccountPairSmoke.sign(me,data);}catch(Exception e){throw new GeneralSecurityException(e);}
   }
   public PublicKey verifyPeer(byte[] cert)throws GeneralSecurityException{
    if(!MessageDigest.isEqual(cert,peer.getPublic().getEncoded()))throw new GeneralSecurityException();return peer.getPublic();
   }
  };
 }
 static byte[] exchange(LyraAccountAuth c,InboundPair s)throws Exception{
  c.accept(s.step(c.start()));ok(!s.ready());byte[] finish=c.nextHandshake();
  c.accept(s.step(finish));ok(c.ready()&&s.ready());
  ok(Arrays.equals(new byte[]{1,2},c.decrypt(s.encrypt(new byte[]{1,2}))));return finish;
 }
 static byte[] reply(int from,int to,int full,boolean encrypted,byte[] inner){
  byte[] meta=concat(number(1,from),number(2,to),number(3,full),
      encrypted?number(4,1):new byte[0],bytes(5,inner));
  byte[] env=bytes(2,bytes(1,meta));
  return ByteBuffer.allocate(env.length+4).put((byte)17).put((byte)4).putShort((short)(env.length+4)).put(env).array();
 }
 static void phoneLane(ClipboardControl route,ArrayDeque<byte[]> output,LyraAccountAuth client,InboundPair server)throws Exception{
  try(SdkFileLane tablet=new SdkFileLane();SdkFileLane phone=new SdkFileLane()){
   route.send(userPayload(client,42,tablet.request(932)));
   ok(route.pump(output::add));
   byte[] port=phone.acceptRequest(receivedPayload(output.remove(),server),932,4098);
   ok(ClipboardControl.route(route,sdkReply(server,2,port)));
   ok(tablet.port(receivedPayload(route.take(0),client))==4098);
   ok(tablet.confirmRelay(phone.acceptAssociation(tablet.associate())));
   MirrorRelay relay=new MirrorRelay(true);
   String pkg="org.example.app";
   byte[] event=LyraDesktopProtocol.frame(22,concat(text(4,pkg),number(6,1),number(11,1)));
   new LyraDesktopProtocol.Decoder().accept(tablet.decode(phone.encode(event),true),
      (type,body)->ok(relay.accept(type,body,20)));
   MirrorRelay.App card=relay.application(21);
   ok(card!=null&&pkg.equals(card.source)&&output.isEmpty());
   MirrorRelay.Launch launch=relay.take(card,22);
   ok(launch.second==null&&relay.take(card,23)==null);
   ok(Arrays.equals(phone.decode(tablet.encode(launch.first),true),
      LyraDesktopProtocol.frame(62,concat(number(1,0),text(4,pkg)))));
   byte[] beat=LyraDesktopProtocol.frame(0,new byte[0]);
   ok(Arrays.equals(beat,phone.decode(tablet.encode(beat),true)));
  }
 }
 static void child(LyraAccountAuth parent,KeyPair pc,KeyPair pad,boolean relay)throws Exception{
  boolean[] grant={true};
  ClipboardControl route=new ClipboardControl(2,932,()->grant[0]);
  ok(route.activity(200)==200);
  route.authenticated(400);
  ok(route.activity(200)==400&&route.activity(800)==800);
  ArrayDeque<byte[]> output=new ArrayDeque<>();
  String service=relay?MirrorRelay.SERVICE:ClipboardFile.serviceFor(2);
  LyraAccountAuth client=new LyraAccountAuth(id(pc,pad));
  LyraAccountAuth original=new LyraAccountAuth(id(pc,pad));
  InboundPair peer=parent.inbound();
  exchange(original,peer);
  ok(!client.sameVerifiedPeer(original));
  InboundPair server=parent.inbound();
  route.send(logicalRequest(service,16,client.accountFeature(),932));
  ok(route.pump(output::add));
  LogicalMessage sync=logicalMessage(output.remove());
  ok(sync.type==5&&sync.localNetId==2&&sync.remoteNetId==0);
  ok(!ClipboardControl.route(route,reply(42,1,932,false,sync.raw)));
  ok(!ClipboardControl.route(route,reply(42,128,932,false,sync.raw)));
  ok(ClipboardControl.route(route,reply(42,2,930,false,sync.raw)));
  ok(ClipboardControl.route(route,reply(42,3,932,false,sync.raw)));
  ok(route.take(0)==null);
  ok(ClipboardControl.route(route,reply(42,2,932,false,sync.raw)));
  ok(logicalMessage(route.take(0)).localNetId==42);
  byte[] step=client.start();
  for(int i=0;i<2;i++){
   route.send(authFrame(step,42,932));ok(route.pump(output::add));
   LogicalMessage auth=logicalMessage(output.remove());
   ok(auth.localNetId==2&&auth.remoteNetId==42);
   byte[] answer=server.step(auth.authData);
   byte[] raw=logicalMessage(authFrame(answer,2,932)).raw;
   ok(ClipboardControl.route(route,reply(42,2,932,false,raw)));
   client.accept(logicalMessage(route.take(0)).authData);
   if(i==0)step=client.nextHandshake();
  }
  ok(client.ready()&&server.ready());
  ok(client.sameVerifiedPeer(original)&&!client.sameVerifiedPeer(parent)&&!client.sameVerifiedPeer(client));
  route.send(encryptedRequest(client,42,new byte[0],service,932));ok(route.pump(output::add));
  LogicalMessage request=logicalMessage(output.remove(),server);
  ok(request.type==1);
  Map<Integer,Object> meta=fields((byte[])fields(request.raw).get(2));
  ok(Arrays.equals((byte[])meta.get(2),service.getBytes(java.nio.charset.StandardCharsets.UTF_8))&&Long.valueOf(16).equals(meta.get(4)));
  byte[] accept=concat(number(1,2),bytes(3,number(1,0)));
  ok(ClipboardControl.route(route,reply(42,2,932,false,accept)));
  ok(ClipboardControl.route(route,reply(43,2,932,true,server.encrypt(accept))));
  ok(route.take(0)==null);
  ok(ClipboardControl.route(route,reply(42,2,932,true,server.encrypt(accept))));
  ok(logicalMessage(route.take(0),client).type==2);
  byte[] sdk=sdkReply(server,2,new byte[]{8,9});
  ok(ClipboardControl.route(route,sdk)&&Arrays.equals(receivedPayload(route.take(0),client),new byte[]{8,9}));
  ok(!ClipboardControl.route(route,sdkReply(server,128,new byte[]{8})));
  ok(!ClipboardControl.route(route,sdkReply(server,1,new byte[]{8})));
  if(relay)phoneLane(route,output,client,server);
  route.send(responseAck(client,42,932));
  grant[0]=false;
  ok(route.activity(200)==200);
  ok(!route.pump(output::add)&&output.size()==1);
  LogicalMessage close=logicalMessage(output.remove());
  ok(close.localNetId==2&&close.remoteNetId==42&&close.type==4);
  try{route.take(0);throw new AssertionError();}catch(IOException expected){}
  server.clear();client.clear();
  ok(!client.sameVerifiedPeer(original)&&original.ready());
  ok(Arrays.equals(new byte[]{17},original.decrypt(peer.encrypt(new byte[]{17}))));
  original.clear();peer.clear();
  ok(parent.ready()&&ClipboardControl.route(null,sdk));
  if(relay){
   System.out.println("PASS: phone CAST child certificate binding, encrypted 22 to 62, heartbeat, revocation and parent continuity");
   return;
  }
  System.out.println("PASS: clipboard child handshake, routing, authenticated service reply, stale ID isolation, grant revocation and parent continuity");
 }
 static void run()throws Exception{
  KeyPair pc=key(),pad=key(),other=key();
  LyraAccountAuth parent=new LyraAccountAuth(id(pad,pc));
  try{parent.inbound();throw new AssertionError();}catch(GeneralSecurityException valid){}
  InboundPair p=new InboundPair(id(pc,pad),pad.getPublic(),MessageDigest.getInstance("SHA-256").digest(pad.getPublic().getEncoded()));
  exchange(parent,p);
  child(parent,pc,pad,false);
  child(parent,pc,pad,true);
  LanInboxCheck.run(parent,pc,pad);
  repeatedNames();
  DirectSmoke.authorization(parent,pc,pad);
  SynergyCheck.run(parent,pc,pad);
  CenterChannelCheck.run(parent,pc,pad);
  InboundPair back=parent.inbound();
  byte[] finish=exchange(new LyraAccountAuth(id(pc,pad)),back);
  try{back.step(finish);throw new AssertionError();}catch(GeneralSecurityException valid){}
  ok(!back.ready());
  InboundPair wrong=parent.inbound();LyraAccountAuth rogue=new LyraAccountAuth(id(other,pad));
  rogue.accept(wrong.step(rogue.start()));
  try{wrong.step(rogue.nextHandshake());throw new AssertionError();}catch(GeneralSecurityException valid){}
  ok(!wrong.ready()&&parent.ready());parent.clear();p.clear();
  byte[] a=bytes(5,concat(text(1,"a.txt"),number(2,3),text(3,"one")));
  byte[] b=bytes(5,concat(text(1,"b.bin"),number(2,0),text(3,"two")));
  ok(ExpressInbox.manifest(concat(a,b)).size()==2);
  for(byte[] bad:new byte[][]{concat(a,a),bytes(5,concat(text(1,"../x"),text(3,"two"))),bytes(5,concat(text(1,"a"),number(2,Long.MAX_VALUE),text(3,"id")))}) {
   try{ExpressInbox.manifest(bad);throw new AssertionError();}catch(IOException expected){}
  }
  byte[] k=new byte[16],m=LyraExpress.streamlet(1,0,3);
  byte[] data=LanInboxCheck.fixtureEncode(k,concat(new byte[]{42,43,44},m,new byte[]{0,(byte)m.length}));
  byte[] packet=concat(ByteBuffer.allocate(10).putShort((short)0).putInt(0).putInt(data.length).array(),data);
  try(ExpressInbox.ChunkReader reader=new ExpressInbox.ChunkReader()){
   ByteArrayOutputStream dst=new ByteArrayOutputStream();
   MessageDigest hash=MessageDigest.getInstance("SHA-256");
   ok(reader.read(new DataInputStream(new ByteArrayInputStream(packet)),k,1,0,3)==3);
   reader.writeTo(dst,hash);
   ok(Arrays.equals(dst.toByteArray(),new byte[]{42,43,44}));
   try{reader.writeTo(dst,hash);throw new AssertionError();}catch(IOException expected){}
   try{reader.read(new DataInputStream(new ByteArrayInputStream(packet)),k,1,1,3);throw new AssertionError();}catch(IOException expected){}
   packet[packet.length-1]^=1;
   try{reader.read(new DataInputStream(new ByteArrayInputStream(packet)),k,1,0,3);throw new AssertionError();}catch(GeneralSecurityException expected){}
   try{reader.writeTo(dst,hash);throw new AssertionError();}catch(IOException expected){}
   ok(dst.size()==3);
  }
  System.out.println("PASS: reverse authenticated pair, unknown peer, replay, manifest paths, chunk length, offset and GCM");
 }
}
