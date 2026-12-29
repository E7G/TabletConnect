// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;
import java.io.IOException;
import java.io.File;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketTimeoutException;
import java.security.KeyPair;
import java.util.*;
import static local.tabletshare.lyra.LyraProtocol.*;

final class DirectSmoke {
 static void check(boolean b){if(!b)throw new AssertionError();}
 static Map<Integer,Object> sub(Map<Integer,Object> msg,int k){return fields((byte[])msg.get(k));}
 static byte[] offer(String ssid,String ip,int port,int medium){
  byte[] wifi=concat(text(1,ssid),text(2,"test-fixture"),bytes(8,concat(text(1,ip),number(2,port))));
  return concat(number(1,1),bytes(2,concat(bytes(1,concat(number(1,medium),bytes(5,wifi))),text(3,"fixture"))));
 }
 private static void firstComputer(LyraAccountAuth account,int type)throws Exception{
  String full="A1".repeat(32),id=full.substring(0,8),other=id+"B2".repeat(28);
  String binding=type+":"+full;
  Inet4Address loop=(Inet4Address)InetAddress.getByAddress(new byte[]{127,0,0,1});
  check(loop!=null&&loop.isLoopbackAddress());
  class Listener implements LyraChannel.Listener {
   String pin,verified,saved,pause;
   boolean current,synced,enabled=true;
   public void state(String s){}
   public void received(byte[] message){throw new AssertionError();}
   public void opened(){throw new AssertionError();}
   int caps(boolean child){
    return ReconnectPolicy.computerRadio(enabled,id,type,pin,verified,synced,current,
      saved,pause,child)?DirectUpgrade.clientCapabilities(true):0;
   }
   public int wifiCapabilities(){return caps(false);}
   public int directCapabilities(){return caps(true);}
  }
  Listener state=new Listener();
  try(DatagramSocket sink=new DatagramSocket(0,loop);
      LyraChannel channel=new LyraChannel("00150323",new byte[0],state,account,"fixture","tablet")){
   DirectUpgrade.Offer group=new DirectUpgrade.Offer("DIRECT-xyFixture","fixture-only",
      loop,sink.getLocalPort(),new byte[0]);
   class Attempt {
    void checkDirect(boolean allowed)throws Exception{
     try(LyraChannel.Secondary path=channel.new Secondary(loop,group,b->{throw new AssertionError();})){
      check(allowed&&path.localAddress().equals(loop));
      sink.setSoTimeout(2000);
      DatagramPacket packet=new DatagramPacket(new byte[2048],2048);
      sink.receive(packet);
      check(packet.getAddress().equals(loop)&&packet.getLength()>28);
      byte[] bytes=packet.getData();
      check(bytes[4]==81&&bytes[5]==0&&bytes[24]==9&&bytes[25]==4);
      Map<Integer,Object> msg=fields(Arrays.copyOfRange(bytes,28,packet.getLength()));
      Map<Integer,Object> sync=sub(sub(sub(msg,2),2),3),device=sub(sync,2);
      check(Long.valueOf(32).equals(sync.get(3))&&Long.valueOf(32).equals(sync.get(5)));
      check(Long.valueOf(416).equals(device.get(9))&&Arrays.equals((byte[])device.get(10),
          new byte[]{13,72,24,64,0}));
     }catch(IOException e){
      if(allowed||state.directCapabilities()!=0)throw e;
     }
    }
   }
   Attempt attempt=new Attempt();
   check(state.wifiCapabilities()==0);
   attempt.checkDirect(false);
   state.pin=full;state.saved=binding;
   check(state.wifiCapabilities()!=0);
   attempt.checkDirect(false); // an opening capability is not a service grant
   state.pin=null;state.verified=full;state.saved=null;
   attempt.checkDirect(false);
   state.current=true;state.synced=true;attempt.checkDirect(false);
   state.saved=binding;attempt.checkDirect(true); // first account sync, same parent
   state.pin=full;attempt.checkDirect(true); // previously pinned reconnect
   state.current=false;attempt.checkDirect(false);
   state.current=true;state.verified=other;attempt.checkDirect(false);
   state.verified=full;state.pin=other;attempt.checkDirect(false);
   state.pin=full;state.pause=binding;attempt.checkDirect(false);
   state.pause=null;state.enabled=false;attempt.checkDirect(false);
   state.enabled=true;state.saved="1:"+full;attempt.checkDirect(false);
   sink.setSoTimeout(100);
   try{sink.receive(new DatagramPacket(new byte[2048],2048));throw new AssertionError("unexpected hello");}
   catch(SocketTimeoutException expected){}
  }
 }
 static void authorization(LyraAccountAuth parent,KeyPair pc,KeyPair pad)throws Exception{
  for(int type:new int[]{4,21})firstComputer(parent,type);
  System.out.println("PASS: PC initial capability vs verified secondary socket, first sync, pause and replacement");
  final int slot=128;
  final Inet4Address mockLocal=(Inet4Address)InetAddress.getByName("192.168.49.2");
  final String service="com.miui.mishare.connectivity:miLyraShareTransfer";
  final int full=901,remote=1;
  InetAddress ip=InetAddress.getByName("127.0.0.1");
  byte[] advertise=offer("DIRECT-xyFixture","192.168.49.1",43000,32);
  byte[] req=concat(number(1,1),bytes(2,concat(number(1,1),text(2,service),number(4,16),number(5,10000),number(6,32))));
  byte[] invitation=concat(number(1,3),bytes(8,advertise));
  class Gate implements ExpressInbox.Gate {
   int requested,started,closed;
   String stage;
   boolean live=true,groupReady;
   public DirectUpgrade.Join direct(){
    requested++;
    return new DirectUpgrade.Join(){
     public void begin(DirectUpgrade.Offer offer){check(offer.port==43000);started++;}
     public Inet4Address poll(){return groupReady?mockLocal:null;}
     public int groupChannel(){check(groupReady&&live&&closed==0);return 149;}
     public void close(){closed++;}
    };
   }
   public boolean active(){return live;}
   public boolean directEnabled(){return true;}
   public PendingBatch.Store<?> storage(ExpressInbox j){throw new AssertionError("no file I/O before second transport is attached");}
   public boolean approve(ExpressInbox j,String p,List<ExpressInbox.Entry> es,long size){throw new AssertionError();}
   public void status(String msg){stage=msg;}
   public void progress(ExpressInbox j,long got,long total){throw new AssertionError();}
   public void finished(ExpressInbox j,String msg,boolean saved){throw new AssertionError();}
  }
  class Path implements InboundShare.Physical {
   final DirectUpgrade.Offer offer;
   final LyraChannel.Sink receiver;
   final ArrayDeque<byte[]> sent=new ArrayDeque<>(),input=new ArrayDeque<>();
   boolean closed;
   Path(DirectUpgrade.Offer offer,LyraChannel.Sink receiver){this.offer=offer;this.receiver=receiver;}
   public InetAddress localAddress(){return mockLocal;}
   public InetAddress peerAddress(){return offer.owner;}
   public void send(byte[] frame){check(!closed);sent.add(frame);}
   public byte[] introduction(int wlan,int group){return DirectUpgrade.introduction("fixture",offer,wlan,group);}
   public boolean drained(){return true;}
   public void pump()throws Exception{if(!input.isEmpty())receiver.receive(input.remove());}
   public void close(){check(!closed);closed=true;}
  }
  class Keys extends GlobalHidSmoke.Pad {
   boolean lan;
   int callbacks;
   public boolean preferLan(){return lan;}
   public void lanReady(){callbacks++;}
   final Gate transport=new Gate();
   SynergyProtocol.Request ticket;
   public SynergyProtocol.Request request(){return ticket;}
   public DirectUpgrade.Join direct(){return transport.direct();}
  }
  class Standby implements SynergyProtocol.Invitation {
   Keys selected;
   boolean after;
   public boolean afterDisplay(){return after;}
   SynergyProtocol.Request pending;
   public boolean active(){return true;}
   public SynergyProtocol.Gate foreground(){return selected;}
   public void pending(SynergyProtocol.Request t){pending=t;}
   public void status(String s){}
  }
  for(int test=0;test<6;test++){
   Keys keys=new Keys();
   keys.lan=test==4;
   Gate g=keys.transport;
   Standby s=new Standby();
   s.after=test==5;
   ArrayDeque<byte[]> frames=new ArrayDeque<>();
   LyraAccountAuth sender=new LyraAccountAuth(InboxCheck.id(pc,pad));
   Path[] path={null};
   try(InboundShare in=new InboundShare(null,parent,2,ip,ip,"fixture","local.fixture",frames::add,
       (local,offer,rx)->path[0]=new Path(offer,rx))){
    in.handle(logicalRequest(SynergyProtocol.SERVICE,16,sender.accountFeature(),full),s);
    check(logicalMessage(frames.remove()).type==5);
    in.handle(authFrame(sender.start(),slot,full),s);
    sender.accept(logicalMessage(frames.remove()).authData);
    in.handle(authFrame(sender.nextHandshake(),slot,full),s);
    sender.accept(logicalMessage(frames.remove()).authData);
    byte[] r=concat(number(1,1),bytes(2,concat(text(2,SynergyProtocol.SERVICE),number(6,32))));
    if(test==3)r=concat(r,bytes(8,advertise));
    in.handle(InboxCheck.reply(remote,slot,full,false,r),s);
    check(s.pending==null&&g.requested==0);
    in.handle(InboxCheck.reply(remote,slot,full,true,sender.encrypt(r)),s);
    if(test==5){
     check(s.pending==null&&g.requested==0&&logicalMessage(frames.remove(),sender).type==4);
     check(frames.isEmpty()&&!in.usingSocket()&&parent.ready());
     System.out.println("PASS: authenticated post-display retry closes before keyboard prompt or direct reservation");
     continue;
    }
    check(s.pending!=null&&s.pending.pending()&&g.requested==0&&frames.isEmpty());
    if(test==0){s.pending.dismiss();in.poll(s);check(g.requested==0);continue;}
    s.selected=keys;
    in.poll(s);
    check(g.requested==0&&frames.isEmpty());
    keys.ticket=s.pending;in.poll(s);
    if(test==4){
     check(!s.pending.pending()&&s.pending.live()&&g.requested==0&&keys.callbacks==1);
     check(logicalMessage(frames.remove(),sender).type==4&&parent.ready());
     in.poll(s);check(keys.callbacks==1&&keys.live&&frames.isEmpty());
     s.pending.dismiss();check(!s.pending.live());continue;
    }
    check(!s.pending.pending()&&g.requested==1&&logicalMessage(frames.remove(),sender).type==2);
    if(test==1){keys.live=false;in.poll(s);check(g.closed==1&&g.started==0);continue;}
    in.handle(InboxCheck.reply(remote,slot,full,true,sender.encrypt(invitation)),s);
    check(g.started==1&&g.requested==1&&path[0]==null);
    g.groupReady=true;in.poll(s);
    Path p=path[0];
    p.input.add(wrap(concat(number(1,1),number(2,2))));in.poll(s);
    check(logicalMessage(p.sent.remove(),sender).type==7);
    byte[] ack=concat(number(1,7),bytes(8,number(1,4)));
    p.input.add(InboxCheck.reply(remote,slot,test==2?full+1:full,true,sender.encrypt(ack)));in.poll(s);
    if(test==2){check(p.closed&&g.closed==1);continue;}
    p.input.add(userPayload(sender,slot,proxyRequest(full)));in.poll(s);
    check(receivedPayload(p.sent.remove(),sender)[2]==6);
    in.poll(s,System.nanoTime()+46_000_000_000L);
    check(!p.closed&&s.pending.live());
    g.groupReady=false;in.poll(s);
    check(p.closed&&g.closed==1&&!s.pending.live()&&!keys.live);
   }finally{sender.clear();}
  }
  System.out.println("PASS PC keyboard: consent, cancellation, authenticated direct migration, proxy and teardown");
  for(int scenario=0;scenario<12;scenario++){
   Gate g=new Gate();
   ArrayDeque<byte[]> frames=new ArrayDeque<>();
   LyraAccountAuth sender=new LyraAccountAuth(InboxCheck.id(pc,pad));
   Path[] path={null};
   try(InboundShare in=new InboundShare(null,parent,2,ip,ip,"fixture","local.fixture",frames::add,(local,offer,rx)->{
     check(g.live&&g.started==1&&local.equals(mockLocal)&&path[0]==null);
     return path[0]=new Path(offer,rx);
   })){
    if(scenario==7){
     byte[] cache=concat(req,bytes(8,advertise));
     byte[] sync=concat(number(1,5),bytes(6,concat(number(1,10000),number(2,16),text(4,service),bytes(8,cache))));
     in.handle(InboxCheck.reply(remote,0,full,false,sync),g);
    }else in.handle(logicalRequest(service,16,sender.accountFeature(),full),g);
    check(logicalMessage(frames.remove()).type==5);
    in.handle(authFrame(sender.start(),128,full),g);
    sender.accept(logicalMessage(frames.remove()).authData);
    in.handle(authFrame(sender.nextHandshake(),128,full),g);
    sender.accept(logicalMessage(frames.remove()).authData);
    check(sender.ready()&&g.requested==0&&frames.isEmpty());
    in.handle(InboxCheck.reply(remote,128,full,false,concat(req,bytes(8,advertise))),g);
    check(g.requested==0&&g.started==0&&frames.isEmpty());
    in.handle(InboxCheck.reply(remote,128,full,true,sender.encrypt(req)),g);
    Map<Integer,Object> accepted=fields(logicalMessage(frames.remove(),sender).raw);
    check(accepted.get(1).equals(2L)&&sub(accepted,8).get(1).equals(2L)&&g.requested==1&&g.started==0);
    in.handle(InboxCheck.reply(remote,128,full,false,invitation),g);
    check(g.started==0);
    if(scenario==9||scenario==10){
     // Same authenticated service, with the group arriving on the retry
     // rather than a separate logical ACK. It may never replace a live join.
     byte[] retry=concat(req,bytes(8,advertise));
     in.handle(InboxCheck.reply(remote,128,full,false,retry),g);
     check(g.started==0&&frames.isEmpty());
     if(scenario==10){
      byte[] changed=concat(req,bytes(2,concat(text(2,service),number(6,128))),bytes(8,advertise));
      in.handle(InboxCheck.reply(remote,128,full,true,sender.encrypt(changed)),g);
      check(g.started==0&&g.closed==1&&frames.isEmpty()&&parent.ready());
      continue;
     }
     for(int i=0;i<2;i++){
      in.handle(InboxCheck.reply(remote,128,full,true,sender.encrypt(retry)),g);
      check(g.requested==1&&g.started==1&&g.closed==0);
      check(logicalMessage(frames.remove(),sender).type==2&&frames.isEmpty());
     }
    }
    byte[] msg=sender.encrypt(invitation);
    if(scenario==1)g.live=false;
    if(scenario==2)msg[msg.length-1]^=1;
    in.handle(InboxCheck.reply(remote,128,full,true,msg),g);
    check(g.started==(scenario==1||scenario==2?0:1));
    if(scenario==0){
     in.handle(InboxCheck.reply(remote,128,full,true,sender.encrypt(invitation)),g);
     check(g.started==1);
    }
    if(scenario==8){
     g.groupReady=true;in.poll(g,System.nanoTime()+46_000_000_000L);
     check(path[0]==null&&!in.usingSocket()&&g.closed==1);
    }
    if(scenario==11){
     g.groupReady=true;in.poll(g);
     check(path[0]!=null&&in.usingSocket());
     g.groupReady=false;in.poll(g);
     check(path[0].closed&&g.closed==1&&!in.usingSocket()&&parent.ready());
    }
    if(scenario>=3&&scenario<=6){
     check(path[0]==null&&!in.usingSocket());
     g.groupReady=true;in.poll(g);Path p=path[0];
     check(p!=null&&in.usingSocket()&&!p.closed);
     p.input.add(wrap(concat(number(1,1),number(2,2))));in.poll(g);
     LyraProtocol.LogicalMessage intro=logicalMessage(p.sent.remove(),sender);
     check(intro.type==7&&intro.remoteNetId==0&&intro.localNetId==slot);
     Map<Integer,Object> inner=sub(fields(intro.raw),8);
     check(inner.get(1).equals(3L)&&Arrays.equals((byte[])sub(inner,4).get(2),p.offer.server));
     check(sub(sub(inner,4),5).equals(Map.of(1,32L,3,149L)));
     byte[] ack=concat(number(1,7),bytes(8,concat(number(1,4),bytes(5,new byte[0]))));
     // A correctly authenticated ACK on the old carrier is not a migration.
     in.handle(InboxCheck.reply(remote,slot,full,true,sender.encrypt(ack)),g);
     check(!g.stage.contains("直连已验证"));
     boolean encrypted=scenario!=4;
     byte[] body=encrypted?sender.encrypt(ack):ack;
     if(scenario==6)body[body.length-1]^=1;
     p.input.add(InboxCheck.reply(remote,slot,scenario==5?full+1:full,encrypted,body));
     in.poll(g);
     if(scenario!=3){
      check(p.closed&&!in.usingSocket()&&!g.stage.contains("直连已验证"));
     }else{
      check(!p.closed&&in.usingSocket()&&g.stage.contains("直连已验证"));
      byte[] close=concat(number(1,4),bytes(5,number(1,10000)));
      in.handle(InboxCheck.reply(remote,slot,full,true,sender.encrypt(close)),g);
      check(!p.closed&&in.usingSocket());
      p.input.add(InboxCheck.reply(remote,slot,full,true,sender.encrypt(close)));in.poll(g);
      check(p.closed&&!in.usingSocket());
     }
     check(frames.isEmpty());
    }
    g.live=false;in.poll(g);
    check(g.closed==1&&parent.ready());
   }finally{sender.clear();}
  }
  System.out.println("PASS: direct auth, authenticated retry with offer, candidate-only ACK, exact channel binding, expiry, group loss, stale carrier isolation and teardown");
 }
 static void run()throws Exception{
  for(int i=0;i<3;i++){
   byte[] frame=request("id","tablet",2,true,i==0?0:DirectUpgrade.clientCapabilities(true),i==2);
   Map<Integer,Object> sync=sub(sub(sub(fields(Arrays.copyOfRange(frame,4,frame.length)),2),2),3);
   Map<Integer,Object> id=sub(sync,2);
   check(sync.get(3).equals(i==2?32L:128L)&&sync.get(3).equals(sync.get(5)));
   check(id.get(9).equals(i==0?384L:416L));
   check(i==0?!id.containsKey(10):Arrays.equals((byte[])id.get(10),new byte[]{13,72,24,64,0}));
  }
  check(DirectUpgrade.clientCapabilities(false)==0x00400848);
  Map<Integer,Object> q=sub(fields(DirectUpgrade.query(null,0)),3);
  check(q.get(2).equals(0L)&&q.get(3).equals(1L)&&sub(q,1).get(1).equals(32L)&&!sub(q,1).containsKey(4));
  byte[] roles=concat(number(1,32),number(2,2),bytes(3,concat(number(1,2),number(2,1),number(8,4))));
  byte[] attached=concat(number(1,2),bytes(3,bytes(5,roles)));
  Map<Integer,Object> activeChannel=sub(sub(fields(DirectUpgrade.query(attached,44)),3),1);
  check(activeChannel.size()==2&&activeChannel.get(1).equals(32L)&&activeChannel.get(2).equals(44L));
  for(int invalid:new int[]{-1,234,Integer.MAX_VALUE})
    check(!sub(sub(fields(DirectUpgrade.query(null,invalid)),3),1).containsKey(2));
  byte[] wrongMedium=concat(number(1,2),bytes(3,bytes(1,number(1,128))));
  try{DirectUpgrade.query(wrongMedium,44);throw new AssertionError();}catch(IOException validError){}
  Map<Integer,Object> client=sub(sub(sub(fields(DirectUpgrade.query(attached,44)),3),5),3);
  check(client.get(1).equals(2L)&&client.get(3).equals(1L)&&client.get(2).equals(0L)&&client.get(6).equals(4L)&&!client.containsKey(8));
  byte[] legacy=concat(number(1,2),bytes(3,concat(number(2,1),
    bytes(5,concat(number(1,32),number(2,2))))));
  Map<Integer,Object> windowsClient=sub(sub(sub(fields(DirectUpgrade.query(legacy,0)),3),5),3);
  check(windowsClient.get(1).equals(2L)&&windowsClient.get(5).equals(32L)&&!windowsClient.containsKey(6));
  String ssid="DIRECT-xyFixture",host="192.168.49.1";
  String pcAddress="02:00:00:00:00:01";
  check(DirectUpgrade.OwnerChoice.label(pcAddress).equals("1127176936"));
  for(String bad:new String[]{"00:00:00:00:00:00","02:00:00:00:00:00","01:11:22:33:44:55","invalid",null})
   check(DirectUpgrade.OwnerChoice.label(bad).isEmpty());
  for(String bad:new String[]{null,"","4294967296","abcdefghij","123456789"}){
   try{new DirectUpgrade.OwnerChoice(bad);throw new AssertionError();}catch(IllegalArgumentException ok){}
  }
  DirectUpgrade.OwnerChoice choice=new DirectUpgrade.OwnerChoice("1127176936");
  check(!choice.selected(pcAddress)&&!choice.select("02:00:00:00:00:02",true,true,true));
  check(!choice.select(pcAddress,false,true,true)&&!choice.select(pcAddress,true,false,true));
  check(!choice.select(pcAddress,true,true,false)&&choice.select(pcAddress,true,true,true));
  check(choice.selected(pcAddress)&&!choice.selected(null)&&!choice.selected("02:00:00:00:00:02"));
  check(!choice.select(pcAddress,true,true,true));
  System.out.println("PASS: one-shot PC owner selector, wrong owner, busy, PBC and invalid-address checks");
  DirectUpgrade.Offer valid=DirectUpgrade.parse(offer(ssid,host,43000,32));
  check(valid.port==43000&&valid.owner.getHostAddress().equals(host));
  Map<Integer,Object> introduction=fields(DirectUpgrade.introduction("id",valid,44,149));
  check(introduction.get(1).equals(3L)&&!sub(introduction,4).containsKey(4)&&!sub(sub(introduction,4),5).containsKey(4));
  check(sub(sub(introduction,4),5).equals(Map.of(1,32L,2,44L,3,149L)));
  check(sub(sub(fields(DirectUpgrade.introduction("id",valid,36,36)),4),5).equals(Map.of(1,32L,2,36L,3,36L)));
  for(int invalid:new int[]{0,-1,234,5745}){
   check(sub(sub(fields(DirectUpgrade.introduction("id",valid,invalid,invalid)),4),5).equals(Map.of(1,32L)));
   check(sub(sub(fields(DirectUpgrade.introduction("id",valid,44,invalid)),4),5).equals(Map.of(1,32L,2,44L)));
   check(sub(sub(fields(DirectUpgrade.introduction("id",valid,invalid,149)),4),5).equals(Map.of(1,32L,3,149L)));
  }
  byte[] group=concat(text(1,ssid),text(2,"test-fixture"));
  byte[] endpoint=concat(text(1,host),number(2,43000));
  byte[] alt=concat(number(1,1),bytes(2,bytes(1,concat(number(1,32),bytes(4,endpoint),bytes(5,group)))));
  DirectUpgrade.Offer noId=DirectUpgrade.parse(alt);
  check(noId.port==43000&&noId.server.length==0&&!sub(fields(DirectUpgrade.introduction("id",noId,0,0)),4).containsKey(2));
  for(byte[] bad:new byte[][]{offer("normal",host,43000,32),offer(ssid,host,22,32),offer(ssid,host,65536,32),
      offer(ssid,"localhost",43000,32),offer(ssid,"8.8.8.8",43000,32),offer(ssid,host,43000,128)}){
   try{DirectUpgrade.parse(bad);throw new AssertionError();}catch(IOException ok){}
  }
  System.out.println("PASS: PC direct capability, GC-only query, secondary sync, group and endpoint limits");
 }
}
