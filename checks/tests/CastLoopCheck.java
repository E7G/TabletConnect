// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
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
  byte[] read()throws Exception{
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
 public static void main(String[] args)throws Exception{
  KeyPair phone=AccountPairSmoke.key(),pad=AccountPairSmoke.key();
  InboundPair server=peer(phone,pad);
  Endpoint network=new Endpoint(false);
  ExecutorService pool=Executors.newFixedThreadPool(3);
  try(Port control=new Port();LyraChannel parent=new LyraChannel(NET,new byte[0],network,new LyraAccountAuth(id(pad,phone)),ID,"Test")){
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
