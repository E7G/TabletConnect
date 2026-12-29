// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static local.tabletshare.lyra.LyraProtocol.*;

/** One subordinate logical stream on a certificate-verified LAN link.
 * No inbound socket is bound until the sender authenticates a second time. */
final class InboundShare implements AutoCloseable {
 interface Wire { void send(byte[] frame)throws Exception; }
 // Factory boundary separates authenticated control state from socket mechanics.
 interface Physical extends AutoCloseable {
  InetAddress localAddress();
  InetAddress peerAddress();
  void send(byte[] frame)throws Exception;
  void pump()throws Exception;
  byte[] introduction(int wlanChannel,int groupChannel);
  boolean drained();
  @Override void close();
 }
 interface OpenPhysical {
  Physical open(Inet4Address local,DirectUpgrade.Offer offer,LyraChannel.Sink receiver)throws IOException;
 }
 private final OpenPhysical openPhysical;
 private final LyraAccountAuth parent;
 private final LyraChannel link;
 private LyraChannel.ReceiveSocket media;
 boolean usingSocket(){return media!=null||secondary!=null;}
 private DirectUpgrade.Join join;
 private DirectUpgrade.Offer offer;
 private Physical secondary;
 private Inet4Address directLocal;
 private boolean introduced,attached;
 private byte[] query;
 private boolean directEnabled(){return gate instanceof ExpressInbox.Gate&&((ExpressInbox.Gate)gate).directEnabled();}
 // Bind SDK and TCP to the actual socket that authenticated the migration.
 private InetAddress local(){return attached?secondary.localAddress():localIp;}
 private InetAddress peer(){return attached?secondary.peerAddress():peerIp;}
 private void send(byte[] frame)throws Exception{
  if(attached)secondary.send(frame);else wire.send(frame);
 }
 private void upgrade(byte[] payload)throws Exception{
  if(join==null || offer!=null || payload==null || value(fields(payload),1)!=1)return;
  check(accepted&&pair.ready()&&stillActive()&&System.nanoTime()-deadline<0);
  stage("检查电脑直连邀请");
  offer=DirectUpgrade.parse(payload);
  stage("等待系统临时直连");
  join.begin(offer);
  trace(ExpressInbox.Stage.DIRECT_JOINING);
  deadline=System.nanoTime()+45000000000L;
 }
 private void candidate(byte[] frame)throws Exception{
  if(displayClosing)return; // transport ACKs only
  check(stillActive()&&accepted&&pair.ready()&&secondary!=null);
  byte[] beat=heartbeatResponse(frame);
  if(beat!=null){secondary.send(beat);return;}
  if(!introduced){
   check(isSyncResponse(frame));
   stage(keyboard()?"验证直连键鼠通道":"验证直连文件通道");
   // Recheck the original LAN at migration, not a cached channel from the query.
   int wlan=link==null?0:link.wlanChannel(localIp);
   byte[] inner=concat(number(1,7),bytes(8,secondary.introduction(wlan,join.groupChannel())));
   secondary.send(envelope(inner,true,0));
   introduced=true;return;
  }
  if(!attached){
   check(frame.length>4&&frame[0]==17&&frame[1]==4);
   Map<Integer,Object> meta=fields((byte[])fields((byte[])fields(Arrays.copyOfRange(frame,4,frame.length)).get(2)).get(1));
   long from=value(meta,1);
   check(value(meta,4)==1&&value(meta,3)==full&&value(meta,2)==LOCAL&&from>=1&&from<=255);
   Map<Integer,Object> msg=fields(pair.decrypt((byte[])meta.get(5)));
   check((value(msg,1)==7||value(msg,1)==3)&&value(fields((byte[])msg.get(8)),1)==4);
   remote=(int)from;attached=true;acked=true;deadline=System.nanoTime()+30000000000L;
   trace(ExpressInbox.Stage.DIRECT_LINK_VERIFIED);
   displayNote("MIGRATED");
   stage(keyboard()?"直连已验证，等待键鼠通道":"直连已验证，等待文件通道");
   if(inlinePort!=null){
    try{respondPort(inlinePort);inlineAccepted=true;}finally{clearInline();}
   }
   return;
  }
  check(handle(frame,gate,true));
 }
 private final String name,app;
 private final InetAddress localIp,peerIp;
 private final Wire wire;
 private final int parentId;
 private int LOCAL=128;
 private boolean centerReady;
 private CenterChannel.Exchange profile;
 static final int PROFILE_FIRST=129, PROFILE_COUNT=4;
 InboundShare centerOnly(){return centerOnly(0);}
 InboundShare centerOnly(int index){
  if(index<0||index>=PROFILE_COUNT||gate!=null)throw new IllegalArgumentException();
  LOCAL=PROFILE_FIRST+index;
  return this;
 }
 private static boolean profileSlot(long dest){return dest>=PROFILE_FIRST&&dest<PROFILE_FIRST+PROFILE_COUNT;}
 // Route only the initial service-name request or a packet addressed to
 // this separate slot. Never replace an active transfer/keyboard session.
 static boolean centerFrame(byte[] f){return routeCenter(f,null,null);}
 // Windows creates separate authenticated children for card status, start
 // and stop, even when the previous SDK socket remains open. Never displace
 // a live child based on an unauthenticated hello. No spill into slot 128.
 static boolean routeCenter(byte[] f,InboundShare[] slots,CenterChannel owner){
  if(f.length<5)return false;
  int kind=(f[0]&255)>>>3;
  long dest,id=0;
  try{
   if(kind==4||kind==5)dest=f[4]&255;
   else if(f[0]==17){
    Map<Integer,Object> m=fields((byte[])fields((byte[])fields(Arrays.copyOfRange(f,4,f.length)).get(2)).get(1));
    dest=value(m,2);id=value(m,3);
    if(dest==0){
     if(value(m,4)!=0)return false;
     Map<Integer,Object> inner=fields((byte[])m.get(5));
     if(value(inner,1)!=5||!Arrays.equals((byte[])fields((byte[])inner.get(6)).get(4),
          CenterChannel.SERVICE.getBytes(StandardCharsets.US_ASCII)))return false;
    }
   }else return false;
  }catch(RuntimeException ignored){return false;}
  if(dest!=0&&!profileSlot(dest))return false;
  if(slots==null||owner==null)return true;
  if(dest!=0){
   int ix=(int)dest-PROFILE_FIRST;
   if(ix<slots.length)slots[ix].handle(f,owner);
   return true;
  }
  InboundShare free=null;
  for(InboundShare item:slots){
   if(item.gate==null){if(free==null)free=item;}
   else if(item.full==id)return true;
  }
  if(free!=null){
   if(free.LOCAL!=PROFILE_FIRST)android.util.Log.i("TabletCenter","INBOUND_PARALLEL");
   free.handle(f,owner);
  }else android.util.Log.i("TabletCenter","INBOUND_BUSY");
  return true;
 }
 private boolean center(){return gate instanceof CenterChannel;}
 boolean warmingProfile(){return center()&&!centerReady&&media!=null;}
 private int remote,proxy;
 private final LyraProtocol.ProxyParts proxyParts=new LyraProtocol.ProxyParts();
 private long full;
 private String service;
 private InboundPair pair;
 private volatile ExpressInbox inbox;
 private final AtomicReference<ExpressInbox.CommitWindow> saving=new AtomicReference<>();
 // An early peer teardown releases the radio and detaches the inbox, but
 // the already verified local commit can still be in progress. Do not
 // count disk I/O as a network heartbeat or keep a stale channel trusted.
 boolean idleExpired(long now,long primary){
  if(idleMillis(now,primary)<=60_000L)return false;
  ExpressInbox.CommitWindow window=saving.get();
  return window==null||!window.pending(now);
 }
 long idleMillis(long now,long primary){
  ExpressInbox active=inbox;
  long progress=active==null?0:active.lastBlockMs();
  long latest=progress!=0&&progress>primary?progress:primary;
  return Math.max(0,now-latest);
 }
 private LyraChannel.Receiver gate;
 private SynergyProtocol.Stream synergy;
 private boolean displayOffered;
 private PcProjection.Display screen(){
  if(consent instanceof PcProjection.Display)return (PcProjection.Display)consent;
  return synergy==null?null:synergy.selectedDisplay();
 }
 private boolean displayClosing,displayNotified,displayPeerClosed,displayExitPending;
 private boolean displayExitAcked;
 private boolean inputClosing;
 private boolean inputStopRequested(){
  return !displayClosing&&consent instanceof SynergyProtocol.SystemPad&&synergy!=null&&
      ((SynergyProtocol.SystemPad)consent).exitRequested()&&synergy.canExitInput();
 }
 private long displayDrainUntil;
 private SynergyProtocol.Gate consent;
 private SynergyProtocol.Request held;
 private boolean keyDirect;
 private byte[] keyAttachment;
 private void clearKeyAttachment(){
  if(keyAttachment!=null)Arrays.fill(keyAttachment,(byte)0);
  keyAttachment=null;
 }
 private boolean keyboard(){return gate instanceof SynergyProtocol.Gate||gate instanceof SynergyProtocol.Invitation;}
 private SynergyProtocol.Gate foreground(){
  if(gate instanceof SynergyProtocol.Invitation)return ((SynergyProtocol.Invitation)gate).foreground();
  return gate instanceof SynergyProtocol.Gate?(SynergyProtocol.Gate)gate:null;
 }
 private boolean stillActive(){
  return gate!=null && gate.active() && (held==null||held.live()) &&
   (consent==null || (consent==foreground()&&consent.active()));
 }
 private static LyraChannel.Receiver select(LyraChannel.Receiver active,String name){
  return active instanceof LyraChannel.Services?((LyraChannel.Services)active).select(name):active;
 }
 static boolean supports(LyraChannel.Receiver owner,String requested){
  if(owner instanceof CenterChannel)return CenterChannel.SERVICE.equals(requested);
  if(owner instanceof SynergyProtocol.Gate||owner instanceof SynergyProtocol.Invitation)
   return !(owner instanceof ExpressInbox.Gate)&&SynergyProtocol.SERVICE.equals(requested);
  return owner instanceof ExpressInbox.Gate &&
    ("com.miui.mishare.connectivity:miLyraShareTransfer".equals(requested)||
     (!((ExpressInbox.Gate)owner).handheld()&&("pcmanager:miLyraShareTransfer".equals(requested)||"com.xiaomi.hyperConnect:miLyraShareTransfer".equals(requested))));
 }
 private boolean accepted,acked;
 private long deadline;
 private String step;
 private byte[] quick,inlinePort;
 // LAN and direct traffic have different ordering. The next file hello
 // can arrive over the parent before the final receipt ACK over P2P.
 private byte[] nextFileHello;
 private long nextFileUntil;
 // The PC can tear down P2P before Android finishes publishing the batch.
 // Keep no child, keys, offer, network lease or file handles. Only a new
 // parent hello *after* detachment can wait for the old ticket to vacate.
 private ExpressInbox.CommitWindow detached;
 private ExpressInbox.Gate detachedOwner;
 private long detachedId;
 private void clearDetached(){
  detached=null;detachedOwner=null;detachedId=0;
  clearNextFile();
 }
 private void pollDetached(LyraChannel.Receiver active,long now){
  if(detached==null)return;
  if(active==null||select(active,service)!=detachedOwner||!detachedOwner.directEnabled()||
     !detachedOwner.active()||!parent.ready()||!detached.pending(now/1_000_000L)){
   clearDetached();return;
  }
  if(nextFileHello!=null&&now-nextFileUntil>=0)clearNextFile();
  ExpressInbox.CommitWindow.Result result=detached.result();
  if(result==ExpressInbox.CommitWindow.Result.BUSY)return;
  byte[] hello=nextFileHello;
  nextFileHello=null;
  clearDetached();
  if(hello!=null)try{
   if(result==ExpressInbox.CommitWindow.Result.PUBLISHED)handle(hello,active,false);
  }finally{Arrays.fill(hello,(byte)0);}
 }
 private void rememberFileHello(byte[] frame,byte[] body){
  if(nextFileHello!=null||frame.length>8192||frame[1]!=4||
     ((frame[2]&255)<<8|(frame[3]&255))!=frame.length||body==null)return;
  try{
   Map<Integer,Object> hello=fields(body);
   if(value(hello,1)!=5||!(hello.get(6) instanceof byte[]))return;
   Map<Integer,Object> sync=fields((byte[])hello.get(6));
   if(!(sync.get(4) instanceof byte[])||
      !Arrays.equals((byte[])sync.get(4),service.getBytes(StandardCharsets.UTF_8)))return;
   // Do not queue service actions, ports, or any migration attachment.
   if(sync.containsKey(8)){
    if(!(sync.get(8) instanceof byte[]))return;
    byte[] embedded=(byte[])sync.get(8);
    if(embedded.length!=0&&value(fields(embedded),1)!=6)return;
   }
   nextFileHello=frame.clone();
   nextFileUntil=System.nanoTime()+2_000_000_000L;
  }catch(RuntimeException ignored){/* A malformed second hello must not stop the first batch. */}
 }
 private void clearNextFile(){
  if(nextFileHello!=null)Arrays.fill(nextFileHello,(byte)0);
  nextFileHello=null;
 }
 private byte[] acceptedRequest;
 private final SdkFileLane.DirectBinding portBinding=new SdkFileLane.DirectBinding();
 private boolean rejectedDuplicate;
 private byte[] profilePortHash;
 private boolean inlineAccepted;
 private boolean phoneRetryChecked;
 private boolean phoneProfile(){
  return center()&&((CenterChannel)gate).phonePower();
 }
 // Only a successfully answered inline PC request owns the quick port.
 // A split-ID hint still requires confirmation on the migrated link.
 private boolean pcQuickPort(){
  return inlineAccepted&&media!=null&&
      (attached&&(screen()!=null||displayOffered)||
       pcFileDirect()||
       center()&&media.guardedProfile()&&((CenterChannel)gate).desktop());
 }
 // Only the migrated, authenticated PC file lane can own an inline
 // QuickConnect response. Split IDs still have inlineAccepted=false.
 private boolean pcFileDirect(){
  return attached&&secondary!=null&&gate instanceof ExpressInbox.Gate&&!handheld();
 }
 private void pcFileNote(String code){
  if(pcFileDirect())android.util.Log.i("TabletInbox",code);
 }
 private void clearInline(){
  if(inlinePort!=null)Arrays.fill(inlinePort,(byte)0);
  inlinePort=null;
 }
 InboundShare(LyraChannel link,LyraAccountAuth parent,int parentId,InetAddress localIp,InetAddress peerIp,String name,String app,Wire wire){
  this(link,parent,parentId,localIp,peerIp,name,app,wire,
   (local,offer,sink)->link.new Secondary(local,offer,sink));
 }
 InboundShare(LyraChannel link,LyraAccountAuth parent,int parentId,InetAddress localIp,InetAddress peerIp,
              String name,String app,Wire wire,OpenPhysical openPhysical){
  this.openPhysical=Objects.requireNonNull(openPhysical);
  this.link=link;this.parent=parent;this.parentId=parentId;this.localIp=localIp;this.peerIp=peerIp;
  this.name=name;this.app=app;this.wire=wire;
 }
 private void check(boolean ok)throws IOException{if(!ok)throw new IOException("文件控制阶段错误");}
 private boolean handheld(){return gate instanceof ExpressInbox.Gate&&((ExpressInbox.Gate)gate).handheld();}
 private void stage(String s){
  if(keyboard()&&foreground() instanceof PcProjection.Display){
   step=s.replace("键鼠","投屏").replace("文件","投屏");
   gate.status("电脑投屏 · "+step);
   return;
  }
  if(handheld())s=s.replace("电脑","对方");
  step=s;
  if(directEnabled())
   android.util.Log.w("TabletDirect",s);
  gate.status((keyboard()?"键鼠协商 · ":handheld()?"小米互传 · ":"电脑互传 · ")+s);}
 private void trace(ExpressInbox.Stage stage){
  if(!keyboard()&&gate instanceof ExpressInbox.Gate)((ExpressInbox.Gate)gate).stage(stage);
 }
 private static long value(Map<Integer,Object> f,int k){Object o=f.get(k);return o instanceof Long?(Long)o:0;}
 private void logical(byte[] inner,boolean auth)throws Exception{
  send(envelope(inner,auth,remote));
 }
 private byte[] envelope(byte[] inner,boolean auth,int to)throws Exception{
  byte[] body=concat(number(1,LOCAL),number(2,to),number(3,full),
    auth?number(4,1):new byte[0],bytes(5,auth?pair.encrypt(inner):inner));
  byte[] data=bytes(2,bytes(1,body));
  return ByteBuffer.allocate(data.length+4).put((byte)17).put((byte)4).putShort((short)(data.length+4)).put(data).array();
 }
 private void data(byte[] bytes)throws Exception{send(userPayload(pair,remote,bytes));}
 private void event(byte[] bytes)throws Exception{
  if(media!=null)media.send(bytes);else data(proxyData(proxy,bytes));
 }
 private void startTransfer()throws Exception{
  check(gate.active()&&inbox==null&&synergy==null);
  if(center()){
   check(!centerReady&&stillActive()&&pair.ready()&&accepted&&(acked||inlineAccepted||proxy>0));
   profile=((CenterChannel)gate).openInbound(media!=null&&media.guardedProfile());
   centerReady=true;deadline=System.nanoTime()+120000000000L;
   android.util.Log.i("TabletCenter","INBOUND_READY");
   return;
  }
  if(keyboard()){
   check(accepted&&(acked||inlineAccepted)&&pair.ready());
   check(consent!=null&&stillActive());
   synergy=new SynergyProtocol.Stream(consent,this::event);
   if(screen()!=null){
    check(keyDirect&&attached&&secondary!=null&&ExpressInbox.allowedLink(local(),peer()));
    displayNote("SDK_READY");
    synergy.attachDisplay(local(),peer());
    consent.status("已验证电脑直连，等待屏幕参数");
    return;
   }
   if(consent instanceof SynergyProtocol.SystemPad){
    SynergyProtocol.SystemPad pad=(SynergyProtocol.SystemPad)consent;
    if(displayOffered){
     check(keyDirect&&attached&&secondary!=null&&ExpressInbox.allowedLink(local(),peer()));
     PcProjection.Display candidate=pad.backgroundDisplay();
     if(candidate!=null&&candidate.active())synergy.offerDisplay(candidate,local(),peer());
    }
    if(link!=null&&attached&&secondary!=null)link.inputWait(pad.inputWait());
    pad.connected();
   }
   stage("已建立入站通道，等待电脑消息");
   return;
  }
  inbox=new ExpressInbox((ExpressInbox.Gate)gate,local(),peer(),name,saving);
  trace(ExpressInbox.Stage.WAITING_FOR_OFFER);
  stage("等待数据连接");event(inbox.start());
 }
 private void deliver(byte[] body)throws Exception{
  check(gate.active());
  if(center()){
   try{
    check(centerReady&&stillActive());
    byte[] reply=profile.receive(body,System.nanoTime()/1000000L,System.currentTimeMillis());
    if(CenterChannel.response(CenterChannel.POWER,body)>=0)deadline=System.nanoTime()+120000000000L;
    if(reply!=null&&stillActive()){
     event(reply);deadline=System.nanoTime()+120000000000L;
     android.util.Log.i("TabletCenter",reply[0]==5?"POWER_REPLIED":"RING_REPLIED");
    }
   }finally{Arrays.fill(body,(byte)0);}
   return;
  }
  if(synergy!=null){
   try{synergy.receive(body);}finally{Arrays.fill(body,(byte)0);}
  }else{check(inbox!=null);inbox.put(body);}
 }
 private void centerNote(String stage){
  if(center())android.util.Log.i("TabletCenter",stage);
 }
 private void displayNote(String stage){
  if(inputClosing)android.util.Log.i("TabletKeys","KEYS_"+stage);
  else if(screen()!=null)android.util.Log.i("TabletDisplay",stage);
 }
 // Only fixed stage names. No packet data, exception messages or endpoints.
 private void displayFailure(String where,Exception cause){
  if(screen()==null)return;
  displayNote(where);
  if(cause instanceof SdkFileLane.PortError){
   switch(((SdkFileLane.PortError)cause).reason){
    case SdkFileLane.PortError.SESSION_MISMATCH:displayNote("PORT_SESSION");break;
    case "两路端口请求不一致":displayNote("PORT_CONFLICT");break;
    case "端口参数缺失":displayNote("PORT_MISSING");break;
    case "端口参数长度":displayNote("PORT_SIZE");break;
    case "协议版本":displayNote("PORT_VERSION");break;
    default:displayNote("PORT_INVALID");
   }
  }else if(cause instanceof java.security.GeneralSecurityException)displayNote("AUTH_FAILED");
  else if(cause instanceof SocketException)displayNote("SOCKET_FAILED");
  else if(cause instanceof IOException)displayNote("FORMAT_OR_IO");
  else displayNote("STATE_FAILED");
 }
 private void fail(){
  centerNote(centerReady?"INBOUND_DATA_STOP":acked?"INBOUND_ACK_STOP":accepted?"INBOUND_ACCEPT_STOP":"INBOUND_HANDSHAKE_STOP");
  if(gate instanceof ExpressInbox.Gate&&((ExpressInbox.Gate)gate).handheld())
   trace(ExpressInbox.Stage.MOBILE_CHANNEL_ERROR);
  if(screen()!=null){
   android.util.Log.i("TabletDisplay",!keyDirect?"NO_DIRECT":!attached?"DIRECT_FAILED":
       synergy==null?"CHANNEL_FAILED":"CONTROL_FAILED");
   displayNotified=true;
   screen().stopped(!keyDirect?"电脑未请求投屏直连，请检查是否选择了「扩展屏幕到平板」。":
       !attached?"未能与电脑建立临时直连，请确认没有其他共享任务。":
       synergy==null?"投屏直连已建立，但电脑未完成视频通道协商。":"电脑投屏参数不兼容，本次连接已结束。");
  }else if(gate!=null)gate.status((keyboard()?"键鼠协商中断 · ":handheld()?"小米互传中断 · ":"电脑互传中断 · ")+step);
  close();
 }
 void poll(LyraChannel.Receiver active){poll(active,System.nanoTime());}
 void poll(LyraChannel.Receiver active,long now){
  if(gate==null){pollDetached(active,now);return;}
  if(nextFileHello!=null&&now-nextFileUntil>=0)clearNextFile();
  if(displayClosing){
   if(displayExitPending){
    // Only KCP acknowledgement/retry. Never dispatch a late confirm,
    // repeated EXIT or HID command to a retired display.
    if(media!=null){
     try{
      if(now-displayDrainUntil<0){
       media.pump();
       if(!media.drained())return;
       displayExitAcked=true;
       displayNote("EXIT_ACK");
      }else displayNote("EXIT_DEADLINE");
     }catch(Exception ignored){displayNote("EXIT_DISCONNECTED");}
     media.close();media=null;
    }
    // The SDK ACK does not mean the independent video TCP session
    // has finished. Keep the P2P route for the bounded M8 exchange.
    if(!inputClosing&&now-displayDrainUntil<0&&screen().videoOpen())return;
    releaseAfterExit(now);
    return;
   }
   try{
    if(now-displayDrainUntil<0&&secondary!=null){
     secondary.pump();
     if(!secondary.drained())return;
     displayNote("RELEASE_ACK");
     // Fresh authenticated requests are welcome once both drains succeeded.
     // No callback on timeout, parent loss or a missing CAST_EXIT ACK.
     if(!inputClosing&&displayExitAcked)screen().releaseConfirmed();
    }else displayNote("RELEASE_DEADLINE");
   }catch(Exception ignored){displayNote("RELEASE_DISCONNECTED");}
   close();return;
  }
  if(inputStopRequested()){endInput(now);return;}
  if(screen()!=null&&(!stillActive()||gate!=select(active,service))){
   endDisplay(now);return;
  }
  if(gate!=select(active,service)||!stillActive()){
   if(inputStopRequested()){endInput(now);return;}
   pcFileNote("PC_GRANT_ENDED");close();return;
  }
  String displayPhase="MIGRATION_END";
  try{
   if(held!=null&&!accepted&&now-deadline<0){
    SynergyProtocol.Gate current=foreground();
    if(held.claim(current)){
     consent=current;
     // Some tablets time-slice WLAN and P2P on different channels. With
     // explicit per-peer opt-in, retire only the new invitation and let
     // the same verified session request a fresh authenticated LAN service.
     if(keyDirect&&current instanceof SynergyProtocol.SystemPad){
      SynergyProtocol.SystemPad pad=(SynergyProtocol.SystemPad)current;
      if(pad.preferLan()){
       check(stillActive()&&pair.ready()&&acceptedRequest!=null&&pad.request()==held);
       logical(concat(number(1,4),bytes(5,number(1,10000))),true);
       check(stillActive()&&pad.preferLan());
       pad.lanReady();
       // Ownership of the already consumed grant passes to the session.
       held=null;consent=null;close();return;
      }
     }
     acceptRequest();
    }
   }
   if(offer!=null){
    String systemFailure=join.failure();
    if(systemFailure!=null){
     if(inputStopRequested()){endInput(now);return;}
     if(endPendingJoin(active,false))return;
     stage(systemFailure);close();return;
    }
    if(inbox==null&&synergy==null&&now-deadline>=0){
     if(endPendingJoin(active,true))return;
     missingOffer();close();return;
    }
    Inet4Address addr;
    try{addr=join.poll();}
    catch(IOException e){
     // The main-thread framework callback can land between failure() and poll().
     if(join.failure()!=null&&endPendingJoin(active,false))return;
     throw e;
    }
    // Never continue on a stale local address or migrate a verified child
    // to a different group when Android changes/removes the interface.
    if(secondary!=null&&!directLocal.equals(addr)){
     stage(keyboard()?"临时直连已断开，已停止键鼠共享":"临时直连已断开，已停止本次收件");close();return;
    }
    if(secondary==null && addr!=null){
     check(stillActive()&&ExpressInbox.allowedLink(addr,offer.owner)&&!addr.equals(offer.owner));
     // A successful join retires any early retry. Never replay it after
     // publishing this batch or on an unrelated media error.
     clearNextFile();
     stage("同步直连通道");
     directLocal=addr;
     secondary=openPhysical.open(addr,offer,this::candidate);
    }
    if(secondary!=null){
     displayPhase="SECONDARY_END";
     secondary.pump();
    }
    if(gate==null)return;
   }
   if(media!=null){
    displayPhase=null;
    media.pump();
    displayPhase="SDK_START_END";
    if(!centerReady&&inbox==null&&synergy==null&&media.ready(center()))startTransfer();
    displayPhase="CONTROL_DISPATCH_END";
    if(centerReady||inbox!=null||synergy!=null){
     byte[] body;
     while((body=media.take())!=null){
      deliver(body);
      if(synergy!=null&&synergy.displayEnded()){endDisplay(now);return;}
     }
    }
   }
   if(centerReady){
    boolean drained=media==null||media.drained();
    boolean release=profile.yieldPhone(now/1000000L,drained);
    boolean pcDone=profile.yieldDesktop(now/1000000L,drained);
    if(now-deadline>=0||release||pcDone){
     if(release)centerNote("PHONE_PROFILE_RELEASED");
     if(pcDone)centerNote("PC_PROFILE_RELEASED");
     logical(concat(number(1,4),bytes(5,number(1,15001))),true);
     close();return;
    }
    byte[] packet=profile.tick(now/1000000L);
    if(packet!=null&&stillActive()){
     event(packet);
     centerNote(packet[0]==5?"INBOUND_POWER_UPDATE":packet[0]==2?"INBOUND_POWER_QUERY":
         packet[0]==6?"PHONE_LOCATE_NOTIFY":"INBOUND_FIND_REQUEST");
    }
    return;
   }
   if(synergy!=null){synergy.pollReturn();return;}
   if(inbox==null){
    if(now-deadline>=0){
     if(phoneProfile()&&acked&&pair!=null&&pair.ready()){
      if(inlineAccepted&&media!=null)
       centerNote(media.associated()?"PHONE_WAIT_ACK":media.peerDatagramSeen()?
           "PHONE_NO_VALID_ASSOCIATION":"PHONE_NO_MEDIA_DATAGRAM");
      logical(concat(number(1,4),bytes(5,number(1,15001))),true);
      centerNote("PHONE_ASSOCIATION_TIMEOUT");
      close();
     }else if(!keyboard()&&pair!=null&&pair.ready()){
      // Accepted medium-32 request but no group invitation followed.
      if(endPendingJoin(active,true))return;
      missingOffer();
      close();
     }else fail();
    }
    return;
   }
   byte[] next;while((next=inbox.poll())!=null)event(next);
   if(inbox.done()&&(media==null||media.drained())&&(secondary==null||secondary.drained())){
    // done() is published after the last queue insertion. No additional
    // message can be sent after the transport's drain check.
    // Only a drained receipt can hand off. A timeout, remote close, or
    // grant change discards the hello. Never inherit child authentication.
    handoffFileHello(active,true);
   }
  }catch(Exception e){
   String phase=displayPhase!=null?displayPhase:media!=null?media.failureStage():"SOCKET_END";
   pcFileNote("PC_"+phase);
   if(inputStopRequested()){endInput(now);return;}
   displayFailure(phase,e);
   if(center())centerNote(media==null?"INBOUND_POLL_FAILED":media.failureStage());
   fail();
  }
 }
 boolean handle(byte[] frame,LyraChannel.Receiver active){return handle(frame,active,false);}
 private boolean handle(byte[] frame,LyraChannel.Receiver active,boolean candidate){
  if(frame.length<5)return false;
  int type=(frame[0]&255)>>>3;
  if(type==4||type==5){
   if((frame[4]&255)==1)return false;
   if(displayClosing)return true;
   if(gate!=null&&gate==select(active,service)&&(frame[4]&255)==LOCAL){
    if(join!=null&&(!attached||!candidate))return true;
    try{
     check(stillActive()&&pair.ready()&&accepted);
     // Same rejection as the parent LyraChannel: never let a clear SDK
     // frame dispatch commands or cancel a protected QuickConnect socket.
     if(type==5&&frame.length>6&&frame[5]==0&&pcQuickPort()){
      pcFileNote("PC_CLEAR_SDK_DROPPED");
      displayNote("CLEAR_SDK_REJECTED");centerNote("INBOUND_CLEAR_SDK_REJECTED");
      return true;
     }
     check(type==4||(frame.length>6&&frame[5]!=0));
     byte[] decrypted=receivedPayload(frame,pair);
     try{proxy(decrypted,type==5&&frame[5]==1);}finally{Arrays.fill(decrypted,(byte)0);}
    }catch(Exception e){
     pcFileNote(e instanceof java.security.GeneralSecurityException?"PC_FRAME_AUTH_END":"PC_FRAME_FORMAT_END");
     displayFailure("FRAME_END",e);
     centerNote(e instanceof java.security.GeneralSecurityException?"INBOUND_FRAME_AUTH_END":"INBOUND_FRAME_FORMAT_END");
     fail();
    }
   }
   return true;
  }
  if(type!=2||frame[0]!=17)return false;
  try{
   Map<Integer,Object> meta=fields((byte[])fields((byte[])fields(Arrays.copyOfRange(frame,4,frame.length)).get(2)).get(1));
   long id=value(meta,3);if(id==Integer.toUnsignedLong(parentId) || id==0)return false;
   if(displayClosing)return true;
   if(active==null||!active.active()||!parent.ready()){
    if(detached!=null)clearDetached();
    return true;
   }
   int from=(int)value(meta,1),to=(int)value(meta,2);
   boolean encrypted=value(meta,4)==1;
   if(!candidate&&!encrypted&&to==0&&from>=1&&from<=255&&id!=full&&id>0&&id<=0xffffffffL&&
      gate instanceof ExpressInbox.Gate&&gate==select(active,service)&&(inbox!=null||pendingFileJoin())){
    if(stillActive()&&meta.get(5) instanceof byte[]&&
       (inbox!=null?inbox.awaitingReceiptAck():((ExpressInbox.Gate)gate).allowRetryHello()))
     rememberFileHello(frame,(byte[])meta.get(5));
    return true;
   }
   byte[] body=(byte[])meta.get(5);
   // The manager sometimes reissues a request with a different logical id
   // when it abandons transport selection. Never replace a granted channel.
   boolean replace=gate!=null&&gate==select(active,service)&&id!=full&&!accepted&&held==null&&pair!=null&&pair.ready()&&
       !encrypted&&to==0&&System.nanoTime()-deadline>=-7000000000L;
   if(gate==null||replace){
    if(encrypted||to!=0||from<1||from>255||id<1||id>0xffffffffL)return true;
    Map<Integer,Object> inner=fields(body);if(value(inner,1)!=5)return true;
    Map<Integer,Object> sync=fields((byte[])inner.get(6));
    String requested=new String((byte[])sync.get(4),StandardCharsets.UTF_8);
    active=select(active,requested);
    if(active==null||!active.active()||!supports(active,requested))return true;
    if(profileSlot(LOCAL)!=(active instanceof CenterChannel))return true;
    if(detached!=null){
     if(!candidate&&active==detachedOwner&&requested.equals(service)&&detachedOwner.directEnabled()){
      if(id!=detachedId)rememberFileHello(frame,body);
      return true;
     }
     clearDetached();
    }
    if(replace)close();
    gate=active;service=requested;remote=from;full=id;stage("验证电脑请求");
    if(center())android.util.Log.i("TabletCenter","INBOUND_HELLO");
    pair=parent.inbound();deadline=System.nanoTime()+30000000000L;
    byte[] response=concat(number(1,10000),number(2,16),text(4,service),bytes(5,parent.accountFeature()));
    logical(concat(number(1,5),bytes(6,response)),false);
    if(value(sync,3)==0 && sync.get(8) instanceof byte[]){
     byte[] cache=(byte[])sync.get(8);if(cache.length==0)return true;
     Map<Integer,Object> msg=fields(cache);
     if(value(msg,1)==6)authenticate(msg);
     else if(value(msg,1)==1&&!keyboard()&&!directEnabled())quick=cache;
    }
    return true;
   }
   if(select(active,service)!=gate||id!=full||from!=remote||to!=LOCAL||candidate!=attached)return true;
   if(!encrypted){
    Map<Integer,Object> msg=fields(body);
    if(value(msg,1)==6&&!pair.ready())authenticate(msg);
    return true;
   }
   check(pair.ready());
   Map<Integer,Object> msg=fields(pair.decrypt(body));
   switch((int)value(msg,1)){
    case 1: request(msg,true);break;
    case 7: if(join!=null)upgrade((byte[])msg.get(8));break;
    case 3: check(accepted);acked=true;centerNote("INBOUND_ACK");if(join!=null){upgrade((byte[])msg.get(8));break;}if(media==null)stage(keyboard()?"等待电脑键鼠通道":"等待电脑文件通道");break;
    case 4:
     if(screen()!=null)displayPeerClosed=true;
     pcFileNote("PC_REMOTE_RELEASE");
     centerNote("INBOUND_PEER_CLOSE");
     if(handheld())trace(ExpressInbox.Stage.MOBILE_CLOSE);
     if(directEnabled() && msg.get(5) instanceof byte[]){
      long code=value(fields((byte[])msg.get(5)),1);
      if(code>=-0x80000000L&&code<=0xffffffffL)android.util.Log.w("TabletDirect","peer status "+code);
     }
     if(keyboard())stage("电脑结束了连接");else if(inbox==null)missingOffer();
     close();break;
    default: break;
   }
  }catch(Exception e){
   pcFileNote("PC_LOGICAL_END");
   displayFailure("LOGICAL_END",e);
   centerNote(e instanceof java.security.GeneralSecurityException?"INBOUND_LOGICAL_AUTH_END":"INBOUND_LOGICAL_FORMAT_END");
   fail();
  }
  return true;
 }
 private void authenticate(Map<Integer,Object> msg)throws Exception{
  Map<Integer,Object> exchange=fields((byte[])msg.get(7));
  stage("设备证书握手");
  byte[] result=pair.step((byte[])exchange.get(2));
  logical(concat(number(1,6),bytes(7,concat(number(1,value(exchange,1)),bytes(2,result)))),false);
  if(pair.ready()){
   // PC can abandon a child after authentication, without a close frame,
   // when its transport selection fails. Do not occupy the slot for 30s.
   deadline=System.nanoTime()+10000000000L;
   stage(keyboard()?"已验证电脑身份，等待协同请求":"已验证电脑身份，等待文件请求");
   trace(ExpressInbox.Stage.VERIFIED);
   if(center())android.util.Log.i("TabletCenter","INBOUND_VERIFIED");
   byte[] req=pair.takeEmbedded();
   boolean protectedRequest=req!=null;
   if(req==null&&!keyboard())req=quick;
   quick=null;
   if(req!=null)try{
    if(req.length>0)request(fields(req),protectedRequest);
   }finally{Arrays.fill(req,(byte)0);}
  }
 }
 // Android reports group formation on a different thread from LAN delivery.
 // A new hello is never an instruction to abort a healthy join. Only a
 // terminal local failure/timeout can hand off to this waiting handshake.
 private boolean pendingFileJoin(){
  return gate instanceof ExpressInbox.Gate&&!keyboard()&&!center()&&accepted&&
     join!=null&&!attached&&secondary==null&&media==null&&inbox==null&&
     proxy==0&&pair!=null&&pair.ready();
 }
 private boolean endPendingJoin(LyraChannel.Receiver active,boolean timeout){
  if(!pendingFileJoin()||gate!=select(active,service)||!stillActive()||!directEnabled())return false;
  ExpressInbox.Gate files=(ExpressInbox.Gate)gate;
  boolean mobile=files.handheld(),sent=false,releaseComplete=false;
  try{
   trace(mobile?(timeout?ExpressInbox.Stage.MOBILE_JOIN_TIMEOUT:ExpressInbox.Stage.MOBILE_JOIN_FAILED):
                (timeout?ExpressInbox.Stage.PC_JOIN_TIMEOUT:ExpressInbox.Stage.PC_JOIN_FAILED));
   try{
    logical(concat(number(1,4),bytes(5,number(1,15001))),true);
    sent=true;
   }catch(Exception ignored){ /* Never keep the lease if the parent has gone away. */ }
   trace(mobile?(sent?ExpressInbox.Stage.MOBILE_JOIN_RELEASE_SENT:ExpressInbox.Stage.MOBILE_JOIN_RELEASE_FAILED):
                (sent?ExpressInbox.Stage.PC_JOIN_RELEASE_SENT:ExpressInbox.Stage.PC_JOIN_RELEASE_FAILED));
   if(stillActive())files.directUnavailable();
   releaseComplete=sent;
  }finally{
   if(releaseComplete)handoffFileHello(active,false);
   else close();
  }
  return true;
 }
 // Two terminal states permit a waiting hello: a fully drained receipt or
 // a failed pre-file join that notified the sender. In both cases retire
 // the child and all its keys before starting a NEW authentication.
 private void handoffFileHello(LyraChannel.Receiver active,boolean drained){
  byte[] waiting=nextFileHello;
  LyraChannel.Receiver previous=gate;
  String previousService=service;
  long until=nextFileUntil;
  nextFileHello=null;
  try{
   close(drained);
   if(waiting==null||gate!=null||System.nanoTime()-until>=0||!parent.ready()||
      previous!=select(active,previousService)||!previous.active())return;
   if(!drained){
    ExpressInbox.Gate files=(ExpressInbox.Gate)previous;
    if(!files.allowRetryHello())return;
    files.stage(ExpressInbox.Stage.FILE_RETRY_HELLO);
   }
   handle(waiting,previous,false);
  }finally{if(waiting!=null)Arrays.fill(waiting,(byte)0);}
 }
 private void missingOffer(){
  if(center())return;
  if(!stillActive())return;
  if(keyboard()){stage("键鼠连接超时");return;}
  ExpressInbox.Gate files=(ExpressInbox.Gate)gate;
  if(files.handheld())trace(!accepted?ExpressInbox.Stage.MOBILE_NO_REQUEST:ExpressInbox.Stage.MOBILE_NO_PORT);
  if(join!=null){
   trace(ExpressInbox.Stage.DIRECT_ENDED_BEFORE_OFFER);
   stage("直连未完成 · "+step);
  }
  else if(!accepted)files.noOffer();
  else files.noLane(media!=null);
 }
 // Protobuf may encode an absent optional field as a zero-length blob.
 // No direct upgrades or routing attachments are supported on this service.
 static boolean profileTransport(long medium,Object extra){
  return (medium==0||medium==128||medium==256||medium==384)&&
     (extra==null||extra instanceof byte[]&&((byte[])extra).length==0);
 }
 private void request(Map<Integer,Object> msg,boolean protectedRequest)throws Exception{
  check(pair.ready()&&value(msg,1)==1&&stillActive());
  byte[] raw=(byte[])msg.get(2);
  byte[] digest=protectedRequest?java.security.MessageDigest.getInstance("SHA-256").digest(raw):null;
  if(held!=null&&!accepted){
   // Ignore only an exact retransmission while the OS devices are starting.
   check(keyDirect&&digest!=null&&acceptedRequest!=null&&java.security.MessageDigest.isEqual(digest,acceptedRequest));
   return;
  }
  // The sender can resend ServiceRequest before seeing our acceptance.
  // Only repeat an authenticated, identical file request, without renewing
  // its deadline, re-approving files or allocating another endpoint.
  if(accepted){
   check(digest!=null&&acceptedRequest!=null&&java.security.MessageDigest.isEqual(digest,acceptedRequest));
   if(keyboard())check(keyDirect&&consent instanceof SynergyProtocol.DirectGate);
   if(inbox!=null||synergy!=null)return;
  }
  check(System.nanoTime()-deadline<0);
  Map<Integer,Object> req=fields(raw);
  check(Arrays.equals((byte[])req.get(2),service.getBytes(StandardCharsets.UTF_8)));
  // A medium=32 preference and an inline SDK port request may coexist.
  // Default stays on LAN. Never initiate a join from a plaintext cached request.
  long medium=value(req,6);
  if(protectedRequest&&!accepted&&gate instanceof SynergyProtocol.Invitation&&
     foreground()==null&&((SynergyProtocol.Invitation)gate).afterDisplay()){
   // Do not reinterpret an immediate retry of pcmanager:synergy as a
   // keyboard invitation. An explicitly armed foreground gate wins.
   android.util.Log.i("TabletDisplay","AUTO_RETRY_DECLINED");
   try{logical(concat(number(1,4),bytes(5,number(1,15001))),true);}
   finally{close();}
   return;
  }
  if(center()){
   android.util.Log.i("TabletCenter",protectedRequest?"INBOUND_REQUEST":"INBOUND_UNPROTECTED");
   check(protectedRequest&&profileSlot(LOCAL)&&ExpressInbox.allowedLink(localIp,peerIp));
   centerNote(medium>=0&&medium<=1024?"INBOUND_LINK_"+medium:"INBOUND_LINK_OTHER");
   if(msg.containsKey(8))centerNote(profileTransport(0,msg.get(8))?"INBOUND_EMPTY":"INBOUND_ATTACHMENT");
   check(profileTransport(medium,msg.get(8)));
   if(accepted){sendAcceptance();return;}
   if(req.get(3) instanceof byte[]){
    byte[] info=(byte[])req.get(3);
    centerNote("INBOUND_METADATA");
    try{inlinePort=SdkFileLane.profileRequest(info,full);}
    catch(SdkFileLane.PortError e){
     switch(e.reason){
      case SdkFileLane.PortError.SESSION_MISMATCH:centerNote("INBOUND_PORT_MISMATCH");break;
      case "端口参数缺失":centerNote("INBOUND_PORT_MISSING");break;
      case "端口参数长度":centerNote("INBOUND_PORT_SIZE");break;
      case "端口请求长度":centerNote("INBOUND_PORT_OVERSIZE");break;
      case "协议版本":centerNote("INBOUND_PORT_VERSION");break;
      case "请求编号":centerNote("INBOUND_PORT_ID");break;
      default:centerNote("INBOUND_PORT_INVALID");
     }
     throw e;
    }
    finally{Arrays.fill(info,(byte)0);}
   }
   centerNote(inlinePort==null?"INBOUND_NO_PORT":"INBOUND_INLINE");
   acceptedRequest=digest;acceptRequest();centerNote("INBOUND_ACCEPTED");return;
  }
  if(!accepted&&keyboard()&&medium==32){
   check(protectedRequest&&ExpressInbox.allowedLink(localIp,peerIp));
   keyDirect=true;
   if(msg.containsKey(8)){
    check(msg.get(8) instanceof byte[]&&((byte[])msg.get(8)).length<=8192);
    keyAttachment=((byte[])msg.get(8)).clone();
   }
  }
  boolean lanFallback=medium==32&&!keyboard()&&ExpressInbox.allowedLink(localIp,peerIp);
  if(!keyboard()&&protectedRequest&&!accepted&&((ExpressInbox.Gate)gate).handheld())
   trace(lanFallback?ExpressInbox.Stage.MOBILE_DIRECT_REQUEST:ExpressInbox.Stage.MOBILE_LAN_REQUEST);
  if(lanFallback&&protectedRequest&&!accepted){
   join=((ExpressInbox.Gate)gate).direct();
   if(join==null&&((ExpressInbox.Gate)gate).handheld()&&!directEnabled())
    trace(ExpressInbox.Stage.MOBILE_DIRECT_DISABLED);
   if(join!=null){
    stage("解析电脑直连角色");
    int wlanChannel=link==null?0:link.wlanChannel(localIp);
    query=DirectUpgrade.query((byte[])msg.get(8),wlanChannel);
    android.util.Log.w("TabletDirect","reported WLAN channel="+wlanChannel);
    stage("已匹配直连角色");
    lanFallback=false;
   }
  }
  if(accepted&&join!=null){
   // The authenticated request body was matched above. Its outer attachment
   // may now be the first real group offer, not the original role query.
   // A repeat must neither allocate another Join nor reset a running one.
   if(!attached){
    sendAcceptance();
    if(offer==null)upgrade((byte[])msg.get(8));
   }
   return;
  }
  if(protectedRequest&&req.get(3) instanceof byte[]&&
     (!req.containsKey(6)||medium==128||medium==256||medium==384||lanFallback||join!=null||keyDirect)){
   byte[] info=(byte[])req.get(3);
   if(join!=null)stage("核对电脑文件端口");
   try{
    inlinePort=SdkFileLane.inlineRequest(info,full,join!=null||keyDirect?portBinding:null);
    if(portBinding.portId(full)!=full)stage("等待直连复核端口");
   }
   catch(IOException malformed){
    // For direct, the inline hint is optional. It must never authorize a
    // socket on the original carrier. Continue only with a fresh encrypted
    // port request on the verified secondary if the hint cannot be used.
    if(join==null&&!keyDirect)throw malformed;
    clearInline();
    android.util.Log.w("TabletDirect","预告未绑定："+(malformed instanceof SdkFileLane.PortError?
      ((SdkFileLane.PortError)malformed).reason:"预告结构"));
   }finally{Arrays.fill(info,(byte)0);}
  }
  if(accepted){
   try{
    sendAcceptance();
    if(inlinePort!=null){check(media!=null&&inlineAccepted);respondPort(inlinePort);}
   }finally{clearInline();}
   return;
  }
  acceptedRequest=digest;
  if(lanFallback&&inlinePort!=null)trace(ExpressInbox.Stage.LAN_ONLY_INLINE);
  if(keyboard()){
   SynergyProtocol.Gate current=foreground();
   if(current==null||!current.active()||current.request()!=null){
    check(gate instanceof SynergyProtocol.Invitation);
    deadline=System.nanoTime()+20000000000L;
    held=new SynergyProtocol.Request(deadline);
    ((SynergyProtocol.Invitation)gate).pending(held);
    stage("等待平板前台确认");
    return;
   }
   consent=current;
  }
  acceptRequest();
  if(join!=null&&!keyDirect)upgrade((byte[])msg.get(8));
 }
 private void sendAcceptance()throws Exception{
  check(stillActive()&&(!keyboard()||consent!=null));
  byte[] user=concat(number(1,2),text(2,app),number(6,1));
  logical(concat(number(1,2),bytes(3,concat(bytes(2,user),number(3,1))),query==null?new byte[0]:bytes(8,query)),true);
 }
 private void acceptRequest()throws Exception{
  if(consent instanceof SynergyProtocol.SystemPad){
   SynergyProtocol.SystemPad pad=(SynergyProtocol.SystemPad)consent;
   displayOffered=keyDirect&&pad.backgroundDisplay()!=null;
   check(displayOffered||pad.inputAllowed());
  }
  if(screen()!=null){
   check(keyDirect);
   displayNote("DIRECT_REQUEST");
   displayNote(inlinePort!=null?"INLINE":portBinding.portId(full)!=full?"SPLIT":"NO_INLINE");
  }
  if(keyDirect){
   check(pair.ready()&&stillActive()&&consent instanceof SynergyProtocol.DirectGate&&
       consent==foreground()&&consent.active()&&join==null&&!accepted);
   join=((SynergyProtocol.DirectGate)consent).direct();
   check(join!=null);
   query=DirectUpgrade.query(keyAttachment,link==null?0:link.wlanChannel(localIp));
  }
  if(join!=null)stage("回复电脑直连协商");
  sendAcceptance();
  accepted=true;deadline=System.nanoTime()+30000000000L;stage(keyboard()?"等待协同服务确认":"等待互传服务确认");
  trace(ExpressInbox.Stage.ACCEPTED);
  if(join!=null){
   trace(ExpressInbox.Stage.DIRECT_WAIT_INVITE);
   stage("等待电脑建立直连");
   if(keyDirect)try{upgrade(keyAttachment);}finally{clearKeyAttachment();}
   return;
  }
  // Peers using QuickConnect can wait for the SDK response without
  // sending a separate logical ACK. Still require a foreground grant.
  if(inlinePort!=null){
   try{
    respondPort(inlinePort);
    inlineAccepted=true;
   }finally{clearInline();}
  }
 }
 private void respondPort(byte[] packet)throws Exception{
  if(center()){
   // Android can send an SDK retry immediately after acknowledging the
   // inline response. Only the original session, ID and key may be reused.
   check(!attached&&pair.ready()&&stillActive());
   byte[] normalized=null;
   try{
    normalized=SdkFileLane.directRequest(packet,full);
    byte[] digest=java.security.MessageDigest.getInstance("SHA-256").digest(normalized);
    if(profilePortHash!=null&&!java.security.MessageDigest.isEqual(profilePortHash,digest)){
     check(media!=null&&inlineAccepted&&acked&&!rejectedDuplicate);
     rejectedDuplicate=true;
     centerNote("INBOUND_CONFLICT_DROPPED");
     return;
    }
    openPort(normalized);
    if(profilePortHash!=null)centerNote("INBOUND_PORT_REUSED");
    profilePortHash=digest;
   }catch(SdkFileLane.PortError error){
    if(!SdkFileLane.PortError.SESSION_MISMATCH.equals(error.reason)||media==null||
        !inlineAccepted||!acked||profilePortHash==null||rejectedDuplicate)throw error;
    rejectedDuplicate=true;
    centerNote("INBOUND_STALE_DROPPED");
   }finally{if(normalized!=null)Arrays.fill(normalized,(byte)0);}
   return;
  }
  if(attached){
   byte[] canonical=null;
   try{
    step="直连端口格式";
    try{
     canonical=portBinding.confirm(packet,full);
    }catch(SdkFileLane.PortError conflict){
     // A second request may race the already answered encrypted inline
     // request. Discard one conflicting duplicate, without answering it,
     // changing the original port/key, or extending its deadline.
     if(media==null||!inlineAccepted||!acked||rejectedDuplicate||!stillActive()||
        !pair.ready()||!SdkFileLane.PortError.SESSION_MISMATCH.equals(conflict.reason))throw conflict;
     rejectedDuplicate=true;
     stage("已拒绝冲突重发，等待原数据通道");
     return;
    }
    displayNote(media==null?"PORT_VERIFIED":"PORT_REPEAT");
    openPort(canonical);
   }catch(SdkFileLane.PortError e){
    step=e.reason;
    throw e;
   }finally{if(canonical!=null)Arrays.fill(canonical,(byte)0);}
  }else{
   byte[] normalized=null;
   try{
    normalized=SdkFileLane.directRequest(packet,full);
    byte[] digest=java.security.MessageDigest.getInstance("SHA-256").digest(normalized);
    if(profilePortHash!=null&&!java.security.MessageDigest.isEqual(profilePortHash,digest)){
     check(media!=null&&inlineAccepted&&acked&&!rejectedDuplicate);
     rejectedDuplicate=true;
     stage("已忽略冲突端口重发，等待原数据通道");
     return;
    }
    openPort(normalized);
    profilePortHash=digest;
   }catch(SdkFileLane.PortError conflict){
    if(media==null||!inlineAccepted||!acked||profilePortHash==null||rejectedDuplicate||!stillActive()||
       !pair.ready()||!SdkFileLane.PortError.SESSION_MISMATCH.equals(conflict.reason))throw conflict;
    rejectedDuplicate=true;
    stage("已忽略重复端口请求，等待原数据通道");
   }finally{if(normalized!=null)Arrays.fill(normalized,(byte)0);}
  }
 }
 private void openPort(byte[] packet)throws Exception{
  if(attached)step="端口授权状态";
  check(accepted&&pair.ready()&&proxy==0&&stillActive()&&(!keyboard()||consent!=null));
  if(attached)step="直连地址校验";
  check(ExpressInbox.allowedLink(local(),peer()));
  boolean fresh=media==null;
  if(fresh){
   check(inbox==null&&synergy==null);
   if(attached)step="绑定直连端口";
   media=link.new ReceiveSocket(local(),peer());
   if(center()&&((CenterChannel)gate).desktop())media.guardProfile();
  }
  if(attached)step="端口应答校验";
  byte[] response=attached&&portBinding.portId(full)!=full?
    media.replyBound(packet,full,portBinding):media.reply(packet,full);
  check(stillActive());
  if(attached)step="发送端口应答";
  send(sdkReply(pair,remote,response));
  displayNote("PORT_REPLIED");
  if(fresh){
   // Single deadline from the original inline answer. Match the OS 4
   // server port timer budget, not the lifetime of a later retry.
   boolean phoneInline=inlinePort!=null&&phoneProfile();
   deadline=System.nanoTime()+(phoneInline?15_000_000_000L:30_000_000_000L);
   if(phoneInline)centerNote("PHONE_INLINE_ANSWERED");
   stage(attached?"等待直连数据通道":"等待局域网数据通道");
   trace(ExpressInbox.Stage.PORT_REPLIED);
  }
 }
 private void proxy(byte[] p,boolean sdk)throws Exception{
  // OS 4 ChannelServerHandler dispatches on byte 2 of the 16-byte
  // control header. QuickConnect already delivered the port request;
  // drop this class before parsing another request, never respond twice.
  if(p.length>=16&&p[2]==2&&pcQuickPort()){
   pcFileNote("PC_QUICK_PORT_SKIPPED");
   displayNote("QUICK_PORT_SKIPPED");centerNote("INBOUND_QUICK_PORT_SKIPPED");
   return;
  }
  if(p.length<16||p[0]!=16||p[3]!=16||(ByteBuffer.wrap(p,4,2).getShort()&65535)!=p.length){
   displayNote(p.length<16?"SHORT_CONTROL":p[0]!=16?"HEADER_VERSION":p[3]!=16?"HEADER_SIZE":"HEADER_LENGTH");
   throw new IOException("控制通道封包无效");
  }
  int kind=p[2]&255;
  // Some phone clients send a regular port request just after the
  // logical ACK. Only replay the SAME reply once on an exact retry.
  // Never negotiate a new port or reset the original association timer.
  if(kind==2&&sdk&&inlineAccepted&&media!=null&&phoneProfile()){
   if(!acked||centerReady||media.associated()||phoneRetryChecked||
      profilePortHash==null||!stillActive()||!pair.ready()||System.nanoTime()>=deadline)return;
   phoneRetryChecked=true;
   byte[] retry;
   try{retry=SdkFileLane.directRequest(p,full);}
   catch(SdkFileLane.PortError error){
    centerNote(SdkFileLane.PortError.SESSION_MISMATCH.equals(error.reason)?
        "PHONE_RETRY_OTHER_SESSION":"PHONE_RETRY_INVALID");
    return;
   }catch(IOException|IllegalArgumentException malformed){
    centerNote("PHONE_RETRY_INVALID");return;
   }
   try{
    byte[] digest=java.security.MessageDigest.getInstance("SHA-256").digest(retry);
    if(!java.security.MessageDigest.isEqual(profilePortHash,digest)){
     centerNote("PHONE_RETRY_CONFLICT");return;
    }
    openPort(retry);
    centerNote("PHONE_SAME_PORT_REPLIED");
   }finally{Arrays.fill(retry,(byte)0);}
   return;
  }
  if(center()&&!centerReady)centerNote("INBOUND_KIND_"+kind);
  if(screen()!=null&&synergy==null)
   displayNote(kind==2?"PORT_REQUEST":kind==5?"PROXY_REQUEST":kind==1?"EARLY_DATA":"OTHER_CONTROL");
  if(kind==7){
   pcFileNote("PC_REMOTE_CLOSE");
   if(screen()!=null)displayPeerClosed=true;
   if(keyboard())stage("电脑关闭了通道");close();return;
  }
  if(kind!=1)stage(keyboard()?"协商传输方式":"文件通道 "+kind);
  if(kind==2){
   if(attached)step="端口消息类型";
   check(sdk&&(acked||inlineAccepted));
   respondPort(p);
  }else if(kind==5&&!centerReady&&inbox==null&&media==null&&synergy==null){
   check(pair.ready()&&accepted&&(!(keyboard())||acked));
   Map<Integer,Object> f=fields(Arrays.copyOfRange(p,16,p.length));
   check(value(f,1)>0&&value(f,1)<=0x7fffffff);
   proxy=(int)value(f,1);
   data(channelFrame(6,concat(number(1,proxy),number(2,1),number(3,0))));
   startTransfer();
  }else if(kind==1){
   check(media==null&&(centerReady||inbox!=null||synergy!=null)&&p.length>=28);
   if(keyboard()||center())check(ByteBuffer.wrap(p,16,4).getInt()==1);
   byte[] body=proxyParts.accept(p,pair.ready()&&accepted,System.nanoTime()/1000000L);
   if(body!=null)deliver(body);
  }
 }
 // The PC-initiated PadShare is owned by this networking thread, not by
 // Session.channel. Only drain control/ACKs once input consent is gone.
 private void endInput(long now){
  if(displayClosing)return;
  inputClosing=displayClosing=true;
  if(!accepted||pair==null||!pair.ready()){close();return;}
  try{
   synergy.exitInput();
   displayNote("EXIT_SENT");
   if(media!=null){
    media.ignoreLateDisplayData();
    displayExitPending=!media.drained();
   }
  }catch(Exception ignored){displayNote("EXIT_DISCONNECTED");}
  if(displayExitPending)displayDrainUntil=now+850_000_000L;
  else releaseAfterExit(now);
 }
 // SinkPCView.Q reports CAST_EXIT even on a source-initiated stop. This
 // application state is distinct from the authenticated Lyra child release.
 private void beginDisplayEnd(){
  displayClosing=true;
  boolean peerExit=synergy!=null&&synergy.displayEnded();
  if(!peerExit&&!displayNotified){
   displayNotified=true;
   screen().stopped("电脑投屏通道已断开");
  }
  if(displayPeerClosed||!accepted||pair==null||!pair.ready()||synergy==null||!attached)return;
  try{
   event(PcProjection.exit());
   displayNote("EXIT_SENT");
   if(media!=null){
    media.ignoreLateDisplayData();
    displayExitPending=!media.drained();
    displayExitAcked=!displayExitPending;
   }
  }catch(Exception ignored){displayNote("EXIT_DISCONNECTED");}
  if(screen().videoOpen())displayExitPending=true;
 }
 private boolean releaseDisplay(){
  displayExitPending=false;
  if(displayPeerClosed||!accepted||pair==null||!pair.ready())return false;
  try{
   logical(concat(number(1,4),bytes(5,number(1,15001))),true);
   displayNote("RELEASE_SENT");
   return attached&&secondary!=null;
  }catch(Exception ignored){displayNote("RELEASE_DISCONNECTED");return false;}
 }
 private void endDisplay(long now){
  if(displayClosing)return;
  beginDisplayEnd();
  // The PC may tear down its SDK socket as soon as it sees the logical
  // release. Allow one 350 ms retransmission before sending that release.
  if(displayExitPending)displayDrainUntil=now+(screen().videoOpen()?1_050_000_000L:650_000_000L);
  else releaseAfterExit(now);
 }
 private void releaseAfterExit(long now){
  if(media!=null){media.close();media=null;}
  if(releaseDisplay())displayDrainUntil=now+650_000_000L;
  else close();
 }
 @Override public void close(){close(false);}
 private void close(boolean drained){
  proxyParts.clear();
  clearDetached();
  // Do not run permission callbacks in the teardown path. Enforce them
  // when a new hello arrives and again before dispatching it.
  if(!drained&&inbox!=null&&pcFileDirect()){
   detached=inbox.committingWindow();
   if(detached!=null){detachedOwner=(ExpressInbox.Gate)gate;detachedId=full;}
  }
  if(profile!=null)profile.closeInbound();
  centerReady=false;profile=null;
  if(link!=null&&synergy!=null)link.inputWait(null);
  if(screen()!=null){
   // The parent itself is closing: best effort, no further polling.
   if(!displayClosing){beginDisplayEnd();releaseDisplay();}
   else if(displayExitPending)releaseDisplay();
  }else if(synergy!=null)try{synergy.returnMouse();}catch(Exception ignored){}
  if(consent instanceof SynergyProtocol.SystemPad)((SynergyProtocol.SystemPad)consent).ended();
  if(inbox!=null)inbox.transportClosed(drained);if(pair!=null)pair.clear();
  if(media!=null)media.close();media=null;proxy=0;
  if(secondary!=null)secondary.close();secondary=null;directLocal=null;
  if(join!=null){
   join.close();
   // A UI observer must not prevent teardown of this child.
   try{trace(ExpressInbox.Stage.DIRECT_RETIRED);}catch(RuntimeException ignored){}
  }
  join=null;query=null;offer=null;introduced=attached=false;
  portBinding.close();clearInline();clearKeyAttachment();keyDirect=false;
  inlineAccepted=false;phoneRetryChecked=false;rejectedDuplicate=false;acceptedRequest=null;
  profilePortHash=null;
  if(held!=null)held.dismiss();held=null;
  displayOffered=false;
  consent=null;synergy=null;gate=null;pair=null;inbox=null;full=0;accepted=acked=false;quick=null;
  displayClosing=displayNotified=displayPeerClosed=displayExitPending=displayExitAcked=inputClosing=false;displayDrainUntil=0;
 }
}
