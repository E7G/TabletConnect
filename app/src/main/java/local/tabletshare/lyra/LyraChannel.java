// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.*;
import java.net.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;

/** A bounded LAN control channel. The phone decides whether to authorize the requested service. */
public final class LyraChannel implements AutoCloseable {
 public static final class PeerClosedException extends IOException {PeerClosedException(String message){super(message);}}
 public static final class ProfileDeclinedException extends IOException {
  public final int status;
  ProfileDeclinedException(int status){super("对方未接受设备状态请求");this.status=status;}
 }
 /** Exactly one foreground feature owns the incoming logical channel. */
 public interface Receiver {
  boolean active();
  void status(String message);
 }
 // One reader owns all KCP state. Wait for *any* of the sockets, never
 // sleep separately on the parent, the direct carrier and the SDK port.
 public interface InputWait extends AutoCloseable {
  boolean ready(DatagramSocket socket);
  boolean parentReady(DatagramSocket parent);
  void close();
 }
 private InputWait inputWait;
 void inputWait(InputWait current){
  if(inputWait!=null)inputWait.close();
  inputWait=current;
 }
 /** Keep distinct capabilities: a file offer can never grant a keyboard request. */
 public static final class Services implements Receiver {
  final ExpressInbox.Gate files;
  final SynergyProtocol.Invitation keys;
  public Services(ExpressInbox.Gate files,SynergyProtocol.Invitation keys){
   this.files=Objects.requireNonNull(files);
   this.keys=Objects.requireNonNull(keys);
  }
  Receiver select(String name){
   if(InboundShare.supports(files,name))return files;
   if(InboundShare.supports(keys,name))return keys;
   return null;
  }
  // A PC foreground UI belongs to exactly one link. Neither suppress an
  // unrelated tablet's verified inbox nor lend it the PC-specific grant.
  public Receiver forSession(LyraChannel parent,boolean pc,LyraChannel fileOwner,
        ExpressInbox.Gate fileGate,boolean waiting,ExpressInbox.Gate general,LyraChannel keyboardOwner) {
   if(parent==null)return null;
   if(pc && fileOwner==parent)return fileGate!=null && fileGate.active()?fileGate:null;
   if(pc && waiting)return general!=null && general.active()?general:null;
   boolean keyboard=pc && keys.active();
   if(pc && keyboardOwner==parent)return keyboard?keys:null;
   if(files.active())return keyboard?this:files;
   return keyboard?keys:null;
  }
  public boolean active(){return files.active()||keys.active();}
  public void status(String message){}
 }
 public interface Listener {
  void state(String message);
  void opened();
  void received(byte[] message) throws Exception;
  default void updateServices() throws Exception {}
  default void pollTransfer() throws Exception {}
  default boolean clipboardFiles(){return false;}
  default boolean relaySdk(){return false;}
  default boolean syncOverLan(){return false;}
  default int wifiCapabilities(){return 0;}
  // Advertising Wi-Fi hardware in a LAN hello is not a grant to migrate.
  default int directCapabilities(){return 0;}
  default int wlanChannel(InetAddress local){return 0;}
  default Receiver receiver(){return null;}
  default CenterChannel center(){return null;}
  default String peerLabel(){return "电脑";}
  default String packageLabel(){return "";}
 }
 private static final int CONV=0x12345678, WINDOW=128, MAX_FRAME=65535;
 private int localNetId=0x170002;
 private final String service;
 private boolean networking(){return "00150323".equals(service);}
 private final byte[] identity;
 private final Listener listener;
 private volatile DatagramSocket socket;
 private volatile boolean closed;
 private volatile boolean finishNetwork;
 public void requestDisconnect(){finishNetwork=true;}
 private volatile long lastInbound;
 public boolean idleExpired(){
  long primary=lastInbound;
  if(primary==0)return false;
  ClipboardControl shared=sdkSlot.get();
  if(shared!=null)primary=shared.activity(primary);
  InboundShare child=inbound;
  long time=now();
  return child==null?time-primary>60_000L:child.idleExpired(time,primary);
 }
 private boolean synced,ready,requested;private volatile boolean opened;
 private volatile long closeDeadline;
 private int remoteNetId,peerChannel;
 private final LyraProtocol.ProxyParts proxyParts=new LyraProtocol.ProxyParts();
 private Wire control,media;
 private SdkFileLane sdk;
 private long progressDeadline;
 private LyraAuth auth;
 private LyraAccountAuth accountAuth;
 private final java.util.concurrent.atomic.AtomicReference<ClipboardControl> sdkSlot=new java.util.concurrent.atomic.AtomicReference<>();
 private final java.util.concurrent.atomic.AtomicReference<ClipboardControl> centerSlot=new java.util.concurrent.atomic.AtomicReference<>();
 private LyraAccountAuth relayParent;
 private ClipboardControl child;
 private volatile int nextSlot=2;
 private InetAddress mediaLocal,mediaRemote;
 private volatile InboundShare inbound;
 private InboundShare[] centerIn;
 private boolean profileSdk,profileAccepted;
 private void profileNote(String stage){
  if(CenterChannel.SERVICE.equals(service))android.util.Log.i("TabletCenter",stage);
 }
 private long nextCenterPoll;
 private String installationId,deviceName;
 private final ByteArrayOutputStream frames=new ByteArrayOutputStream();
 private final ConcurrentLinkedQueue<byte[]> outgoing=new ConcurrentLinkedQueue<>();
 private static final class Pending {byte[] data;long last;int attempts;Pending(byte[] data){this.data=data;}}
 public LyraChannel(String service,byte[] identity,Listener listener){this.service=service;this.identity=identity.clone();this.listener=listener;}
 public LyraChannel(String service,byte[] identity,Listener listener,LyraAccountAuth accountAuth,String installationId,String deviceName){this(service,identity,listener);this.localNetId=(new java.security.SecureRandom().nextInt(0x3fffffff)+1)*2;this.accountAuth=Objects.requireNonNull(accountAuth);this.installationId=Objects.requireNonNull(installationId);this.deviceName=Objects.requireNonNull(deviceName);}
 private static long now(){return System.nanoTime()/1_000_000L;}
 private void check() throws IOException {if(closed||Thread.currentThread().isInterrupted())throw new InterruptedIOException("连接已停止");}
 private void state(String text){listener.state(text);progressDeadline=now()+20000;}
 public void run(InetAddress address,int port) throws Exception {
  check();DatagramSocket active=new DatagramSocket();socket=active;control=new Wire(active);
  try {
   check();active.connect(address,port);active.setSoTimeout(networking()?80:8);state(networking()?"正在连接互联服务":"连接手机互联服务");sendFrame(accountAuth==null?LyraProtocol.request():LyraProtocol.request(installationId,deviceName,localNetId,networking()&&listener.syncOverLan(),networking()?listener.wifiCapabilities():0,false));
   byte[] data=new byte[65507];DatagramPacket packet=new DatagramPacket(data,data.length);
   long relayBeat=now()+3000, nextPresence=0;
   while(!closed){
    check();long time=now();
    if(finishNetwork && closeDeadline==0 && networking()){
     if(!opened)break;
     sendFrame(LyraProtocol.closeFrame(time));closeDeadline=time+750;
    }
    if(closeDeadline!=0&&(time>=closeDeadline||(outgoing.isEmpty()&&control.pending.isEmpty()&&(media==null||media.pending.isEmpty()))))break;
    if(!opened&&time>progressDeadline)throw new SocketTimeoutException("手机未完成桌面服务协商");
    control.retry(time);
    pumpMedia(time,data,packet);
    if(opened && listener.relaySdk() && closeDeadline==0 && time>=relayBeat){
     send(LyraDesktopProtocol.frame(0,new byte[0]));
     relayBeat=time+3000;
    }
    if(opened && networking() && closeDeadline==0){
     if(inputWait==null||time>=nextPresence){
      listener.updateServices();nextPresence=time+60;
     }
     ClipboardControl slot=sdkSlot.get();
     if(slot!=null&&!slot.pump(this::sendFrame))sdkSlot.compareAndSet(slot,null);
     ClipboardControl profile=centerSlot.get();
     if(profile!=null&&!profile.pump(this::sendFrame))centerSlot.compareAndSet(profile,null);
     CenterChannel center=listener.center();
     if(centerIn==null&&center!=null&&accountAuth!=null){
      InboundShare[] children=new InboundShare[InboundShare.PROFILE_COUNT];
      for(int i=0;i<children.length;i++)
       children[i]=new InboundShare(this,accountAuth,localNetId,active.getLocalAddress(),address,listener.peerLabel(),
          listener.packageLabel(),this::sendFrame).centerOnly(i);
      centerIn=children;
     }
     // Don't put preference lookups or SDK polling on the 1 ms HID path.
     if(centerIn!=null&&time>=nextCenterPoll){
      for(InboundShare c: centerIn)c.poll(center,time*1000000L);
      nextCenterPoll=time+16;
     }
     if(inbound==null && listener.receiver()!=null && accountAuth!=null){
      inbound=new InboundShare(this,accountAuth,localNetId,active.getLocalAddress(),address,listener.peerLabel(),listener.packageLabel(),this::sendFrame);
     }
     if(inbound!=null||centerIn!=null){
      if(inbound!=null)inbound.poll(listener.receiver());
      int timeout=inputWait!=null?1:inbound!=null&&inbound.usingSocket()?8:80;
      if(timeout==80&&centerIn!=null){
       for(InboundShare c:centerIn)if(c.warmingProfile()){timeout=16;break;}
      }
      if(active.getSoTimeout()!=timeout)active.setSoTimeout(timeout);
     }
    }
    if(opened && ("pcmanager:synergy".equals(service)||"com.miui.mishare.connectivity:miLyraShareTransfer".equals(service)||"pcmanager:miLyraShareTransfer".equals(service)||"com.xiaomi.hyperConnect:miLyraShareTransfer".equals(service)||ClipboardFile.supported(service)))listener.pollTransfer();
    if(closed)break;
    if(opened){byte[] next;while((next=outgoing.poll())!=null){
     if(media!=null)media.sendFrame(sdk.encode(next));
     else sendFrame(LyraProtocol.userPayload(auth,remoteNetId,networking()?next:LyraProtocol.proxyData(peerChannel,next)));
    }}
    if(inputWait!=null&&!inputWait.parentReady(active))continue;
    packet.setLength(data.length);
    try{active.receive(packet);}catch(SocketTimeoutException timeout){continue;}catch(SocketException stopped){if(closed)break;throw stopped;}
    control.input(data,packet.getLength());lastInbound=now();
   }
  } finally {
   if(media!=null)media.socket.close();if(sdk!=null)sdk.close();if(inbound!=null)inbound.close();if(centerIn!=null)for(InboundShare c:centerIn)c.close();close();if(auth!=null)auth.clear();else if(accountAuth!=null)accountAuth.clear();}
 }
 public synchronized void send(byte[] message) throws IOException {
  check();if(!opened||closeDeadline!=0)throw new IOException("桌面通道尚未建立");
  if(message.length>60000||outgoing.size()>=128)throw new IOException("桌面控制队列已满");outgoing.add(message.clone());
 }
 /** Atomically enqueue key edges as distinct application packets. */
 public synchronized void sendPair(byte[] down,byte[] up)throws IOException{
  check();if(!opened||closeDeadline!=0)throw new IOException("桌面通道尚未建立");
  if(down.length>60000||up.length>60000||outgoing.size()>126)throw new IOException("桌面控制队列已满");
  outgoing.add(down.clone());outgoing.add(up.clone());
 }
 /** The channel thread drains the final message and its ACKs, with a bounded deadline. */
 public synchronized void closeGracefully(byte[] finalMessage){
  if(closed||closeDeadline!=0)return;
  if(!opened){close();return;}
  try{if(finalMessage!=null)send(finalMessage);closeDeadline=now()+1200;}catch(IOException e){close();}
 }
 private void pumpMedia(long time,byte[] data,DatagramPacket packet)throws Exception{
  if(media==null)return;
  media.retry(time);
  for(int i=0;i<32&&!closed;i++){
   packet.setLength(data.length);
   try{media.socket.receive(packet);}catch(SocketTimeoutException empty){break;}
   media.input(data,packet.getLength());
  }
 }
 private void sendFrame(byte[] payload)throws IOException{
  if(child!=null)child.send(payload);else control.sendFrame(payload);
 }
 private synchronized ClipboardControl attach(int full,java.util.function.BooleanSupplier grant,boolean center)throws IOException{
  if(!verifiedTransport()||finishNetwork||closeDeadline!=0||full==localNetId||nextSlot>127)
   throw new IOException("请重新连接设备");
  ClipboardControl slot=new ClipboardControl(nextSlot,full,grant);
  if(!(center?centerSlot:sdkSlot).compareAndSet(null,slot))throw new IOException("设备协同通道忙，请稍后重试");
  nextSlot++;
  return slot;
 }
 /** Reuse only the verified LAN transport. A new signed account handshake,
  * separate channel permissions and the peer's normal resource lock still apply. */
 public java.util.concurrent.CompletableFuture<byte[]> onExistingProfile(int method){
  if(!verifiedTransport()||finishNetwork)throw new IllegalStateException("设备已断开");
  CenterChannel gate=listener.center();
  return gate==null?null:gate.submit(method);
 }
 public boolean profileDrained(){
  return CenterChannel.SERVICE.equals(service)&&opened&&child!=null&&outgoing.isEmpty()&&!child.queued();
 }
 /** A manual phone refresh uses a short duplex child, not a one-shot
  * request that tears down the channel before the reciprocal query. */
 public byte[] refreshPhonePower(byte[] identity,LyraAccountAuth.Identity account,String discoveryId,
     String model,java.util.function.BooleanSupplier grant)throws Exception{
  CenterChannel gate=listener.center();
  if(gate==null||!gate.phonePower()||!gate.active()||!grant.getAsBoolean()||gate.hasInbound()||
     !verifiedTransport()||finishNetwork)throw new IOException("手机状态通道已变化");
  class Read implements Listener {
   final CenterChannel.Exchange exchange=gate.exchange();
   LyraChannel link;
   long deadline,release;
   byte[] sample;
   boolean queried;
   boolean valid(){
    return grant.getAsBoolean()&&listener.center()==gate&&gate.active()&&verifiedTransport()&&!finishNetwork;
   }
   public CenterChannel center(){return gate;}
   public void state(String unused){}
   public void opened(){deadline=now()+8000;}
   public void received(byte[] data)throws Exception{
    try{
     if(!queried||!valid())return;
     // This extra path only carries battery. Never dispatch remote
     // commands on a manual read, even if the peer has a locate grant.
     boolean reading=CenterChannel.response(CenterChannel.POWER,data)>=0;
     if(!reading&&!(data.length==3&&data[0]==2&&data[1]==0&&data[2]==(byte)128))return;
     long time=now();
     if(time>=deadline)return;
     byte[] reply=exchange.receive(data,time,System.currentTimeMillis());
     if(!valid())throw new IOException("设备状态共享已停止");
     if(reading){
      if(sample==null){
       release=time+750;
       link.profileNote("PHONE_MANUAL_RECEIVED");
      }
      sample=data.clone();
     }else if(reply!=null){
      link.send(reply);
      link.profileNote("PHONE_MANUAL_REPLIED");
     }
    }finally{Arrays.fill(data,(byte)0);}
   }
   public void pollTransfer()throws Exception{
    if(!valid())throw new IOException("手机状态连接已结束");
    long time=now();
    if(time>=deadline)throw new SocketTimeoutException("电量查询超时");
    if((sample!=null&&time>=release||gate.hasInbound())&&link.profileDrained()){
     link.close();return;
    }
    byte[] packet=exchange.tick(time);
    if(packet!=null){
     link.send(packet);
     if(packet[0]==2)queried=true;
     link.profileNote(packet[0]==2?"PHONE_MANUAL_QUERY":"PHONE_MANUAL_PUBLISHED");
    }
   }
  }
  Read read=new Read();
  try(LyraChannel link=new LyraChannel(CenterChannel.SERVICE,identity,read,new LyraAccountAuth(account),discoveryId,model)){
   read.link=link;
   try{link.runCenter(this,read::valid);}
   catch(PeerClosedException end){if(read.sample==null)throw end;}
   if(!read.valid()||read.sample==null)throw new IOException("未收到手机电量");
   return read.sample;
  }
 }
 public void runCenter(LyraChannel parent,java.util.function.BooleanSupplier grant)throws Exception{
  runCenter(parent,grant,false);
 }
 public void runCenter(LyraChannel parent,java.util.function.BooleanSupplier grant,boolean quick)throws Exception{
  if(parent==null||parent==this||accountAuth==null||listener.clipboardFiles()||listener.relaySdk()||
     !CenterChannel.SERVICE.equals(service)||child!=null||socket!=null)throw new IllegalArgumentException();
  try{
   relayParent=Objects.requireNonNull(parent.accountAuth);
   child=parent.attach(localNetId,grant,true);
   CenterChannel duplex=listener.center();
   profileSdk=quick;
   byte[] buffer=null;DatagramPacket packet=null;
   if(quick){
    mediaLocal=parent.socket.getLocalAddress();mediaRemote=parent.socket.getInetAddress();
    if(!ExpressInbox.allowedLink(mediaLocal,mediaRemote))throw new IOException("设备状态连接已变化");
    buffer=new byte[65507];packet=new DatagramPacket(buffer,buffer.length);
   }
   profileNote(quick?"PROFILE_LAN_OPEN":"PROFILE_PROXY_OPEN");
   boolean profileOpened=false;
   long expire=now()+12000;
   synced=true;
   sendFrame(LyraProtocol.logicalRequest(service,16,accountAuth.accountFeature(),localNetId));
   while(!closed){
    check();child.check();
    if(!parent.verifiedTransport()||parent.finishNetwork||parent.centerSlot.get()!=child)throw new IOException("原设备连接已结束");
    if(now()>=expire)throw new SocketTimeoutException("未收到设备响应");
    byte[] p=child.take(media!=null?20:opened&&duplex!=null?200:50);
    if(p!=null)handle(p);
    if(quick&&media!=null&&!closed){
     child.check();
     pumpMedia(now(),buffer,packet);
    }
    if(opened&&!closed){
     if(duplex!=null){
      if(!duplex.active())throw new IOException("设备状态共享已停止");
      if(quick){
       if(!profileOpened){expire=now()+150000;profileOpened=true;}
       expire=Math.max(expire,child.activity(0)+150000);
      }
      else if(p!=null)expire=now()+150000;
      listener.pollTransfer();
     }
     byte[] next;
     while((next=outgoing.poll())!=null){
      child.check();
      if(quick)media.sendFrame(sdk.encode(next));
      else sendFrame(LyraProtocol.userPayload(auth,remoteNetId,LyraProtocol.proxyData(peerChannel,next)));
     }
    }
   }
  }finally{
   if(child!=null)child.finish();
   if(media!=null)media.socket.close();
   if(sdk!=null)sdk.close();
   relayParent=null;close();accountAuth.clear();
  }
 }
 public void runTabletFiles(LyraChannel parent,java.util.function.BooleanSupplier grant)throws Exception{
  if(parent==this||accountAuth==null||!listener.clipboardFiles()||listener.relaySdk()||
     !ClipboardFile.serviceFor(2).equals(service)||child!=null||socket!=null)
   throw new IllegalArgumentException();
  runSharedSdk(parent,grant,false);
 }
 // A phone CAST request is a new logical service, not a second discovery
 // connection. It must end with this particular foreground phone lease.
 void runPhoneRelay(LyraChannel parent,TabletDisplayLease lease,String id)throws Exception{
  if(parent==null||parent==this||accountAuth==null||!listener.relaySdk()||listener.clipboardFiles()||
     !MirrorRelay.SERVICE.equals(service)||child!=null||socket!=null||lease==null||!lease.phone)
   throw new IllegalArgumentException();
  if(!parent.verifiedTransport()||!lease.live(id,1))throw new IOException("手机连接已失效");
  runSharedSdk(parent,()->lease.live(id,1),true);
 }
 private void runSharedSdk(LyraChannel parent,java.util.function.BooleanSupplier grant,boolean relay)throws Exception{
  try{
   check();
   if(relay)relayParent=Objects.requireNonNull(parent.accountAuth);
   child=parent.attach(localNetId,grant,false);
   mediaLocal=parent.socket.getLocalAddress();mediaRemote=parent.socket.getInetAddress();
   if(!ExpressInbox.allowedLink(mediaLocal,mediaRemote))throw new IOException("局域网连接已失效");
   state(relay?"正在通过已同步手机验证应用接力":"正在验证局域网文件数据通道");synced=true;
   long relayBeat=now()+3000;
   sendFrame(LyraProtocol.logicalRequest(service,16,accountAuth.accountFeature(),localNetId));
   byte[] data=new byte[65507];DatagramPacket packet=new DatagramPacket(data,data.length);
   while(!closed){
    check();child.check();
    if(!parent.verifiedTransport()||parent.finishNetwork||parent.sdkSlot.get()!=child)
     throw new IOException("原设备连接已结束");
    long time=now();
    if(!opened&&time>progressDeadline)throw new SocketTimeoutException(relay?"手机接力通道协商超时":"文件通道协商超时");
    if(closeDeadline!=0&&(time>=closeDeadline||(outgoing.isEmpty()&&media.pending.isEmpty())))break;
    byte[] incoming=child.take(media==null?60:2);
    if(incoming!=null)handle(incoming);
    pumpMedia(time,data,packet);
    if(opened&&!closed){
     if(closeDeadline==0){
      if(!relay)listener.pollTransfer();
      else if(time>=relayBeat){
       send(LyraDesktopProtocol.frame(0,new byte[0]));
       relayBeat=time+3000;
      }
     }
     byte[] next;
     while(!closed&&(next=outgoing.poll())!=null){
      child.check();media.sendFrame(sdk.encode(next));
     }
    }
   }
  }finally{
   if(child!=null)child.finish();
   if(media!=null)media.socket.close();
   if(sdk!=null)sdk.close();
   relayParent=null;close();accountAuth.clear();
  }
 }
 int wlanChannel(InetAddress local){return listener.wlanChannel(local);}
 // A shared SDK child cannot select its own address. Both sockets are bound to
 // the authenticated transport. An exact local loop is useful for protocol
 // fixtures but must never be published to discovery, routing or the UI.
 private boolean verifiedTransport(){
  DatagramSocket s=socket;
  if(!opened||closed||!networking()||accountAuth==null||!accountAuth.ready()||s==null||!s.isConnected()
      ||s.isClosed())return false;
  InetAddress local=s.getLocalAddress(),remote=s.getInetAddress();
  return local!=null&&remote!=null&&ExpressInbox.allowedLink(local,remote);
 }
 public InetSocketAddress lanEndpoint(){
  DatagramSocket s=socket;
  if(s==null||!verifiedTransport()||s.getInetAddress()==null||!s.getInetAddress().isSiteLocalAddress())return null;
  SocketAddress endpoint=s.getLocalSocketAddress();
  return endpoint instanceof InetSocketAddress?(InetSocketAddress)endpoint:null;
 }

