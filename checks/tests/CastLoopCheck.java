// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import local.tabletshare.FileTransfer;
import static local.tabletshare.lyra.InboxCheck.*;
import static local.tabletshare.lyra.LyraProtocol.*;
import static local.tabletshare.lyra.LyraDesktopProtocol.frame;

/** Fresh identities, two 127.0.0.1 UDP ports, production Networking and CAST
 * threads. Never uses Android accounts, discovery, user applications or input. */
public final class CastLoopCheck {
 private static final String ID="A1234567",PIN=ID+"4".repeat(56);
 private static final String APP="org.example.calc",NET="00150323";
 private static final class Port implements AutoCloseable {
  final InetAddress loop=InetAddress.getByName("127.0.0.1");
  final DatagramSocket socket=new DatagramSocket(0,loop);
  int sent,received;
  Port()throws Exception{socket.setSoTimeout(5000);}
  void write(byte[] value)throws Exception{
   socket.send(new DatagramPacket(value,value.length));
  }
  void send(byte[] frame)throws Exception{
   for(int i=0;i<segmentCount(frame.length,0);i++)write(segment(frame,i,sent++,received));
  }
  byte[] read()throws Exception{return read(true);}
  byte[] read(boolean acknowledge)throws Exception{
   ByteArrayOutputStream frame=new ByteArrayOutputStream();
   long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(6);
   while(System.nanoTime()<deadline){
    DatagramPacket p=new DatagramPacket(new byte[2048],2048);
    socket.receive(p);
    ok(p.getAddress().equals(loop));
    if(!socket.isConnected())socket.connect(p.getSocketAddress());
    ByteBuffer b=ByteBuffer.wrap(p.getData(),0,p.getLength()).order(ByteOrder.LITTLE_ENDIAN);
    ok(b.getInt()==0x12345678);
    int cmd=b.get()&255;
    if(cmd==82)continue;
    ok(cmd==81);
    int tail=b.get()&255;
    int ts=b.getInt(8),sn=b.getInt(12),len=b.getInt(20);
    ok(sn<=received&&p.getLength()==24+len);
    boolean fresh=sn==received;
    if(fresh&&!acknowledge){
     ok(tail==0);
     return Arrays.copyOfRange(p.getData(),24,p.getLength());
    }
    if(fresh)received++;
    write(ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).putInt(0x12345678)
       .put((byte)82).put((byte)0).putShort((short)128).putInt(ts).putInt(sn).putInt(received).putInt(0).array());
    if(!fresh)continue;
    frame.write(p.getData(),24,len);
    if(tail==0)return frame.toByteArray();
   }
   throw new AssertionError("KCP response timeout");
  }
  public void close(){socket.close();}
 }
 private static int accept(Port wire,InboundPair server,int slot,String service)throws Exception{
  return accept(wire,server,slot,service,null);
 }
 private static int accept(Port wire,InboundPair server,int slot,String service,byte[][] quick)throws Exception{
  return respond(wire,server,slot,service,quick,0);
 }
 private static int respond(Port wire,InboundPair server,int slot,String service,byte[][] quick,long status)throws Exception{
  byte[] first=wire.read();
  LogicalMessage hello=logicalMessage(first);
  ok(hello.type==5&&hello.localNetId==slot&&hello.trustLevel==16);
  int full=((Long)fields((byte[])fields((byte[])fields(Arrays.copyOfRange(first,4,first.length)).get(2)).get(1)).get(3)).intValue();
  int remote=40+slot;
  wire.send(reply(remote,slot,full,false,hello.raw));
  for(int i=0;i<2;i++){
   LogicalMessage m=logicalMessage(wire.read());
   ok(m.type==6&&m.localNetId==slot&&m.remoteNetId==remote);
   wire.send(reply(remote,slot,full,false,logicalMessage(authFrame(server.step(m.authData),slot,full)).raw));
  }
  LogicalMessage request=logicalMessage(wire.read(),server);
  ok(request.type==1&&request.localNetId==slot);
  Map<Integer,Object> meta=fields((byte[])fields(request.raw).get(2));
  ok(Arrays.equals((byte[])meta.get(2),service.getBytes(StandardCharsets.UTF_8)));
  if(quick!=null){
   ok(!meta.containsKey(6)&&CenterChannel.SERVICE.equals(service));
   quick[0]=SdkFileLane.profileRequest((byte[])meta.get(3),full);
   ok(quick[0]!=null);
  }
  byte[] allow=concat(number(1,2),bytes(3,number(1,status)));
  wire.send(reply(remote,slot,full,true,server.encrypt(allow)));
  if(status==0)ok(logicalMessage(wire.read(),server).type==3);
  return full;
 }
 private static final class Endpoint implements LyraChannel.Listener {
  volatile CenterChannel profile;
  public CenterChannel center(){return profile;}
  public int directCapabilities(){return DirectUpgrade.clientCapabilities(true);}
  final boolean relay;
  final CountDownLatch open=new CountDownLatch(1);
  final BlockingQueue<byte[]> queue=new LinkedBlockingQueue<>();
  Endpoint(boolean relay){this.relay=relay;}
  public boolean relaySdk(){return relay;}
  public void state(String ignored){}
  public void opened(){open.countDown();}
  public void received(byte[] bytes){queue.add(bytes);}
  byte[] read()throws Exception{
   byte[] b=queue.poll(4,TimeUnit.SECONDS);
   if(b==null)throw new AssertionError("missing application event");
   return b;
  }
 }
 static InboundPair peer(KeyPair phone,KeyPair pad)throws Exception{
  return new InboundPair(id(phone,pad),pad.getPublic(),MessageDigest.getInstance("SHA-256").digest(pad.getPublic().getEncoded()));
 }
 static void checkChild(ExecutorService pool,Port control,LyraChannel parent,KeyPair phone,KeyPair pad,int slot,int pulses)throws Exception{
  Endpoint client=new Endpoint(true);
  PcSendRoute ticket=PcSendRoute.forHandheld(1,ID,PIN);
  TabletDisplayLease lease=TabletDisplayLease.phone(ticket,ticket.token(),PIN,()->true);
  InboundPair server=peer(phone,pad);
  try(Port data=new Port();SdkFileLane sdk=new SdkFileLane();
      LyraChannel cast=new LyraChannel(MirrorRelay.SERVICE,new byte[0],client,new LyraAccountAuth(id(pad,phone)),ID,"Test")){
   Future<?> running=pool.submit(()->{cast.runPhoneRelay(parent,lease,ID);return null;});
   try{
    int full=accept(control,server,slot,MirrorRelay.SERVICE);
    byte[] request=control.read();
    ok(request[4]==40+slot);
    byte[] port=sdk.acceptRequest(receivedPayload(request,server),full,data.socket.getLocalPort());
    control.send(sdkReply(server,slot,port));
    data.send(sdk.acceptAssociation(data.read()));
    ok(client.open.await(4,TimeUnit.SECONDS));
    if(slot==2){
     // Two SDK messages, first split inside the Mirror prefix. The second
     // is multi-segment KCP and contains an older app's withdrawal.
     RelayWaiting window=new RelayWaiting();
     window.begin(1);
     String token=window.park(2,true);
     byte[] alert=frame(10,concat(text(1,"a"),text(3,"Synthetic"),text(7,"hidden")));
     byte[] event=frame(22,concat(text(1,"Calculator"),bytes(2,new byte[4500]),text(4,APP),number(10,1)));
     byte[] next=frame(22,concat(text(4,"org.example.old"),number(12,1)));
     data.send(sdk.encode(Arrays.copyOf(event,3)));
     data.send(sdk.encode(concat(Arrays.copyOfRange(event,3,event.length),alert,next)));
     MirrorRelay monitor=new MirrorRelay(true);
     LyraDesktopProtocol.Decoder decoder=new LyraDesktopProtocol.Decoder();
     for(int i=0;i<2;i++)decoder.acceptScoped(client.read(),window.inbox.scope(),(origin,type,b)->{
      if(type==10&&window.acceptsNotices(7))window.inbox.accept(origin,type,b,7);
      else ok(monitor.accept(type,b,7));
     });
     ok(!window.foreground(7)&&window.inbox.snapshot(7).size()==1&&window.inbox.snapshot(7).get(0).text.isEmpty());
     ok(!window.resume("stale",7)&&window.resume(token,8)&&window.foreground(8));
     ok(!window.resume(token,8));
     MirrorRelay.App selected=monitor.application(8);
     ok(window.foreground(9)&&selected!=null&&APP.equals(selected.source));
     MirrorRelay.Launch requestApp=monitor.take(selected,9);
     window.inbox.configure(false,false);
     ok(window.inbox.snapshot(9).isEmpty());
     System.out.println("PASS: background CAST app and redacted notification, return ticket accepted only once");
     cast.send(requestApp.first);
     ok(Arrays.equals(sdk.decode(data.read(),true),frame(62,concat(number(1,0),text(4,APP)))));
     byte[] heart=frame(0,new byte[0]);
     for(int n=1;n<=pulses;n++){
      ok(Arrays.equals(sdk.decode(data.read(),true),heart));
      data.send(sdk.encode(heart));
      ok(Arrays.equals(client.read(),heart));
      if(parent.idleExpired())throw new AssertionError("parent expired during authenticated CAST pulse "+n);
     }
     System.out.println("PASS: authenticated CAST pulses with quiet parent: "+pulses);
     byte[] close=LyraDesktopProtocol.destroyDesktop(107,2);
     cast.closeGracefully(close);
     window.close();
     ok(Arrays.equals(sdk.decode(data.read(),true),close));
     running.get(4,TimeUnit.SECONDS);
    }else{
     ticket.revoke();
     try{running.get(4,TimeUnit.SECONDS);throw new AssertionError("revocation was ignored");}
     catch(ExecutionException expected){ok(expected.getCause() instanceof IOException);}
    }
    LogicalMessage end=logicalMessage(control.read());
    ok(end.type==4&&end.localNetId==slot&&end.remoteNetId==40+slot);
   }catch(Exception e){if(running.isDone()&&ticket.live())running.get();throw e;}
  }finally{ticket.revoke();server.clear();}
 }
 static void checkCenter(ExecutorService pool,Port wire,LyraChannel parent,KeyPair phone,KeyPair pad)throws Exception{
  Endpoint sink=new Endpoint(false);
  InboundPair remote=peer(phone,pad);
  try(LyraChannel channel=new LyraChannel(CenterChannel.SERVICE,new byte[0],sink,
      new LyraAccountAuth(id(pad,phone)),ID,"Test")){
   Future<?> worker=pool.submit(()->{channel.runCenter(parent,()->true);return null;});
   try{
    accept(wire,remote,4,CenterChannel.SERVICE);
    byte[] proxy=receivedPayload(wire.read(),remote);
    ok(proxy[2]==5);
    wire.send(userPayload(remote,4,channelFrame(6,concat(number(1,1),number(2,6),number(3,0)))));
    ok(sink.open.await(2,TimeUnit.SECONDS));
    checkChild(pool,wire,parent,phone,pad,5,0);
    // Do not precede the query with an unsolicited snapshot.
    for(int command:new int[]{0,1,3,2}){
     byte[] request=CenterChannel.request(command,System.currentTimeMillis());
     channel.send(request);
     ok(Arrays.equals(receivedPayload(wire.read(),remote),proxyData(6,request)));
     byte[] answer=command==0?new byte[]{5,1,(byte)128,67,2,0,0,0,0,0,0}:
         new byte[]{6,1,(byte)command,(byte)(command==3?100:0)};
     wire.send(userPayload(remote,4,proxyData(1,answer)));
     ok(CenterChannel.response(command,sink.read())==(command==0?67:command==3?100:0));
    }
    channel.close();
    worker.get(2,TimeUnit.SECONDS);
    LogicalMessage end=logicalMessage(wire.read());
    ok(end.type==4&&end.localNetId==4&&end.remoteNetId==44);
   }catch(Exception ex){if(worker.isDone())worker.get();throw ex;}
  }finally{remote.clear();}
  System.out.println("PASS: outgoing shared_channel on authenticated KCP loopback, battery, ring, status and stop");
 }
 static void checkProfileLan(ExecutorService pool,Port wire,LyraChannel parent,KeyPair phone,KeyPair pad)throws Exception{
  Endpoint sink=new Endpoint(false);
  InboundPair remote=peer(phone,pad);
  java.util.concurrent.atomic.AtomicBoolean live=new java.util.concurrent.atomic.AtomicBoolean(true);
  byte[][] quick=new byte[1][];
  try(Port data=new Port();SdkFileLane sdk=new SdkFileLane();
      LyraChannel channel=new LyraChannel(CenterChannel.SERVICE,channelUserInfo("local.test","01"),sink,
         new LyraAccountAuth(id(pad,phone)),ID,"Test")){
   Future<?> worker=pool.submit(()->{channel.runCenter(parent,live::get,true);return null;});
   try{
    int full=accept(wire,remote,6,CenterChannel.SERVICE,quick);
    ok(sink.open.getCount()==1);
    byte[] port=sdk.acceptRequest(quick[0],full,data.socket.getLocalPort());
    wire.send(sdkReply(remote,6,port));
    data.send(sdk.acceptAssociation(data.read()));
    ok(sink.open.await(4,TimeUnit.SECONDS));
    byte[] battery={5,1,(byte)128,60,2,0,0,0,0,0,0};
    byte[] query=CenterChannel.request(CenterChannel.POWER,0);
    channel.send(battery);channel.send(query);
    ok(Arrays.equals(sdk.decode(data.read()),battery));
    ok(Arrays.equals(sdk.decode(data.read()),query));
    data.send(sdk.encode(battery));
    ok(Arrays.equals(sink.read(),battery));
    live.set(false);
    try{worker.get(2,TimeUnit.SECONDS);throw new AssertionError("revoked profile active");}
    catch(ExecutionException revoked){ok(revoked.getCause() instanceof IOException);}
    LogicalMessage end=logicalMessage(wire.read());
    ok(end.type==4&&end.localNetId==6&&end.remoteNetId==46);
   }catch(Exception e){if(worker.isDone()&&live.get())worker.get();throw e;}
  }finally{remote.clear();}
  System.out.println("PASS: outgoing profile QuickConnect token, LAN association, ordered power exchange and revoke");
 }
 static void checkProfileRefusal(ExecutorService pool,Port wire,LyraChannel parent,KeyPair phone,KeyPair pad)throws Exception{
  for(int slot=7;slot<=8;slot++){
   Endpoint sink=new Endpoint(false);
   InboundPair remote=peer(phone,pad);
   boolean quick=slot==7;
   long status=quick?10001L:0x100000000L;
   try(LyraChannel channel=new LyraChannel(CenterChannel.SERVICE,channelUserInfo("local.test","01"),sink,
          new LyraAccountAuth(id(pad,phone)),ID,"Test")){
    Future<?> task=pool.submit(()->{channel.runCenter(parent,()->true,quick);return null;});
    respond(wire,remote,slot,CenterChannel.SERVICE,quick?new byte[1][]:null,status);
    try{task.get(3,TimeUnit.SECONDS);throw new AssertionError("denial ignored");}
    catch(ExecutionException e){
     ok(e.getCause() instanceof LyraChannel.ProfileDeclinedException);
     ok(((LyraChannel.ProfileDeclinedException)e.getCause()).status==(quick?10001:Integer.MIN_VALUE));
    }
    ok(sink.open.getCount()==1&&sink.queue.isEmpty());
    LogicalMessage end=logicalMessage(wire.read());
    ok(end.type==4&&end.localNetId==slot&&end.remoteNetId==40+slot);
   }finally{remote.clear();}
  }
  System.out.println("PASS: profile refusal on SDK and proxy, no payload or implicit retry, no overflow to success");
 }
 private static void checkReciprocalPower(ExecutorService pool,Port wire,LyraChannel parent,
     Endpoint network,KeyPair phone,KeyPair pad)throws Exception{
  CenterChannelCheck host=new CenterChannelCheck();
  host.allowed=true;
  network.profile=new CenterChannel(host);
  try{
   parent.refreshPhonePower(new byte[0],id(pad,phone),ID,"Test",()->true);
   throw new AssertionError("non-phone manual child");
  }catch(IOException expected){}
  host.phone=true;
  byte[] ask=CenterChannel.request(CenterChannel.POWER,0);
  byte[] power={5,1,(byte)128,67,2,0,0,0,0,0,0};
  byte[] local=power.clone();local[3]=73;
  for(int slot=9;slot<=11;slot++){
   InboundPair remote=peer(phone,pad);
   try{
    Future<byte[]> result=pool.submit(()->parent.refreshPhonePower(new byte[0],id(pad,phone),ID,"Test",()->true));
    accept(wire,remote,slot,CenterChannel.SERVICE);
    ok(receivedPayload(wire.read(),remote)[2]==5);
    wire.send(userPayload(remote,slot,channelFrame(6,concat(number(1,1),number(2,6),number(3,0)))));
    ok(Arrays.equals(receivedPayload(wire.read(),remote),proxyData(6,ask)));
    // Even with a separate ring grant this one-button read must never ring.
    wire.send(userPayload(remote,slot,proxyData(1,CenterChannel.request(1,System.currentTimeMillis()))));
    byte[] invalid=power.clone();invalid[3]=101;
    wire.send(userPayload(remote,slot,proxyData(1,invalid)));
    if(slot==9){
     wire.send(userPayload(remote,slot,proxyData(1,ask)));
     ok(Arrays.equals(receivedPayload(wire.read(),remote),proxyData(6,local)));
    }
    wire.send(userPayload(remote,slot,proxyData(1,power)));
    if(slot!=9)ok(Arrays.equals(receivedPayload(wire.read(),remote),proxyData(6,local)));
    if(slot==10){
     // Reverse query arrives AFTER the phone supplied its own power.
     wire.send(userPayload(remote,slot,proxyData(1,ask)));
     ok(Arrays.equals(receivedPayload(wire.read(),remote),proxyData(6,local)));
    }
    if(slot==11)wire.send(userPayload(remote,slot,channelFrame(7,new byte[0])));
    ok(Arrays.equals(power,result.get(3,TimeUnit.SECONDS)));
    LogicalMessage end=logicalMessage(wire.read());
    ok(end.type==4&&end.localNetId==slot&&end.remoteNetId==40+slot);
    ok(host.count==0&&host.seen==67&&host.readings==slot-8);
   }finally{remote.clear();}
  }
  network.profile=null;
  System.out.println("PASS: manual phone power before/after reciprocal query, early peer close, no locate, no stale lane");
 }
 private static void lateBatteryProxy(ExecutorService pool,Port wire,LyraChannel parent,KeyPair phone,KeyPair pad)throws Exception{
  Endpoint client=new Endpoint(false);
  CenterChannelCheck host=new CenterChannelCheck();
  host.phone=host.allowed=true;
  client.profile=new CenterChannel(host);
  CenterChannel.Exchange lane=client.profile.exchange();
  InboundPair remote=peer(phone,pad);
  int slot=14;
  try(LyraChannel channel=new LyraChannel(CenterChannel.SERVICE,channelUserInfo("local.test","01"),client,
       new LyraAccountAuth(id(pad,phone)),ID,"Test")){
   Future<?> worker=pool.submit(()->{channel.runCenter(parent,()->true);return null;});
   accept(wire,remote,slot,CenterChannel.SERVICE);
   ok(receivedPayload(wire.read(),remote)[2]==5);
   wire.send(userPayload(remote,slot,channelFrame(6,concat(number(1,1),number(2,6),number(3,0)))));
   ok(client.open.await(3,TimeUnit.SECONDS)&&lane.welcomePhone(0));
   wire.send(userPayload(remote,slot,proxyData(1,new byte[]{2,0,-128})));
   channel.send(lane.receive(client.read(),11500,0));
   ok(Arrays.equals(receivedPayload(wire.read(),remote),proxyData(6,new byte[]{5,1,-128,73,2,0,0,0,0,0,0})));
   host.plug=0;
   ok(lane.visitSeconds(12000)==0&&lane.finishingPower(12000)&&lane.tick(12000)==null);
   ok(lane.visitRequest(CenterChannel.STATUS,12001,0)==null&&lane.finishingPower(14499));
   channel.send(lane.tick(14500));
   ok(Arrays.equals(receivedPayload(wire.read(),remote),proxyData(6,new byte[]{5,1,-128,73,0,0,0,0,0,0,0})));
   ok(!lane.finishingPower(14501)&&host.count==0);
   channel.close();worker.get(3,TimeUnit.SECONDS);
   ok(logicalMessage(wire.read()).type==4);
  }finally{remote.clear();}
  System.out.println("PASS: authenticated late battery-only proxy, plugged -> unplugged, one child and release");
 }
 static void phoneFindCard(ExecutorService pool,Port wire,LyraChannel parent,KeyPair phone,KeyPair pad,boolean auto)throws Exception{
  Endpoint client=new Endpoint(false);
  CenterChannelCheck host=new CenterChannelCheck();
  host.phone=host.allowed=true;
  client.profile=new CenterChannel(host);
  CenterChannel.Exchange lane=client.profile.exchange();
  InboundPair remote=peer(phone,pad);
  int slot=auto?13:12;
  try(LyraChannel channel=new LyraChannel(CenterChannel.SERVICE,channelUserInfo("local.test","01"),client,
       new LyraAccountAuth(id(pad,phone)),ID,"Test")){
   Future<?> worker=pool.submit(()->{channel.runCenter(parent,()->true);return null;});
   accept(wire,remote,slot,CenterChannel.SERVICE);
   ok(receivedPayload(wire.read(),remote)[2]==5);
   wire.send(userPayload(remote,slot,channelFrame(6,concat(number(1,1),number(2,6),number(3,0)))));
   ok(client.open.await(3,TimeUnit.SECONDS));
   long wall=System.currentTimeMillis();
   if(auto){
    ok(lane.welcomePhone(100)&&lane.tick(101)==null);
    wire.send(userPayload(remote,slot,proxyData(1,new byte[]{2,0,-128})));
    channel.send(lane.receive(client.read(),200,wall));
    ok(Arrays.equals(receivedPayload(wire.read(),remote),proxyData(6,new byte[]{5,1,-128,73,2,0,0,0,0,0,0})));
    ok(lane.tick(2000)==null&&lane.awaitingCard(2000));
   }else{
   channel.send(lane.tick(100));
   ok(Arrays.equals(receivedPayload(wire.read(),remote),proxyData(6,new byte[]{2,0,-128})));
   wire.send(userPayload(remote,slot,proxyData(1,new byte[]{5,1,-128,62,0,0,0,0,0,0,0})));
   ok(lane.receive(client.read(),300,wall)==null&&lane.offerLocate(300));
   channel.send(lane.tick(301));
   ok(Arrays.equals(receivedPayload(wire.read(),remote),proxyData(6,new byte[]{5,1,-128,73,2,0,0,0,0,0,0})));
   ok(lane.awaitingCard(31000));
   }
   byte[][] requests={{3,0,3},concat(new byte[]{3,0,1},("Phone//"+wall).getBytes(StandardCharsets.UTF_8)),
       {3,0,3},CenterChannel.request(2,wall+1)};
   byte[][] replies={{6,1,3,101},{6,1,1,0},{6,1,3,100},{6,1,2,0}};
   for(int i=0;i<4;i++){
    long now=(auto?3000:32000)+i*3500;
    wire.send(userPayload(remote,slot,proxyData(1,requests[i])));
    channel.send(lane.receive(client.read(),now,wall));
    ok(Arrays.equals(receivedPayload(wire.read(),remote),proxyData(6,replies[i])));
    if(i==1||i==3){
     channel.send(lane.tick(now+1));
     ok(Arrays.equals(receivedPayload(wire.read(),remote),proxyData(6,new byte[]{6,1,4,(byte)(i==1?100:101)})));
    }
   }
   ok(!host.playing&&host.count==2&&!lane.holdingLocate(44000)&&!lane.awaitingCard(44000));
   if(auto)ok(!lane.awaitingCard(90100));
   channel.close();worker.get(3,TimeUnit.SECONDS);
   ok(logicalMessage(wire.read()).type==4);
  }finally{remote.clear();}
  System.out.println("PASS: authenticated proxy loopback phone card "+(auto?"automatic silent":"after power")+", idle/start/notify/status/stop/notify and release");
 }
 static byte[] slice(byte[] body,int index,int count){
  return channelFrame(1,ByteBuffer.allocate(12+body.length).putInt(1).putShort((short)0x8238)
      .putShort((short)(body.length+8)).putShort((short)index).putShort((short)count).put(body).array());
 }
 private static void rejectPart(ProxyParts parts,byte[] frame,boolean verified,long now)throws Exception{
  try{parts.accept(frame,verified,now);throw new AssertionError("invalid fragment delivered");}
  catch(IOException expected){}
 }
 private static void proxyLimits()throws Exception{
  ProxyParts parts=new ProxyParts();
  byte[] one={13},first=slice(one,0,2),last=slice(one,1,2);
  for(byte[] bad:new byte[][]{last,slice(one,0,0),slice(one,0,129),slice(new byte[0],0,2),
                              slice(one,2,2),Arrays.copyOf(first,28),new byte[7]}){
   rejectPart(parts,bad,true,1);
  }
  rejectPart(parts,first,false,1);
  for(int i:new int[]{0,2,3,5,19,20,21,23,25,27}){
   ok(parts.accept(first,true,5)==null);
   byte[] bad=last.clone();bad[i]^=1;
   rejectPart(parts,bad,true,6);
   rejectPart(parts,last,true,7);
  }
  ok(parts.accept(first,true,1)==null);
  rejectPart(parts,proxyData(1,one),true,2);
  ok(parts.accept(first,true,2)==null);
  rejectPart(parts,last,false,3);
  ok(parts.accept(first,true,3)==null);
  parts.clear();rejectPart(parts,last,true,4);
  ok(parts.accept(first,true,5)==null);
  rejectPart(parts,last,true,10005);
  byte[] a=first.clone(),b=last.clone();a[21]=b[21]=0x78;
  ok(parts.accept(a,true,7)==null);
  rejectPart(parts,last,true,8);
  ok(parts.accept(a,true,9)==null&&Arrays.equals(parts.accept(b,true,10008),new byte[]{13,13}));
  for(int i=0;i<17;i++)ok(parts.accept(slice(new byte[60000],i,18),true,i)==null);
  rejectPart(parts,slice(new byte[60000],17,18),true,18);
  for(int i=0;i<128;i++){
   byte[] result=parts.accept(slice(new byte[8192],i,128),true,i);
   ok(i==127?result!=null&&result.length==1048576:result==null);
  }
  ok(Arrays.equals(parts.accept(proxyData(1,one),false,0),one));
  System.out.println("PASS: proxy RTM limits, expiry, revoke, invalid sequence, child reset, 128 parts and 1 MiB");
 }
 private static byte[] replyPart(int serial,byte[] payload,int more){
  return LyraExpress.choice(2,LyraExpress.integer(0,serial),LyraExpress.node(5,1,payload),
     LyraExpress.node(1,2,new byte[]{(byte)more}));
 }
 private static void splitReceipts()throws Exception{
  for(int request:new int[]{1,7}){
   byte[] tag=number(1,request+1);
   byte[] valid=bytes(2,number(1,request==1?1:2));
   byte[] suffix=bytes(2,request==1?concat(number(1,1),number(3,1)):number(1,1));
   byte[] head=replyPart(4,tag,1);
   for(byte[] invalid:new byte[][]{LyraExpress.business(4,suffix),LyraExpress.business(5,valid),
       replyPart(4,valid,2),LyraExpress.choice(4,LyraExpress.integer(1,1),LyraExpress.integer(2,1))}){
    LyraExpress.PcReplies r=new LyraExpress.PcReplies();
    try{r.accept(LyraExpress.parse(head));throw new AssertionError("unsolicited head");}catch(IOException expected){}
    r.sent(1);
    if(request==7){
     ok(r.accept(LyraExpress.parse(LyraExpress.business(0,number(1,2))))==2);
     r.sent(7);
    }
    ok(r.accept(LyraExpress.parse(head))==LyraExpress.PcReplies.MORE);
    try{r.sent(7);throw new AssertionError("consumed partial receipt");}catch(IOException expected){}
    try{r.accept(LyraExpress.parse(invalid));throw new AssertionError("invalid reply accepted");}catch(IOException expected){}
   }
   byte[] good=concat(tag,valid);
   for(int cut=1;cut<good.length;cut++){
    LyraExpress.PcReplies r=new LyraExpress.PcReplies();
    r.sent(1);
    if(request==7){
     ok(r.accept(LyraExpress.parse(LyraExpress.business(0,number(1,2))))==2);
     r.sent(7);
    }
    ok(r.accept(LyraExpress.parse(replyPart(0,Arrays.copyOf(good,cut),1)))==LyraExpress.PcReplies.MORE);
    ok(r.accept(LyraExpress.parse(LyraExpress.business(0,Arrays.copyOfRange(good,cut,good.length))))==request+1);
   }
  }
  System.out.println("PASS: split Express receipts, both tags, every cut, denial, wrong ID, serial, flag and interruption");
 }
 // Bridge the production sender to the production inbox. Only the peer
 // signalling, file sources and destination provider are synthetic.
 private static final class BatchGate implements ExpressInbox.Gate,PendingBatch.Store<String>{
  final Map<String,ByteArrayOutputStream> rows=new LinkedHashMap<>();
  final String mode;
  final boolean refuse;
  volatile ExpressInbox.Stage lastStage;
  int probes,insertions;
  volatile List<TransferProof> received;
  volatile boolean committed;
  final CountDownLatch hasPrefix=new CountDownLatch(1);
  final AtomicInteger finalCalls=new AtomicInteger();
  volatile boolean finalSaved;
  long prefix,discardedBytes;
  BatchGate(String mode){
   this.mode=mode;
   refuse=mode.equals("decline")||mode.equals("space-low")||mode.equals("no-volume");
  }
  public void stage(ExpressInbox.Stage stage){lastStage=stage;}
  public boolean active(){return true;}
  public void status(String status){}
  public boolean approve(ExpressInbox transfer,String peer,List<ExpressInbox.Entry> entries,long bytes){
   ok(entries.size()==2&&bytes==700013);return !mode.equals("decline");
  }
  public void progress(ExpressInbox transfer,long position,long bytes){
   if(position>0&&position<bytes){prefix=position;hasPrefix.countDown();}
  }
  public void finished(ExpressInbox transfer,String status,boolean saved){
   finalSaved=saved;finalCalls.incrementAndGet();
  }
  public void published(ExpressInbox transfer,List<TransferProof> proofs){ok(committed);received=proofs;}
  public PendingBatch.Store<String> storage(ExpressInbox transfer){return this;}
  public void checkGrant(){}
  public long available(){
   probes++;
   if(mode.equals("no-volume"))return -1;
   if(mode.equals("space-low"))return (16L<<20)+700012;
   return 64L<<20;
  }
  public String insert(String name){insertions++;ok(rows.put(name,new ByteArrayOutputStream())==null);return name;}
  public OutputStream write(String name){return rows.get(name);}
  public InputStream read(String name){ok(!committed);return new ByteArrayInputStream(rows.get(name).toByteArray());}
  public void publish(List<String> order){
   ok(order.equals(Arrays.asList("sample.bin","empty.bin")));committed=true;
  }
  public void discard(String name){ok(!committed);discardedBytes+=rows.remove(name).size();}
 }
 private static byte[] nextEvent(ExpressInbox inbox,Future<?> sending)throws Exception{
  long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
  while(System.nanoTime()<end){
   byte[] event=inbox.poll();
   if(event!=null)return event;
   if(sending.isDone())sending.get();
   Thread.sleep(2);
  }
  throw new AssertionError("inbox event timeout");
 }
 private static void fromSender(Port wire,InboundPair peer,ExpressInbox inbox,int branch)throws Exception{
  byte[] payload=receivedPayload(wire.read(),peer);
  byte[] event=new ProxyParts().accept(payload,true,0);
  ok(Arrays.equals(proxyData(6,event),payload)&&LyraExpress.parse(event).branch==branch);
  inbox.put(event);
 }
 private static void relayReceipt(Port wire,InboundPair remote,byte[] raw,Future<?> sending,int kind)throws Exception{
  LyraExpress.Frame frame=LyraExpress.parse(raw);
  int serial=LyraExpress.intField(frame,0);
  byte[] data=frame.fields.get(1);
  ok(frame.branch==2&&data.length>2&&data[0]==8&&data[1]==kind);
  byte[] prefix=replyPart(serial,Arrays.copyOf(data,2),1);
  wire.send(userPayload(remote,1,proxyData(1,prefix)));
  Thread.sleep(40);
  ok(!sending.isDone());
  byte[] tail=LyraExpress.business(serial,Arrays.copyOfRange(data,2,data.length));
  wire.send(userPayload(remote,1,slice(Arrays.copyOf(tail,7),0,2)));
  wire.send(userPayload(remote,1,slice(Arrays.copyOfRange(tail,7,tail.length),1,2)));
 }
 private static void senderBatch(ExecutorService pool,KeyPair phone,KeyPair pad,int type,String mode)throws Exception{
  String service=type==4?"pcmanager:miLyraShareTransfer":"com.miui.mishare.connectivity:miLyraShareTransfer";
  InboundPair remote=peer(phone,pad);
  BatchGate gate=new BatchGate(mode);
  byte[][] content={new byte[700013],new byte[0]};
  new Random(402).nextBytes(content[0]);
  AtomicInteger opens=new AtomicInteger(),streams=new AtomicInteger();
  AtomicBoolean live=new AtomicBoolean(true);
  boolean midStop=mode.equals("stop-mid-file");
  boolean deferred=mode.startsWith("close-");
  boolean abort=deferred&&!mode.equals("close-slow");
  CountDownLatch closing=new CountDownLatch(1),release=new CountDownLatch(1),left=new CountDownLatch(1);
  List<FileTransfer.Source> batch=new ArrayList<>();
  for(int i=0;i<content.length;i++){
   byte[] bytes=content[i];
   batch.add(new FileTransfer.Source(i==0?"sample.bin":"empty.bin",null,bytes.length,()->{
    opens.incrementAndGet();
    // Let one actual authenticated block reach the receiver. Hold the next
    // provider read so cancellation is independent of loopback throughput.
    if(midStop&&bytes.length>0)return new FilterInputStream(new ByteArrayInputStream(bytes)){
     boolean first=true;
     @Override public int read(byte[] data,int off,int count)throws IOException{
      if(first){first=false;return super.read(data,off,Math.min(count,131072));}
      closing.countDown();
      try{
       if(!release.await(8,TimeUnit.SECONDS))throw new IOException("mid-file stop timeout");
      }catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
      return super.read(data,off,count);
     }
     @Override public void close()throws IOException{try{super.close();}finally{left.countDown();}}
    };
    if(!deferred||bytes.length==0)return new ByteArrayInputStream(bytes);
    return new ByteArrayInputStream(bytes){
     public void close()throws IOException{
      closing.countDown();
      try{
       if(!release.await(24,TimeUnit.SECONDS))throw new IOException("fixture timeout");
       if(mode.equals("close-fail"))throw new IOException("provider close");
      }catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
      finally{left.countDown();}
     }
    };
   }));
  }
  try(Port wire=new Port();LyraSender sender=new LyraSender("local.test","Test","01",s->{});
      ExpressInbox inbox=new ExpressInbox(gate,wire.loop,wire.loop,"Test",new AtomicReference<>())){
   int port=wire.socket.getLocalPort();
   LanDiscovery.Target target=new LanDiscovery.Target(LyraAdvertisement.parse(
     new byte[]{0,0,(byte)type,1,2,3,4,10,3,1,(byte)(port>>>8),(byte)port}),wire.loop);
   sender.requireSession(live::get);
   sender.onStreamConfirmed(n->{streams.set(n);if(mode.equals("revoke"))live.set(false);});
   Future<?> sending=pool.submit(()->{sender.sendVerified(target,batch,id(pad,phone));return null;});
   try{
    ok(wire.read()[0]==9);wire.send(wrap(number(2,2)));
    int full=accept(wire,remote,1,service);
    ok(Arrays.equals(receivedPayload(wire.read(),remote),proxyRequest(full)));
    wire.send(userPayload(remote,1,channelFrame(6,concat(number(1,1),number(2,6),number(3,0)))));
    wire.send(userPayload(remote,1,proxyData(1,inbox.start())));
    fromSender(wire,remote,inbox,2);
    ok(opens.get()==0);
    relayReceipt(wire,remote,nextEvent(inbox,sending),sending,2);
    if(!gate.refuse){
     for(int i=1;i<=2;i++){
      fromSender(wire,remote,inbox,3);
      byte[] ack=null;
      for(int branch=4;branch<=5;branch++){
       byte[] event=nextEvent(inbox,sending);
       ok(LyraExpress.parse(event).branch==branch);
       wire.send(userPayload(remote,1,proxyData(1,event)));
       if(branch==5)ack=event;
       if(midStop&&branch==4&&i==1){
        ok(closing.await(3,TimeUnit.SECONDS)&&gate.hasPrefix.await(3,TimeUnit.SECONDS));
        ok(!sending.isDone()&&gate.prefix>0&&gate.prefix<content[0].length);
        sender.close(); // same cancellation entry as TransferActivity.cleanup()
        ok(left.await(2,TimeUnit.SECONDS));
        try{sending.get(3,TimeUnit.SECONDS);throw new AssertionError("cancelled upload succeeded");}
        catch(ExecutionException stopped){ok(stopped.getCause() instanceof IOException);}
        try{sender.proofs();throw new AssertionError("cancel produced proof");}catch(IOException expected){}
        long stopBy=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        while(!inbox.done()&&System.nanoTime()<stopBy)Thread.sleep(2);
        // A data-stream EOF alone must roll back the partial download,
        // even before any control-channel disconnect is delivered.
        ok(inbox.done()&&inbox.poll()==null&&!gate.committed&&gate.received==null);
        ok(gate.insertions==1&&gate.discardedBytes==gate.prefix&&gate.rows.isEmpty());
        ok(opens.get()==1&&streams.get()==0&&sender.delivery()==LyraSender.Delivery.SENDING);
        inbox.transportClosed(false);inbox.transportClosed(false);
        ok(gate.finalCalls.get()==1&&!gate.finalSaved);
        return;
       }
      }
      if(i==1&&deferred){
       ok(closing.await(2,TimeUnit.SECONDS));
       long limit=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
       while(!sender.computerStep().equals("核对文件流回执")&&!sending.isDone()&&System.nanoTime()<limit)Thread.sleep(5);
       ok(sender.computerStep().equals("核对文件流回执"));
       if(mode.equals("close-slow"))Thread.sleep(2400);
       if(sending.isDone())sending.get();
       ok(opens.get()==1&&streams.get()==0&&!gate.committed);
       if(mode.equals("close-revoke")){
        live.set(false);
        ok(left.await(1500,TimeUnit.MILLISECONDS));
       }else if(mode.equals("close-duplicate")){
        wire.send(userPayload(remote,1,proxyData(1,ack)));
        ok(left.await(2,TimeUnit.SECONDS));
       }else if(mode.equals("close-timeout")){
        long start=System.nanoTime();
        ok(left.await(19,TimeUnit.SECONDS));
        ok(System.nanoTime()-start>=TimeUnit.SECONDS.toNanos(14));
       }else release.countDown();
      }
      if(mode.equals("revoke")||abort)break;
     }
     if(!mode.equals("revoke")&&!abort){
      fromSender(wire,remote,inbox,2);
      byte[] receipt=nextEvent(inbox,sending);
      ok(gate.committed&&gate.received.size()==2&&streams.get()==2&&!sending.isDone());
      ok(sender.delivery()==LyraSender.Delivery.AWAITING_RECEIPT);
      if(mode.equals("lost"))wire.send(userPayload(remote,1,channelFrame(7,new byte[0])));
      else relayReceipt(wire,remote,receipt,sending,8);
     }
    }
    if(!mode.equals("ok")&&!mode.equals("close-slow")){
     try{sending.get(4,TimeUnit.SECONDS);throw new AssertionError("false success");}
     catch(ExecutionException e){
      ok(e.getCause() instanceof IOException);
      if(mode.equals("close-timeout"))ok(e.getCause() instanceof SocketTimeoutException);
     }
     try{sender.proofs();throw new AssertionError("unconfirmed proof");}catch(IOException expected){}
     ok(opens.get()==(gate.refuse?0:mode.equals("revoke")||abort?1:2));
     if(gate.refuse){
      long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(1);
      while(!inbox.done()&&System.nanoTime()<until)Thread.sleep(2);
      ok(inbox.done()&&inbox.poll()==null&&gate.received==null&&gate.rows.isEmpty());
      ok(gate.insertions==0&&streams.get()==0&&gate.probes==(mode.equals("decline")?0:1));
      ok(gate.lastStage==(mode.equals("no-volume")?ExpressInbox.Stage.STORAGE_UNAVAILABLE:
        mode.equals("space-low")?ExpressInbox.Stage.SPACE_LOW:null));
     }
     if(abort)ok(streams.get()==0&&left.await(1,TimeUnit.SECONDS));
     ok(gate.committed==mode.equals("lost"));
     ok(sender.delivery()==(gate.refuse?LyraSender.Delivery.DECLINED:
        mode.equals("lost")?LyraSender.Delivery.AWAITING_RECEIPT:LyraSender.Delivery.SENDING));
    }else{
     sending.get(4,TimeUnit.SECONDS);
     List<TransferProof> sent=sender.proofs();
     ok(sender.delivery()==LyraSender.Delivery.CONFIRMED);
     ok(sent.size()==2&&opens.get()==2);
     for(int i=0;i<2;i++){
      TransferProof a=sent.get(i),b=gate.received.get(i);
      ok(a.sha256.equals(b.sha256)&&a.size==content[i].length&&b.size==a.size&&a.name.equals(b.name));
      ok(Arrays.equals(gate.rows.get(b.name).toByteArray(),content[i]));
     }
    }
   }catch(Exception e){
    if(sending.isDone()&&e instanceof SocketTimeoutException)sending.get();
    throw e;
   }finally{release.countDown();sender.close();sending.cancel(true);}
  }finally{remote.clear();}
 }
 private static void fileProxy(ExecutorService pool,KeyPair phone,KeyPair pad)throws Exception{
  for(int type:new int[]{1,2,4})
   for(String reason:new String[]{"space-low","no-volume"})senderBatch(pool,phone,pad,type,reason);
  System.out.println("PASS: phone tablet PC storage denial, single reply, no file opened or inserted");
  senderBatch(pool,phone,pad,1,"close-slow");
  senderBatch(pool,phone,pad,2,"close-fail");
  senderBatch(pool,phone,pad,4,"close-revoke");
  senderBatch(pool,phone,pad,1,"close-duplicate");
  senderBatch(pool,phone,pad,4,"close-timeout");
  System.out.println("PASS: file provider after ACK, slow close, late failure, revocation, duplicate and 15s timeout");
  for(int type:new int[]{1,2,4})senderBatch(pool,phone,pad,type,"ok");
  for(String mode:new String[]{"decline","revoke","lost"})senderBatch(pool,phone,pad,4,mode);
  System.out.println("PASS: full sender and inbox, phone tablet PC, SHA-256, empty, split denial, revocation and lost receipt");
  proxyLimits();
  splitReceipts();
  for(String name:new String[]{"com.miui.mishare.connectivity:miLyraShareTransfer","pcmanager:miLyraShareTransfer"}){
   Endpoint sink=new Endpoint(false);
   InboundPair remote=peer(phone,pad);
   try(Port wire=new Port();LyraChannel link=new LyraChannel(name,channelUserInfo("local.test","01"),sink,
        new LyraAccountAuth(id(pad,phone)),ID,"Test")){
    Future<?> task=pool.submit(()->{link.run(wire.loop,wire.socket.getLocalPort());return null;});
    try{
     ok(wire.read()[0]==9);
     wire.send(wrap(number(2,2)));
     int full=accept(wire,remote,1,name);
     ok(Arrays.equals(receivedPayload(wire.read(),remote),proxyRequest(full)));
     wire.send(userPayload(remote,1,channelFrame(6,concat(number(1,1),number(2,6),number(3,0)))));
     ok(sink.open.await(3,TimeUnit.SECONDS));
     LyraExpress.PcReplies replies=new LyraExpress.PcReplies();
     for(int request:new int[]{1,7}){
      replies.sent(request);
      byte[] body=concat(number(1,request==1?1:2),bytes(6,new byte[4100]));
      byte[] prefix=replyPart(1,number(1,request+1),1);
      wire.send(userPayload(remote,1,proxyData(1,prefix)));
      ok(replies.accept(LyraExpress.parse(sink.read()))==LyraExpress.PcReplies.MORE);
      byte[] event=LyraExpress.business(1,bytes(2,body));
      wire.send(userPayload(remote,1,slice(Arrays.copyOf(event,7),0,3)));
      ok(sink.queue.poll(90,TimeUnit.MILLISECONDS)==null);
      if(task.isDone())task.get();
      wire.send(userPayload(remote,1,slice(Arrays.copyOfRange(event,7,2091),1,3)));
      wire.send(userPayload(remote,1,slice(Arrays.copyOfRange(event,2091,event.length),2,3)));
      byte[] message=sink.read();
      ok(Arrays.equals(event,message)&&sink.queue.isEmpty());
      ok(replies.accept(LyraExpress.parse(message))==request+1);
     }
     wire.send(userPayload(remote,1,proxyData(1,new byte[]{1,2,3})));
     ok(Arrays.equals(sink.read(),new byte[]{1,2,3})&&sink.queue.isEmpty());
    }finally{link.close();task.get(4,TimeUnit.SECONDS);}
   }finally{remote.clear();}
  }
  System.out.println("PASS: authenticated file proxy RTM, handheld and PC, three parts over segmented KCP, two replies and reset");
 }
 public static void main(String[] args)throws Exception{
  KeyPair phone=AccountPairSmoke.key(),pad=AccountPairSmoke.key();
  InboundPair server=peer(phone,pad);
  Endpoint network=new Endpoint(false);
  ExecutorService pool=Executors.newFixedThreadPool(3);
  try(Port control=new Port();LyraChannel parent=new LyraChannel(NET,new byte[0],network,new LyraAccountAuth(id(pad,phone)),ID,"Test")){
   for(int type:new int[]{1,2,4})senderBatch(pool,phone,pad,type,"stop-mid-file");
   System.out.println("PASS: phone tablet PC mid-file stop, partial rollback before control close, single cleanup, no proof or next file");
   if(args.length==1&&"--stop-only".equals(args[0]))return;
   fileProxy(pool,phone,pad);
   if(args.length==1&&"--proxy-only".equals(args[0]))return;
   Future<?> worker=pool.submit(()->{parent.run(control.loop,control.socket.getLocalPort());return null;});
   try{
    ok(control.read()[0]==9);
    control.send(wrap(number(2,2)));
    accept(control,server,1,NET);
    ok(network.open.await(4,TimeUnit.SECONDS)&&parent.lanEndpoint()==null);
    for(int slot=2;slot<=3;slot++){
     checkChild(pool,control,parent,phone,pad,slot,args.length==1&&"--long".equals(args[0])?22:1);
     byte[] marker={(byte)slot};
     control.send(sdkReply(server,1,marker));
     ok(Arrays.equals(network.read(),marker));
    }
    checkCenter(pool,control,parent,phone,pad);
    checkProfileLan(pool,control,parent,phone,pad);
    checkProfileRefusal(pool,control,parent,phone,pad);
    checkReciprocalPower(pool,control,parent,network,phone,pad);
    phoneFindCard(pool,control,parent,phone,pad,false);
    phoneFindCard(pool,control,parent,phone,pad,true);
    lateBatteryProxy(pool,control,parent,phone,pad);
    control.send(sdkReply(server,1,new byte[]{7}));
    ok(Arrays.equals(network.read(),new byte[]{7}));
    parent.closeGracefully(null);
    worker.get(4,TimeUnit.SECONDS);
   }catch(Exception e){if(worker.isDone())worker.get();throw e;}
  }finally{
   server.clear();pool.shutdownNow();ok(pool.awaitTermination(5,TimeUnit.SECONDS));
  }
  System.out.println("PASS: CAST UDP loopback, shared Networking, two certified children, fragmented 22, 62, heartbeat, close, revocation, parent continuity");
 }
}
