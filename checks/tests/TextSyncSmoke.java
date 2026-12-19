// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;
import java.util.Arrays;
import static local.tabletshare.lyra.LyraProtocol.*;
import static local.tabletshare.lyra.ContinuityText.*;
public final class TextSyncSmoke {
 static void ok(boolean pass){if(!pass)throw new AssertionError();}
 static void reject(String value){try{encode(1,value);throw new AssertionError();}catch(IllegalArgumentException yes){}}
 static void sdkLane()throws Exception{
  try(SdkFileLane lane=new SdkFileLane()){
   byte[] req=lane.request(782);
   var f=fields(Arrays.copyOfRange(req,16,req.length));
   long id=(Long)f.get(1);
   byte[] key=(byte[])f.get(4);
   ok(req[2]==2&&key.length==32&&f.get(3).equals(782L));
   for(int i=0;i<2;i++){
    byte[] bad=channelFrame(3,concat(number(1,i==0?id+1:id),number(2,6),number(3,i==0?4098:80)));
    try{lane.port(bad);throw new AssertionError();}catch(java.io.IOException expected){}
   }
   ok(lane.port(channelFrame(3,concat(number(1,id),number(2,6),number(3,4098))))==4098);
   ok(LyraExpress.intField(LyraExpress.parse(lane.associate()),0)==6);
   try{lane.confirm(LyraExpress.choice(4,LyraExpress.integer(0,5)));throw new AssertionError();}catch(java.io.IOException expected){}
   lane.confirm(LyraExpress.choice(4,LyraExpress.integer(0,6)));
   byte[] query=new ClipboardFile(6).requestInfo(),enc=lane.encode(query);
   ok(Arrays.equals(query,lane.decode(enc)));
   enc[enc.length-1]^=1;
   try{lane.decode(enc);throw new AssertionError();}catch(java.security.GeneralSecurityException expected){}
   byte[] event=LyraExpress.choice(2,LyraExpress.integer(0,1),LyraExpress.integer(1,2));
   ok(Arrays.equals(event,lane.decode(lane.encode(event))));
   try{lane.decode(event);throw new AssertionError();}catch(java.io.IOException expected){}
   byte[] data=LyraExpress.choice(3,LyraExpress.node(5,3,new byte[70000]));
   for(int i=0;i<2;i++){
    byte[] part=LyraAccountAuth.crypt(javax.crypto.Cipher.ENCRYPT_MODE,key,
     Arrays.copyOfRange(data,i*40000,i==0?40000:data.length));
    byte[] packet=java.nio.ByteBuffer.allocate(8+part.length).putShort((short)0x8258)
     .putShort((short)(8+part.length)).putShort((short)i).putShort((short)2).put(part).array();
    byte[] result=lane.decode(packet);
    ok(i==0?result==null:Arrays.equals(data,result));
   }
  }
  System.out.println("PASS: SDK file lane peer binding, GCM, TLV and fragmentation");
 }
 static byte[] secured(byte[] key,byte[] data,int index,int count)throws Exception{
  byte[] part=LyraAccountAuth.crypt(javax.crypto.Cipher.ENCRYPT_MODE,key,data);
  return java.nio.ByteBuffer.allocate(8+part.length).putShort((short)0x8258)
    .putShort((short)(8+part.length)).putShort((short)index).putShort((short)count).put(part).array();
 }
 static void relayLane()throws Exception{
  for(int branch:new int[]{0,4})for(boolean encrypted:new boolean[]{false,true}){
   try(SdkFileLane lane=new SdkFileLane()){
    byte[] req=lane.request(782);
    var f=fields(Arrays.copyOfRange(req,16,req.length));
    long id=(Long)f.get(1);
    byte[] key=(byte[])f.get(4);
    lane.port(channelFrame(3,concat(number(1,id),number(2,6),number(3,4098))));
    lane.associate();
    byte[] info=LyraExpress.choice(branch,LyraExpress.integer(0,6),LyraExpress.integer(1,0xff00));
    for(byte[] bad:new byte[][]{LyraExpress.choice(branch,LyraExpress.integer(0,7)),
            LyraExpress.choice(1,LyraExpress.integer(0,6)),new byte[0]}){
     try{lane.confirmRelay(bad);throw new AssertionError();}catch(java.io.IOException expected){}
    }
    if(encrypted){
     byte[] part=secured(key,Arrays.copyOfRange(info,0,19),0,2);
     part[part.length-1]^=1;
     try{lane.confirmRelay(part);throw new AssertionError();}catch(java.security.GeneralSecurityException expected){}
     part[part.length-1]^=1;
     ok(!lane.confirmRelay(part));
     try{lane.confirmRelay(info);throw new AssertionError();}catch(java.io.IOException expected){}
     ok(lane.confirmRelay(secured(key,Arrays.copyOfRange(info,19,info.length),1,2)));
    }else ok(lane.confirmRelay(info));
    try{lane.confirmRelay(info);throw new AssertionError();}catch(java.io.IOException expected){}
    byte[] heart=LyraDesktopProtocol.frame(0,new byte[0]);
    ok(Arrays.equals(heart,lane.decode(lane.encode(heart),true)));
    byte[] file=LyraExpress.choice(2,LyraExpress.integer(0,1));
    try{lane.decode(secured(key,file,0,1),true);throw new AssertionError();}catch(java.io.IOException expected){}
    try{lane.decode(info,true);throw new AssertionError();}catch(java.io.IOException expected){}
   }
  }
  System.out.println("PASS: Mirror SDK type 0/4, encrypted fragments, bad ID, wrong service, altered GCM, replay and heartbeat");
 }
 public static void main(String[] args)throws Exception{
  relayLane();
  sdkLane();
  ClipboardBatchCheck.run();
  ReminderCheck.run();
  PcTextCheck.run();
  ok(fileSequence(encode(8,"not a file"))==-2);
  ok(fileSequence(frame(new byte[]{0,2,33,12,0,0}))==6);
  ClipboardFile file=new ClipboardFile(6);
  ok(Arrays.equals(file.requestInfo(),new byte[]{8,1,26,2,8,6}));
  byte[] row=bytes(2,concat(text(1,"clip.txt"),number(2,1)));
  byte[] info=concat(number(1,3),bytes(5,concat(number(1,6),bytes(3,row))));
  ok(file.readInfo(info).size==1);
  ok(file.select(1)==1);
  ok(Arrays.equals(file.fetch(),new byte[]{8,4,50,4,8,6,16,0}));
  byte[] offer=LyraExpress.choice(2,LyraExpress.integer(0,98),LyraExpress.integer(1,1),LyraExpress.node(257,2,
   concat(new byte[]{0,0},LyraExpress.node(256,0,concat(LyraExpress.longInteger(0,-1),LyraExpress.string(2,"clip.txt"))))));
  ok(LyraExpress.intField(LyraExpress.parse(file.acceptOffer(offer)),1)==2);
  java.io.ByteArrayOutputStream buf=new java.io.ByteArrayOutputStream();
  for(int n=1;n>=0;n--)file.append(LyraExpress.choice(3,LyraExpress.integer(0,98),LyraExpress.longInteger(1,1-n),
   LyraExpress.integer(2,n),LyraExpress.node(5,3,new byte[n])),buf);
  ok(file.complete()&&buf.size()==1&&LyraExpress.intField(LyraExpress.parse(file.receipt()),1)==3);
  ClipboardFile stale=new ClipboardFile(7);stale.requestInfo();
  try{stale.readInfo(info);throw new AssertionError();}catch(java.io.IOException expected){}
  System.out.println("PASS: clipboard file single-offer flow and stale sequence rejection");
  ok(canShare("测".repeat(682)+"a")&&!canShare("测".repeat(683)));
  ok(!canShare("x\0y")&&!canShare(null)&&!canShare("")&&!canShare(String.valueOf((char)0xD800)));
  byte[] frame1=encode(1,"A");
  ok(Arrays.equals(frame1,new byte[]{1,8,4,66,9,10,7,0,2,33,2,(byte)236,1,65}));
  for(int seq:new int[]{0,1,16,126})for(String value:new String[]{"测试中文 🌙","line\nline","1".repeat(126),"1".repeat(127),"a".repeat(128),"b".repeat(2047)}){
   byte[] msg=encode(seq,value);
   Item parsed=decode(msg);ok(parsed.sequence==seq&&value.equals(parsed.text));
   for(int i:new int[]{0,1,msg.length/2,msg.length-1})ok(decode(Arrays.copyOf(msg,i))==null);
  }
  ok(testStatus(encode(17,"TC-OSS-CHECK-0123ABCD")).contains("236"));
  ok(testStatus(encode(17,"not a synthetic marker")).isEmpty());
  reject("");reject("x".repeat(2048));reject("汉".repeat(683));reject("a\u0000b");
  ok(decode(frame(new byte[]{0,2,33,3,(byte)236,1,65}))==null);
  ok(decode(frame(new byte[]{0,2,33,2,(byte)236,1,(byte)255}))==null);
  ok(decode(frame(new byte[]{0,2,33,2,0,1,65}))==null);
  byte[] topic="topic.name:universalClipboard".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
  byte[] dynamic=concat(new byte[]{0,-1,0,(byte)(3+topic.length),0,2,(byte)topic.length},topic,new byte[]{-2,33,2,(byte)236,1,65});
  ok("A".equals(decode(frame(dynamic)).text));
  ok(LyraNetworking.clipboardService(false).length==0);
  ok(LyraNetworking.clipboardService(true).length>0);
  System.out.println("PASS: UniversalClipboard message-center vectors, inline UTF-8, dynamic topic, opt-in and malformed/oversize rejection");
 }
}
