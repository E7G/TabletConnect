// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.net.InetAddress;
import java.security.KeyPair;
import java.util.*;
import static local.tabletshare.lyra.LyraProtocol.*;
import static local.tabletshare.lyra.InboxCheck.ok;

/** All identities, commands and telemetry here are synthetic. No Android or audio. */
final class CenterChannelCheck implements CenterChannel.Host {
 boolean live=true,allowed=false,playing;
 int count,seen=-1;
 public boolean live(){return live;}
 public int percent(){return 73;}
 int plug=2;
 public int plugged(){return plug;}
 public boolean allowsRing(){return allowed;}
 public int ring(int m){
  if(m==3)return playing?100:101;
  count++;playing=m==1;return 0;
 }
 boolean handset=true,phone;
 public boolean phonePeer(){return phone;}
 public boolean desktop(){return !handset;}
 public boolean queryBattery(){return handset;}
 int readings,lastPlug=-1;
 public void observed(int percent,int plug){seen=percent;lastPlug=plug;readings++;}
 private static void phoneFairness(){
  CenterChannel.Probe probe=new CenterChannel.Probe();
  ok(!probe.schedule(400,false,true)&&!probe.schedule(450,true,false));
  ok(probe.schedule(500,true,true)); // no 15 minute penalty after boot
  ok(!probe.schedule(600,true,true));
  probe.finished();
  ok(!probe.schedule(200000,true,true)); // no periodic poll on a stationary page
  ok(!probe.schedule(200001,false,true)&&probe.schedule(200002,true,true));probe.finished();
  ok(!probe.schedule(201000,false,true)&&!probe.schedule(201001,true,true));
  ok(probe.schedule(291000,true,true));probe.finished();
  long wall=System.currentTimeMillis();
  CenterChannelCheck host=new CenterChannelCheck();
  host.phone=true;
  CenterChannel phoneGate=new CenterChannel(host);
  CenterChannel.Exchange lane=phoneGate.openInbound(false);
  byte[] ask=CenterChannel.request(CenterChannel.POWER,wall);
  ok(Arrays.equals(lane.tick(0),ask)&&!lane.yieldPhone(9999,true)&&lane.yieldPhone(10000,true));
  ok(!phoneGate.hasInbound());
  lane=phoneGate.openInbound(false);
  ok(lane.receive(ask,12000,wall)[3]==73);
  ok(!lane.yieldPhone(13999,true)&&!lane.yieldPhone(14000,false));
  java.util.concurrent.CompletableFuture<byte[]> query=phoneGate.submit(CenterChannel.STATUS);
  ok(!lane.yieldPhone(14001,true));
  ok(Arrays.equals(lane.tick(14002),new byte[]{3,0,3}));
  lane.receive(ask,14003,wall);
  ok(!lane.yieldPhone(16500,true)&&!query.isDone());
  lane.receive(new byte[]{6,1,3,101},17000,wall);
  ok(query.isDone()&&!lane.yieldPhone(18999,true)&&lane.yieldPhone(19000,true));
  ok(!phoneGate.hasInbound()&&phoneGate.submit(CenterChannel.POWER)==null);
  CenterChannel.Exchange newer=phoneGate.openInbound(false);
  lane.closeInbound();
  ok(phoneGate.hasInbound()&&newer.receive(ask,19001,wall)[3]==73);
  newer.closeInbound();
  host.phone=false;host.handset=false;
  CenterChannel.Exchange pc=phoneGate.openInbound(true);
  pc.receive(ask,100,wall);
  ok(!pc.yieldPhone(85000,true));
  pc.closeInbound();
  System.out.println("PASS: no background redial, first-boot probe, phone idle release after ACK, manual command held, PC isolation");
 }
 private static void continuousPower(){
  long wall=System.currentTimeMillis();
  CenterChannelCheck host=new CenterChannelCheck();
  CenterChannel gate=new CenterChannel(host);
  byte[] ask=CenterChannel.request(0,wall),ac={5,1,-128,80,1,0,0,0,0,0,0};
  byte[] off=ac.clone();off[4]=0;
  CenterChannel.Exchange phone=gate.openInbound(false);
  phone.receive(ac,0,wall);
  ok(host.readings==0&&Arrays.equals(phone.tick(1),ask));
  phone.receive(ac,13000,wall); // first response too late
  ok(host.readings==0&&Arrays.equals(phone.tick(60001),ask));
  phone.receive(ac,60002,wall);
  phone.receive(ac,68000,wall);
  ok(host.readings==1&&host.lastPlug==1);
  phone.receive(off,95000,wall);
  ok(host.readings==2&&host.seen==80&&host.lastPlug==0);
  phone.receive(off,97000,wall);
  phone.receive(ac,185001,wall);
  ok(host.readings==2&&Arrays.equals(phone.tick(185002),ask));
  phone.receive(off,185003,wall);
  ok(host.readings==3);
  phone.closeInbound();
  phone.receive(ac,185004,wall);
  ok(host.readings==3&&phone.tick(245003)==null);

  host.handset=false;
  CenterChannel.Exchange unguarded=gate.openInbound(false),pc=gate.openInbound(true),other=gate.openInbound(true);
  ok(pc.tick(1)==null&&pc.receive(ask,10,wall)[4]==2);
  ok(unguarded.receive(ask,10,wall)[4]==2);
  host.plug=4;
  ok(unguarded.tick(3100)==null&&other.tick(3100)==null&&pc.tick(3009)==null);
  ok(pc.tick(3010)[4]==4&&pc.tick(6100)==null);
  ok(other.receive(ask,6300,wall)[4]==4);
  host.plug=0;
  ok(pc.tick(9500)==null&&other.tick(9500)[4]==0);
  other.receive(CenterChannel.request(3,wall),9600,wall);
  host.plug=1;
  ok(other.tick(13000)==null&&other.receive(ask,13001,wall)[4]==1);
  host.plug=8;host.live=false;
  ok(other.tick(16500)==null);
  other.closeInbound();host.live=true;
  ok(other.tick(17000)==null&&pc.tick(17000)==null);
  for(int p=-1;p<=16;p++)for(int n=-1;n<=101;n++){
   boolean valid=p>=0&&p<=15&&n>=0&&n<=100;
   ok(CenterChannel.packPower(n,p)==(valid?((n<<8)|p):-1));
  }
  System.out.println("PASS: live power between polls, cable type, expiry, guarded PC lane isolation, close and revoke");
 }
 private static byte[] reply(ArrayDeque<byte[]> out,LyraAccountAuth c)throws Exception{
  byte[] p=receivedPayload(out.remove(),c);
  ok(p[2]==1&&p.length>=28&&p[20]==(byte)0x82);
  return Arrays.copyOfRange(p,28,p.length);
 }
 private static void concurrent(LyraAccountAuth parent,KeyPair pc,KeyPair pad)throws Exception{
  CenterChannelCheck h=new CenterChannelCheck();
  h.handset=false;h.allowed=true;
  CenterChannel gate=new CenterChannel(h);
  InetAddress loop=InetAddress.getLoopbackAddress();
  ArrayDeque<byte[]> out=new ArrayDeque<>();
  InboundShare[] slots=new InboundShare[InboundShare.PROFILE_COUNT];
  LyraAccountAuth[] peers=new LyraAccountAuth[slots.length];
  for(int i=0;i<slots.length;i++){
   slots[i]=new InboundShare(null,parent,4,loop,loop,"test","local.test",out::add).centerOnly(i);
   peers[i]=new LyraAccountAuth(InboxCheck.id(pc,pad));
  }
  try{
   long now=System.currentTimeMillis();
   for(int i=0;i<slots.length;i++){
    int child=9300+i,id=129+i;
    LyraAccountAuth c=peers[i];
    byte[] hello=logicalRequest(CenterChannel.SERVICE,16,c.accountFeature(),child);
    ok(InboundShare.routeCenter(hello,slots,gate));
    ok(logicalMessage(out.remove()).localNetId==id);
    ok(InboundShare.routeCenter(hello,slots,gate)&&out.isEmpty());
    ok(InboundShare.routeCenter(authFrame(c.start(),id,child),slots,gate));
    c.accept(logicalMessage(out.remove()).authData);
    ok(InboundShare.routeCenter(authFrame(c.nextHandshake(),id,child),slots,gate));
    c.accept(logicalMessage(out.remove()).authData);
    ok(c.ready());
    ok(InboundShare.routeCenter(encryptedRequest(c,id,new byte[0],CenterChannel.SERVICE,child),slots,gate));
    ok(logicalMessage(out.remove(),c).type==2);
    ok(InboundShare.routeCenter(responseAck(c,id,child),slots,gate));
    ok(InboundShare.routeCenter(userPayload(c,id,proxyRequest(child)),slots,gate));
    ok(receivedPayload(out.remove(),c)[2]==6);
    int method=i;
    byte[] event=CenterChannel.request(method,now+i);
    ok(InboundShare.routeCenter(userPayload(c,id,proxyData(1,event)),slots,gate));
    ok(CenterChannel.response(method,reply(out,c))==(i==0?73:i==3?101:0));
    ok(h.playing==(i==1));
   }
   ok(InboundShare.routeCenter(logicalRequest(CenterChannel.SERVICE,16,peers[0].accountFeature(),9812),slots,gate));
   ok(out.isEmpty()&&!InboundShare.routeCenter(logicalRequest(LanInboxCheck.SERVICE,16,peers[0].accountFeature(),9813),slots,gate));
   ok(InboundShare.routeCenter(userPayload(peers[0],129,proxyData(1,CenterChannel.request(1,now+1))),slots,gate));
   ok(out.isEmpty()&&h.count==2&&!h.playing);
   ok(InboundShare.routeCenter(userPayload(peers[0],129,proxyData(1,CenterChannel.request(0,now))),slots,gate));
   ok(CenterChannel.response(0,reply(out,peers[0]))==73);
   h.live=false;
   for(InboundShare slot:slots)slot.poll(gate);
   ok(!gate.hasInbound()&&parent.ready());
   System.out.println("PASS: parallel PC status, locate start, stop, replay denial, cap and original power channel");
  }finally{for(InboundShare slot:slots)slot.close();for(LyraAccountAuth c:peers)c.clear();}
 }
 static void run(LyraAccountAuth parent,KeyPair pc,KeyPair pad)throws Exception{
  phoneFairness();
  continuousPower();
  CenterChannelCheck desktop=new CenterChannelCheck();
  CenterChannel model=new CenterChannel(desktop);
  byte[] go=concat(new byte[]{3,0,1},"Test/Notebook".getBytes(java.nio.charset.StandardCharsets.UTF_8));
  byte[] halt={3,0,2};
  long wall=System.currentTimeMillis();
  ok(model.openInbound(true).receive(go,0,wall)==null);
  desktop.handset=false;
  ok(model.openInbound(false).receive(go,0,wall)==null&&model.answer(halt,wall)==null);
  CenterChannel.Exchange win=model.openInbound(true),win2=model.openInbound(true);
  ok(CenterChannel.response(1,win.receive(go,0,wall))==303&&desktop.count==0);
  desktop.allowed=true;
  for(byte[] bad:new byte[][]{{3,0,1},{3,0,1,47},{3,0,1,1,47,2},{3,0,1,65,47,47,66},
          {3,0,1,47,(byte)255},{3,0,2,1},CenterChannel.request(1,wall-60000)})
   ok(win.receive(bad,1,wall)==null);
  ok(CenterChannel.response(1,win.receive(go,2,wall))==0&&desktop.playing);
  ok(CenterChannel.response(1,win2.receive(go,5,wall))==0&&desktop.count==1);
  ok(CenterChannel.response(2,win2.receive(halt,6,wall))==0&&!desktop.playing);
  ok(CenterChannel.response(1,win.receive(go,8,wall))==303&&desktop.count==2);
  ok(CenterChannel.response(1,win.receive(go,30002,wall))==0);
  desktop.live=false;
  ok(win.receive(go,60002,wall)==null&&desktop.count==3);
  try(SdkFileLane a=new SdkFileLane();SdkFileLane b=new SdkFileLane()){
   b.guardProfile();
   ok(a.port(b.acceptRequest(a.request(912),912,4132))==4132);
   a.confirm(b.acceptAssociation(a.associate()));
   byte[] packet=a.encode(go);
   ok(Arrays.equals(b.decode(packet),go));
   try{b.decode(packet);throw new AssertionError("repeated GCM packet");}
   catch(java.io.IOException expected){}
  }
  System.out.println("PASS: compact PC locate, permission, cooldown, GCM replay, strict handset and malformed rejection");
  concurrent(parent,pc,pad);
  CenterChannelCheck h=new CenterChannelCheck();
  for(int flags=0;flags<128;flags++){
   boolean grant=(flags&1)!=0,alarm=(flags&2)!=0,idle=(flags&4)!=0,quietOff=(flags&8)!=0;
   boolean normal=(flags&16)!=0,vibrate=(flags&32)!=0,sound=(flags&64)!=0;
   boolean expected=grant&&idle&&quietOff&&sound&&(normal||vibrate&&alarm);
   ok(LocateTone.audible(grant,alarm,idle,quietOff,normal,vibrate,sound,19999)==expected);
   ok(!LocateTone.audible(grant,alarm,idle,quietOff,normal,vibrate,sound,20000));
  }
  short[] wave=LocateTone.samples();
  ok(wave.length==LocateTone.RATE*2&&wave[0]==0&&wave[wave.length-1]==0);
  int peak=0;
  for(short sample:wave)peak=Math.max(peak,Math.abs(sample));
  ok(peak>20000&&peak<25000&&LocateTone.gain(0)<LocateTone.gain(500)&&
     LocateTone.gain(18000)<=.72f&&LocateTone.gain(20000)==0);
  System.out.println("PASS: locate alarm opt-in, mute and DND, calls, 20s cut-off, PCM loop and gradual gain");
  CenterChannel server=new CenterChannel(h);
  String service=CenterChannel.SERVICE;
  ok(InboundShare.supports(server,service)&&!InboundShare.supports(server,SynergyProtocol.SERVICE)&&
     !InboundShare.supports(server,LanInboxCheck.SERVICE));
  ok(LyraNetworking.centerService(false).length==0&&Arrays.equals(LyraNetworking.centerService(true),
     bytes(14,concat(text(1,"shared_channel"),text(2,"com.milink.service"),bytes(3,new byte[]{1}),number(4,1)))));
  long now=System.currentTimeMillis();
  byte[] ask=new byte[]{2,0,(byte)128},power={5,1,(byte)128,73,2,0,0,0,0,0,0};
  CenterChannel.Exchange early=server.exchange();
  h.live=false;
  ok(early.tick(0)==null);
  h.live=true;
  ok(Arrays.equals(early.tick(10),ask));
  ok(early.tick(11)==null&&early.tick(300)==null);
  ok(early.receive(power,350,now)==null&&h.seen==73&&Arrays.equals(early.tick(400),power));
  ok(early.tick(4000)==null);
  h.seen=-1;
  System.out.println("PASS: query before snapshot on granted phone, no unsolicited first frame, no duplicate");
  CenterChannel.Exchange exchange=server.exchange();
  ok(Arrays.equals(exchange.tick(0),ask)&&exchange.tick(1000)==null);
  byte[] peerPower=power.clone();peerPower[3]=78;
  ok(exchange.receive(peerPower,1100,now)==null&&h.seen==78);
  ok(Arrays.equals(exchange.tick(1200),power)&&exchange.tick(5500)==null);
  h.plug=0;
  byte[] changed=exchange.tick(6000);
  ok(changed!=null&&changed[4]==0&&changed[3]==73);
  h.plug=2;
  ok(exchange.tick(7010)==null&&Arrays.equals(exchange.tick(9010),power));
  ok(Arrays.equals(exchange.receive(ask,9400,now),power));
  h.live=false;
  ok(exchange.tick(60000)==null&&exchange.receive(ask,60000,now)==null);
  h.live=true;h.seen=-1;
  System.out.println("PASS: duplex power request, verified response, local push, cable changes, duplicate suppression, revocation");
  ok(Arrays.equals(ask,CenterChannel.request(0,now))&&Arrays.equals(server.answer(ask,now),power));
  ok(CenterChannel.response(0,power)==73&&CenterChannel.response(0,Arrays.copyOf(power,10))==-1);
  byte[] malformed=power.clone();malformed[3]=101;
  ok(CenterChannel.response(0,malformed)==-1);
  CenterChannel.Exchange next=server.exchange();
  ok(next.receive(power,1000,now)==null&&h.seen==-1);
  ok(Arrays.equals(next.tick(1001),ask)&&next.tick(1501)==null);
  ok(server.answer(new byte[]{2,0,1},now)==null&&server.answer(new byte[]{3,0,1},now)==null);
  ok(CenterChannel.response(1,server.answer(CenterChannel.request(1,now-2),now))==303&&h.count==0);
  h.allowed=true;
  ok(server.answer(CenterChannel.request(1,now-90000),now)==null);
  ok(server.answer(CenterChannel.request(1,now+90000),now)==null);
  ok(server.answer(new byte[513],now)==null&&h.count==0);
  InetAddress loop=InetAddress.getLoopbackAddress();
  ArrayDeque<byte[]> out=new ArrayDeque<>();
  ok(InboundShare.profileTransport(128,null)&&InboundShare.profileTransport(384,new byte[0]));
  ok(!InboundShare.profileTransport(128,new byte[]{1})&&!InboundShare.profileTransport(32,null));
  ok(!InboundShare.profileTransport(0,0L)&&!InboundShare.profileTransport(-1,new byte[0]));
  int full=8767,slot=129;
  LyraAccountAuth c=new LyraAccountAuth(InboxCheck.id(pc,pad));
  try(InboundShare inbound=new InboundShare(null,parent,1,loop,loop,"test","local.test",out::add).centerOnly()){
   byte[] hello=logicalRequest(service,16,c.accountFeature(),full);
   ok(InboundShare.centerFrame(hello));
   ok(!InboundShare.centerFrame(logicalRequest(LanInboxCheck.SERVICE,16,c.accountFeature(),full)));
   inbound.handle(hello,server);ok(logicalMessage(out.remove()).type==5);
   byte[] auth=authFrame(c.start(),slot,full);ok(InboundShare.centerFrame(auth));
   inbound.handle(auth,server);c.accept(logicalMessage(out.remove()).authData);
   inbound.handle(authFrame(c.nextHandshake(),slot,full),server);c.accept(logicalMessage(out.remove()).authData);
   ok(c.ready());
   inbound.handle(encryptedRequest(c,slot,new byte[0],service,full),server);
   ok(logicalMessage(out.remove(),c).type==2);
   inbound.handle(responseAck(c,slot,full),server);
   inbound.handle(userPayload(c,slot,proxyRequest(full)),server);
   ok(receivedPayload(out.remove(),c)[2]==6);
   inbound.poll(server);
   ok(Arrays.equals(reply(out,c),ask));
   inbound.handle(userPayload(c,slot,proxyData(1,power)),server);
   ok(h.seen==73&&out.isEmpty());
   inbound.handle(userPayload(c,slot,proxyData(1,ask)),server);
   ok(Arrays.equals(reply(out,c),power));
   ok(server.hasInbound());
   java.util.concurrent.CompletableFuture<byte[]> manual=server.submit(CenterChannel.STATUS);
   try{server.submit(CenterChannel.START);throw new AssertionError("overlapping command");}
   catch(IllegalStateException expected){}
   inbound.poll(server);
   ok(Arrays.equals(reply(out,c),new byte[]{3,0,3}));
   inbound.poll(server);
   ok(out.isEmpty()&&!manual.isDone());
   inbound.handle(userPayload(c,slot,proxyData(1,ask)),server);
   ok(!manual.isDone()&&Arrays.equals(reply(out,c),power));
   inbound.handle(userPayload(c,slot,proxyData(1,new byte[]{6,1,3,101})),server);
   ok(manual.isDone()&&CenterChannel.response(3,manual.join())==101);
   java.util.concurrent.CompletableFuture<byte[]> cancel=server.submit(CenterChannel.START);
   cancel.cancel(false);
   inbound.poll(server);
   ok(out.isEmpty());
   java.util.concurrent.CompletableFuture<byte[]> refresh=server.submit(CenterChannel.POWER);
   inbound.poll(server);
   ok(Arrays.equals(reply(out,c),ask));
   inbound.handle(userPayload(c,slot,proxyData(1,power)),server);
   ok(refresh.isDone()&&Arrays.equals(refresh.join(),power));
   long t=System.nanoTime();
   h.plug=0;
   inbound.poll(server,t+3500000000L);
   byte[] unplugged=power.clone();unplugged[4]=0;
   ok(Arrays.equals(reply(out,c),unplugged));
   inbound.poll(server,t+7000000000L);
   ok(out.isEmpty());
   System.out.println("PASS: inbound profile update after unplug, no duplicate, independent session");
   byte[] ring=concat(new byte[]{3,0,1},("Test/Phone/"+now).getBytes(java.nio.charset.StandardCharsets.UTF_8));
   byte[] start=userPayload(c,slot,proxyData(1,ring));
   ok(InboundShare.centerFrame(start));
   inbound.handle(start,server);
   ok(Arrays.equals(reply(out,c),new byte[]{6,1,1,0})&&h.count==1&&h.playing);
   inbound.handle(userPayload(c,slot,proxyData(1,ring)),server);
   ok(out.isEmpty()&&h.count==1);
   inbound.handle(userPayload(c,slot,proxyData(1,new byte[]{3,0,3})),server);
   ok(CenterChannel.response(3,reply(out,c))==100);
   inbound.handle(userPayload(c,slot,proxyData(1,CenterChannel.request(2,now+1))),server);
   ok(CenterChannel.response(2,reply(out,c))==0&&!h.playing&&h.count==2);
   java.util.concurrent.CompletableFuture<byte[]> lost=server.submit(CenterChannel.START);
   h.live=false;
   inbound.poll(server);
   ok(lost.isCompletedExceptionally()&&!server.hasInbound()&&server.submit(0)==null);
   System.out.println("PASS: inbound status and refresh, simultaneous remote request, cancel, busy and revoked without replay");
   inbound.handle(userPayload(c,slot,proxyData(1,ask)),server);
   ok(out.isEmpty()&&server.answer(ring,now)==null&&parent.ready());
  }finally{c.clear();}
  System.out.println("PASS: authenticated shared_channel, battery query and reply, ring start/status/stop, opt-out, expiry, replay and revoked session");
 }
}