 // Independent KCP sequence space for authenticated incoming MiExpress SDK
 // channels. Bound temporarily to the verified route, never to all interfaces.
 final class ReceiveSocket implements AutoCloseable {
  private final SdkFileLane codec=new SdkFileLane();
  void guardProfile(){codec.guardProfile();}
  boolean guardedProfile(){return codec.guardedProfile();}
  private final Wire lane;
  private final InetAddress peer;
  private final byte[] bytes=new byte[65507];
  private final DatagramPacket packet=new DatagramPacket(bytes,bytes.length);
  private long readyAt;
  private final ArrayDeque<byte[]> messages=new ArrayDeque<>();
  ReceiveSocket(InetAddress local,InetAddress remote)throws IOException{
   peer=remote;
   DatagramSocket sock=new DatagramSocket(new InetSocketAddress(local,0));
   try{sock.setSoTimeout(1);lane=new Wire(sock);lane.sink=this::receive;}
   catch(IOException err){sock.close();throw err;}
  }
  byte[] reply(byte[] request,long id)throws IOException{
   return codec.acceptRequest(request,id,lane.socket.getLocalPort());
  }
  byte[] replyBound(byte[] request,long child,SdkFileLane.DirectBinding binding)throws IOException{
   return codec.acceptBoundRequest(request,child,lane.socket.getLocalPort(),binding);
  }
  private String phase="PROFILE_WAIT_ASSOCIATION";
  String failureStage(){return phase;}
  private boolean peerDatagram;
  boolean peerDatagramSeen(){return peerDatagram;}
  boolean associated(){return readyAt!=0;}
  boolean ready(boolean center){
   if(readyAt==0||!lane.pending.isEmpty())return false;
   // Both phone and PC can send a profile command immediately after
   // association. Only shortcut the file grace period for decoded data;
   // association and transport ACKs are still mandatory.
   return now()>=readyAt||center&&!messages.isEmpty();
  }
  boolean drained(){return lane.pending.isEmpty();}
  byte[] take(){return messages.poll();}
  void ignoreLateDisplayData(){
   // Wire still acknowledges segments and retries our final pending frame.
   // Do not decode further application data or let it build a receive queue.
   lane.sink=packet->{};
   for(byte[] data:messages)Arrays.fill(data,(byte)0);
   messages.clear();
  }
  void send(byte[] data)throws Exception{lane.sendFrame(codec.encode(data));}
  private void receive(byte[] packet)throws Exception{
   if(readyAt==0){
    phase="PROFILE_ASSOCIATION_FAILED";
    lane.sendFrame(codec.acceptAssociation(packet));
    if(guardedProfile())android.util.Log.i("TabletCenter","INBOUND_ASSOCIATED");
    readyAt=now()+400;
   }else{
    phase="PROFILE_DECODE_FAILED";
    byte[] data=codec.decode(packet);
    if(data==null)return;
    if(data.length>60000||messages.size()>=16)throw new IOException("互传控制消息超限");
    messages.add(data);
    phase="PROFILE_QUEUE_FAILED";
   }
  }
  void pump()throws Exception{
   for(int n=0;n<16;n++){
    if(inputWait!=null&&!inputWait.ready(lane.socket))break;
    packet.setLength(bytes.length);
    try{lane.socket.receive(packet);}catch(SocketTimeoutException empty){break;}
    if(!peer.equals(packet.getAddress())||packet.getPort()<1024)continue;
    peerDatagram=true;
    int len=packet.getLength();
    if(!lane.socket.isConnected()){
     // Do not pin a sender port until the first segment matches the id from
     // the encrypted PeerPortResponse. No responses to unrelated datagrams.
     if(len<24)continue;
     ByteBuffer b=ByteBuffer.wrap(bytes,0,len).order(ByteOrder.LITTLE_ENDIAN);
     int size=b.getInt(20);
     if(b.getInt()!=CONV||b.get()!=81||b.get()!=0||b.getInt(12)!=0||b.getInt(16)!=0||
         size<18||size>256||size>len-24||!codec.validAssociation(Arrays.copyOfRange(bytes,24,24+size)))continue;
     lane.socket.connect(packet.getAddress(),packet.getPort());
    }
    phase="PROFILE_TRANSPORT_FAILED";
    lane.input(bytes,len);
    phase="PROFILE_SOCKET_FAILED";
    // Do not queue an entire burst before delivering the first HID update.
    if(inputWait!=null&&!messages.isEmpty())break;
   }
   // After slow storage / scheduling, consume ACKs already queued in the kernel
   // before deciding a segment was lost. The read budget bounds retry delay.
   phase="PROFILE_RETRY_FAILED";
   if(!lane.socket.isClosed())lane.retry(now());
   phase="PROFILE_DISPATCH_FAILED";
  }
  @Override public void close(){
   lane.socket.close();codec.close();
   for(byte[] data:messages)Arrays.fill(data,(byte)0);
   messages.clear();
  }
 }
 interface Sink {void receive(byte[] packet)throws Exception;}
 final class Secondary implements InboundShare.Physical {
  final Wire lane;
  final DirectUpgrade.Offer offer;
  final byte[] buf=new byte[65507];
  final ByteArrayOutputStream backlog=new ByteArrayOutputStream();
  Secondary(Inet4Address addr,DirectUpgrade.Offer group,Sink sink)throws IOException{
   this(addr,group,sink,listener.directCapabilities());
  }
  private Secondary(Inet4Address addr,DirectUpgrade.Offer group,Sink sink,int radio)throws IOException{
   offer=group;
   if(radio==0)throw new IOException("当前连接未获准使用临时直连");
   DatagramSocket socket=new DatagramSocket(new InetSocketAddress(addr,0));
   try{
    socket.connect(new InetSocketAddress(group.owner,group.port));socket.setSoTimeout(1);
    if(!addr.equals(socket.getLocalAddress())||!group.owner.equals(socket.getInetAddress()))
     throw new IOException("直连端点已变化");
    lane=new Wire(socket);
    lane.sink=chunk->{
     if(backlog.size()+chunk.length>MAX_FRAME*2)throw new IOException();
     backlog.write(chunk);byte[] data=backlog.toByteArray();int off=0;
     while(data.length-off>=4){
      int len=((data[off+2]&255)<<8)|(data[off+3]&255);
      if(len<4)throw new IOException();
      if(len>data.length-off)break;
      sink.receive(Arrays.copyOfRange(data,off,off+len));off+=len;
      if(socket.isClosed())return;
     }
     backlog.reset();backlog.write(data,off,data.length-off);
    };
    send(LyraProtocol.request(installationId,deviceName,2,true,radio,true));
   }catch(IOException|RuntimeException e){socket.close();throw e;}
  }
  public byte[] introduction(int wlanChannel,int groupChannel){
   return DirectUpgrade.introduction(installationId,offer,wlanChannel,groupChannel);
  }
  public InetAddress localAddress(){return lane.socket.getLocalAddress();}
  public InetAddress peerAddress(){return lane.socket.getInetAddress();}
  public void send(byte[] frame)throws IOException{lane.sendFrame(frame);}
  public boolean drained(){return lane.pending.isEmpty();}
  public void pump()throws Exception{
   for(int i=0;i<16&&!lane.socket.isClosed();i++){
    if(inputWait!=null&&!inputWait.ready(lane.socket))break;
    DatagramPacket packet=new DatagramPacket(buf,buf.length);
    try{lane.socket.receive(packet);}catch(SocketTimeoutException empty){break;}
    lane.input(buf,packet.getLength());
   }
   if(!lane.socket.isClosed())lane.retry(now());
  }
  @Override public void close(){lane.socket.close();}
 }
 private final class Wire {
  Sink sink;
  final DatagramSocket socket;
  private int sendNext,receiveNext;
  Wire(DatagramSocket socket){this.socket=socket;}
 private final LinkedHashMap<Integer,Pending> pending=new LinkedHashMap<>();
 private final TreeMap<Integer,byte[]> incoming=new TreeMap<>();
 private final ByteArrayOutputStream fragments=new ByteArrayOutputStream();
  void retry(long time)throws IOException{
    for(Pending p:pending.values())if(time-p.last>=350){if(p.attempts>=12){android.util.Log.w("TabletDesktopTransport","ack timeout channel="+(networking()?"network":"cast")+" pending="+pending.size()+" send="+sendNext+" receive="+receiveNext+" incoming="+incoming.size()+" fragmentBytes="+fragments.size()+" frameBytes="+frames.size());throw new IOException("手机未确认连接报文");}transmit(p);}
  }
 private void sendFrame(byte[] payload) throws IOException {
  int count=LyraProtocol.segmentCount(payload.length,pending.size());
  for(int i=0;i<count;i++){
   Pending packet=new Pending(LyraProtocol.segment(payload,i,sendNext,receiveNext));
   pending.put(sendNext++,packet);transmit(packet);
  }
 }
 private void transmit(Pending p) throws IOException {check();ByteBuffer.wrap(p.data).order(ByteOrder.LITTLE_ENDIAN).putInt(8,(int)now()).putInt(16,receiveNext);socket.send(new DatagramPacket(p.data,p.data.length));p.last=now();p.attempts++;}
 private void input(byte[] data,int length) throws Exception {
  ByteBuffer b=ByteBuffer.wrap(data,0,length).order(ByteOrder.LITTLE_ENDIAN);
  while(b.remaining()>=24){
   int conv=b.getInt(),cmd=b.get()&255,fragment=b.get()&255;b.getShort();int ts=b.getInt(),sn=b.getInt(),una=b.getInt();long len=b.getInt()&0xffffffffL;
   if(conv!=CONV||len>b.remaining()||una<0||una>sendNext)throw new IOException("手机返回无效控制报文");
   for(Iterator<Integer> it=pending.keySet().iterator();it.hasNext();)if(it.next()<una)it.remove();
   byte[] payload=new byte[(int)len];b.get(payload);
   if(cmd==82){pending.remove(sn);continue;}if(cmd!=81)continue;
   if(sn>=receiveNext){if(sn-receiveNext>=WINDOW)throw new IOException("桌面控制接收窗口越界");if(!incoming.containsKey(sn)){byte[] part=new byte[payload.length+1];part[0]=(byte)fragment;System.arraycopy(payload,0,part,1,payload.length);incoming.put(sn,part);}}
   // ACK before running application callbacks, which may initialize a decoder.
   byte[] ack=ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).putInt(CONV).put((byte)82).put((byte)0).putShort((short)WINDOW).putInt(ts).putInt(sn).putInt(receiveNext).putInt(0).array();socket.send(new DatagramPacket(ack,ack.length));
   while(incoming.containsKey(receiveNext)){
    byte[] part=incoming.remove(receiveNext++);if(fragments.size()+part.length-1>MAX_FRAME)throw new IOException("桌面控制消息超出限制");
    fragments.write(part,1,part.length-1);if(part[0]==0){byte[] complete=fragments.toByteArray();fragments.reset();if(sink!=null)sink.receive(complete);else if(this==control)consume(complete);else consumeMedia(complete);}
   }
  }
  if(b.hasRemaining())throw new IOException("桌面控制报文被截断");
 }
 }
 private void consumeMedia(byte[] packet)throws Exception{
  if(!opened){
   if(listener.relaySdk()){
    state("核验接力关联");
    if(!sdk.confirmRelay(packet))return;
   }else sdk.confirm(packet);
   opened=true;
   state(listener.relaySdk()?"接力数据通道已建立":"对端文件数据通道已建立");
   listener.opened();
   return;
  }
  byte[] app=sdk.decode(packet,listener.relaySdk());
  if(app!=null){
   if(child!=null){
    child.check();
    if(relayParent!=null&&app.length>0)child.authenticated(now());
   }
   listener.received(app);
  }
 }
 private void consume(byte[] bytes) throws Exception {
  if(frames.size()+bytes.length>MAX_FRAME*2)throw new IOException("桌面控制帧缓存超限");frames.write(bytes);byte[] data=frames.toByteArray();int at=0;
  while(data.length-at>=4){int len=((data[at+2]&255)<<8)|(data[at+3]&255);if(len<4)throw new IOException("桌面控制帧长度无效");if(data.length-at<len)break;handle(Arrays.copyOfRange(data,at,at+len));at+=len;}
  frames.reset();frames.write(data,at,data.length-at);
 }
 private void handle(byte[] frame) throws Exception {
  if(networking()&&nextSlot>2&&ClipboardControl.route(sdkSlot.get(),centerSlot.get(),frame))return;
  if(networking()&&InboundShare.routeCenter(frame,centerIn,listener.center()))return;
  if(inbound!=null && inbound.handle(frame,listener.receiver()))return;
  if(LyraProtocol.isSyncResponse(frame)&&!synced){synced=true;state(networking()?"正在协商设备同步":"已发现手机，协商妙享桌面服务");sendFrame(accountAuth==null?LyraProtocol.logicalRequest(service,48):LyraProtocol.logicalRequest(service,16,accountAuth.accountFeature(),localNetId));return;}
  byte[] closeAck=LyraProtocol.closeReply(frame);
  if(closeAck!=null){sendFrame(closeAck);throw new PeerClosedException("对端已关闭连接");}
  byte[] heartbeat=LyraProtocol.heartbeatResponse(frame);if(heartbeat!=null){sendFrame(heartbeat);return;}
  if(auth!=null&&auth.ready()){
   if(accountAuth!=null && (frame[0]&255)>>>3==5 && (frame.length<6||frame[5]==0))return;
   byte[] payload=LyraProtocol.receivedPayload(frame,auth);
   if(payload!=null){
    if(networking()){listener.received(payload);return;}
    if(payload.length<16||payload[0]!=16)throw new IOException("桌面通道封包无效");int type=payload[2]&255;
    if(sdk!=null){
     if(profileSdk&&!profileAccepted)throw new IOException("设备状态服务尚未批准");
     if(type==7)throw new PeerClosedException(listener.relaySdk()?"对端已关闭接力服务":"电脑已关闭文件服务");
     if(type!=3||media!=null)throw new IOException(listener.relaySdk()?"对端未提供独立接力数据通道":"电脑未提供独立文件数据通道");
     int port=sdk.port(payload);
     media=new Wire(new DatagramSocket(new InetSocketAddress(child==null?socket.getLocalAddress():mediaLocal,0)));
     media.socket.connect(child==null?socket.getInetAddress():mediaRemote,port);
     media.socket.setSoTimeout(1);
     media.sendFrame(sdk.associate());
     if(profileSdk)profileNote("PROFILE_LAN_ASSOCIATE");
     state(listener.relaySdk()?"等待对端确认接力数据通道":"等待对端确认文件数据通道");
     return;
    }
    if(type==6&&!opened){Map<Integer,Object> f=LyraProtocol.fields(Arrays.copyOfRange(payload,16,payload.length));if(!Long.valueOf(1).equals(f.get(1))||!Long.valueOf(0).equals(f.getOrDefault(3,0L)))throw new IOException("手机拒绝桌面代理通道");peerChannel=((Long)f.getOrDefault(2,0L)).intValue();if(peerChannel<=0)throw new IOException("桌面代理响应缺少对端编号");opened=true;state("桌面业务通道已建立，等待屏幕授权");listener.opened();}
    else if(type==1){
     if(!opened||closed)throw new IOException("未建立的代理数据通道");
     byte[] message;
     try{message=proxyParts.accept(payload,accountAuth!=null&&ready&&accountAuth.ready(),now());}
     finally{Arrays.fill(payload,(byte)0);}
     if(message!=null&&!closed)listener.received(message);
    }
    else if(type==7)throw new PeerClosedException("手机已断开妙享桌面，点击手机可重新连接");return;
   }
  }
  LyraProtocol.LogicalMessage message=LyraProtocol.logicalMessage(frame,auth);if(message==null)return;
  if(message.type==5&&auth==null){
   remoteNetId=message.localNetId;state(accountAuth==null?"手机要求鉴权（级别 "+message.trustLevel+"），协商本应用连接":"正在核验同账号设备证书");auth=accountAuth==null?new LyraAuth():accountAuth;sendFrame(LyraProtocol.authFrame(auth.start(),remoteNetId,localNetId));
  }else if(message.type==6&&auth!=null&&!auth.ready()&&message.authData!=null){
   auth.accept(message.authData);byte[] next=auth.nextHandshake();if(next!=null){sendFrame(LyraProtocol.authFrame(next,remoteNetId,localNetId));state("对端证书已验证，等待双方确认");}
   if(auth.ready()){
    if(relayParent!=null&&!accountAuth.sameVerifiedPeer(relayParent))
     throw new java.security.GeneralSecurityException("接力证书与已同步手机不一致，请重新连接");
    ready=true;
    state(networking()?"证书握手完成，申请同步通道":relayParent!=null?"已核对手机证书，申请应用接力":accountAuth==null?"连接密钥已协商，申请妙享桌面服务":"同账号证书握手完成，申请妙享桌面服务");
    if(profileSdk){
     if(child==null||!CenterChannel.SERVICE.equals(service)||sdk!=null||relayParent==null)throw new IOException("设备状态会话无效");
     child.check();
     sdk=new SdkFileLane();
     sendFrame(LyraProtocol.profileRequest(accountAuth,remoteNetId,identity,localNetId,sdk));
    }else sendFrame(LyraProtocol.encryptedRequest(auth,remoteNetId,identity,service,localNetId));
    profileNote("PROFILE_REQUESTED");requested=true;
   }
  }else if(message.type==2){
   if(!ready||!requested)throw new IOException("手机在鉴权前返回连接成功");
   Object raw=LyraProtocol.fields(message.raw).get(3);if(!(raw instanceof byte[]))throw new IOException("服务响应缺少内容");
   long status=(Long)LyraProtocol.fields((byte[])raw).getOrDefault(1,0L);
   if(status!=0){
    if(CenterChannel.SERVICE.equals(service)){
     int code=status>=Integer.MIN_VALUE&&status<=0xffffffffL?(int)status:Integer.MIN_VALUE;
     profileNote(code>=0&&code<=65535?"PROFILE_DECLINED_"+code:"PROFILE_DECLINED_OTHER");
     throw new ProfileDeclinedException(code);
    }
    throw new IOException("手机拒绝妙享桌面服务（"+status+"）");
   }
   sendFrame(LyraProtocol.responseAck(auth,remoteNetId,localNetId));
   profileNote("PROFILE_ACCEPTED");
   if(profileSdk){profileAccepted=true;return;}
   if(networking()){opened=true;state("设备上线通道已建立");listener.opened();}
   else if(listener.clipboardFiles() || listener.relaySdk()){
    if(sdk!=null||accountAuth==null||listener.clipboardFiles()==listener.relaySdk()||
       !(listener.relaySdk()?MirrorRelay.SERVICE.equals(service):ClipboardFile.supported(service)))
     throw new IOException("数据服务会话无效");
    sdk=new SdkFileLane();
    sendFrame(LyraProtocol.userPayload(auth,remoteNetId,sdk.request(localNetId)));
    state(listener.relaySdk()?"正在协商接力数据通道":"正在协商对端文件数据通道");
   }
   else{sendFrame(LyraProtocol.userPayload(auth,remoteNetId,LyraProtocol.proxyRequest(localNetId)));state("手机已接受服务，建立桌面控制通道");}
  }else if(message.type==4){throw new PeerClosedException("手机已断开妙享桌面，点击手机可重新连接");}
 }
 @Override public synchronized void close(){closed=true;opened=false;proxyParts.clear();DatagramSocket active=socket;if(active!=null)active.close();outgoing.clear();}
}
