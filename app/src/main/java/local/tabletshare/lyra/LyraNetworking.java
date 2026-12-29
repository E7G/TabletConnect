// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Map;
import static local.tabletshare.lyra.LyraProtocol.*;

/** Authenticated continuity device/service synchronization (networking module 0). */
public final class LyraNetworking {
 private LyraNetworking(){}
 public static boolean syncAccepted(byte[] payload){
  if(payload.length<2||payload[0]!=0)return false;
  Map<Integer,Object> outer=fields(Arrays.copyOfRange(payload,1,payload.length));
  if(!Long.valueOf(2).equals(outer.get(1))||!(outer.get(6) instanceof byte[]))return false;
  Map<Integer,Object> reply=fields((byte[])outer.get(6));
  if(!Long.valueOf(0).equals(reply.getOrDefault(1,0L)))throw new IllegalArgumentException("对端拒绝设备同步");
  return reply.get(3) instanceof byte[];
 }
 // The encrypted response must agree with the peer certificate, not only the mDNS label.
 public static boolean peerAccepted(byte[] payload,int type,String fullId,String uid)throws Exception{
  if(!syncAccepted(payload))return false;
  Map<Integer,Object> outer=fields(Arrays.copyOfRange(payload,1,payload.length));
  Map<Integer,Object> reply=fields((byte[])outer.get(6));
  return verifyDevice((byte[])reply.get(3),type,fullId,uid);
 }
 // Phone and PC can initiate a sync on the same authenticated channel.
 // A sync request must not be counted as an ACK for our own announcement.
 public static byte[] respondToSync(byte[] payload,int type,String fullId,String uid,byte[] ours)throws Exception{
  if(ours==null||payload.length<2||payload[0]!=0)return null;
  Map<Integer,Object> outer=fields(Arrays.copyOfRange(payload,1,payload.length));
  if(!Long.valueOf(1).equals(outer.get(1))||!(outer.get(5) instanceof byte[]))return null;
  Map<Integer,Object> sync=fields((byte[])outer.get(5));
  if(!(sync.get(2) instanceof byte[]))return null;
  verifyDevice((byte[])sync.get(2),type,fullId,uid);
  Map<Integer,Object> request=fields(Arrays.copyOfRange(ours,1,ours.length));
  byte[] device=(byte[])fields((byte[])request.get(5)).get(2);
  return concat(new byte[]{0},number(1,2),bytes(6,concat(number(2,1),bytes(3,device))));
 }
 // Device.services (14) is repeated. Generic fields() retains only the last
 // instance. Collect all rows, but never render untrusted remote strings.
 static String serviceNames(byte[] dev){
  java.util.Set<String> found=new java.util.LinkedHashSet<>();
  java.util.List<byte[]> rows=new java.util.ArrayList<>();
  LyraProtocol.fields(dev,14,rows);
  for(byte[] row:rows){
   Map<Integer,Object> f=fields(row);
   if(!(f.get(1) instanceof byte[])||!(f.get(2) instanceof byte[]))continue;
   String service=new String((byte[])f.get(1),StandardCharsets.US_ASCII);
   String app=new String((byte[])f.get(2),StandardCharsets.US_ASCII);
   if(!"pcmanager".equals(app)&&!"com.xiaomi.hyperConnect".equals(app)&&!"com.milink.service".equals(app))continue;
   switch(service){
    case "universalClipboard":found.add("剪贴板");break;
    case "miLyraShare":case "miLyraShareTransfer":found.add("互传");break;
    case "synergy":found.add("键鼠");break;
    case "FusionDevice":found.add("融合设备");break;
   }
  }
  return String.join("、",found);
 }
 /** Call for an authenticated PC's sync request or successful response. This
  * lists announcements only, never turns on sharing or authorizes input. */
 public static String computerServices(byte[] payload,int type,String fullId,String uid)throws Exception{
  if((type!=4&&type!=14&&type!=21)||payload.length<2||payload[0]!=0)return "";
  Map<Integer,Object> f=fields(Arrays.copyOfRange(payload,1,payload.length));
  boolean ack=Long.valueOf(2).equals(f.get(1));
  if(!ack&&!Long.valueOf(1).equals(f.get(1)))return "";
  Object message=f.get(ack?6:5);if(!(message instanceof byte[]))return "";
  Map<Integer,Object> sync=fields((byte[])message);
  if(ack&&!Long.valueOf(0).equals(sync.getOrDefault(1,0L)))return "";
  Object peer=sync.get(ack?3:2);if(!(peer instanceof byte[]))return "";
  verifyDevice((byte[])peer,type,fullId,uid);
  try{return serviceNames((byte[])peer);}catch(IllegalArgumentException e){return "";}
 }
 private static boolean verifyDevice(byte[] raw,int type,String fullId,String uid)throws Exception{
  Map<Integer,Object> peer=fields(raw);
  if(fullId==null||!fullId.matches("[0-9A-F]{64}")||!Long.valueOf(type).equals(peer.get(2))||
     !(peer.get(3) instanceof byte[])||!fullId.equalsIgnoreCase(new String((byte[])peer.get(3),StandardCharsets.US_ASCII)))
   throw new java.security.GeneralSecurityException("同步设备与证书不一致");
  if(peer.containsKey(4)){
   String account=hex(MessageDigest.getInstance("SHA-256").digest(uid.getBytes(StandardCharsets.UTF_8)));
   if(!(peer.get(4) instanceof byte[])||!account.equalsIgnoreCase(new String((byte[])peer.get(4),StandardCharsets.US_ASCII)))
    throw new java.security.GeneralSecurityException("同步账号与证书不一致");
  }
  return true;
 }
 public static byte[] announce(String installationId,String userId,String name,String model,LyraAccountAuth.Identity identity)throws Exception{
  return announce(installationId,userId,name,model,identity,true);
 }
 private static final java.util.concurrent.atomic.AtomicLong STATE_VERSION =
  new java.util.concurrent.atomic.AtomicLong(Math.max(1000L, (System.currentTimeMillis() / 1000L) - 1_750_000_000L));
 public static long nextStateVersion(long minFloor) {
  long timeFloor = Math.min(2_000_000_000L, Math.max(1000L, (System.currentTimeMillis() / 1000L) - 1_750_000_000L));
  long floor = Math.max(minFloor, timeFloor);
  return STATE_VERSION.updateAndGet(cur -> Math.min(2_147_483_640L, Math.max(cur, floor) + 1L));
 }
 public static byte[] announce(String installationId,String userId,String name,String model,LyraAccountAuth.Identity identity,boolean castEnabled)throws Exception{
  return announce(installationId,userId,name,model,identity,castEnabled,false,nextStateVersion(0L));
 }
 // The device center is independent of the receive page and of video.
 // Base v1 presence only: no extra capability bits for unsupported actions.
 static byte[] centerStatus(boolean phoneRelay) {
  byte[] fusion=bytes(14,concat(text(1,"FusionDevice"),text(2,"com.milink.service"),
      bytes(3,new byte[]{0,0,0,1}),number(4,1)));
  // DeviceStatus byte 1: handOffStatus (bit 7) and desktopStatus (bit 6).
  // These report sink capabilities, not consent to open an app or stream.
  byte[] flags=phoneRelay ? new byte[]{12,(byte)0xcc,0x40,0x10} : new byte[]{12,0x0c,0x40,0};
  return concat(bytes(14,concat(text(1,"cast"),text(2,"com.xiaomi.mirror"),
      bytes(3,flags),number(4,1))),fusion);
 }
 // Observed tablet-side service name (HyperClix testing-poco-f8-ultra-global).
 // Optional incoming control only: no desktop capture or input permission bits.
 static byte[] synergyService(boolean active){
  if(!active)return new byte[0];
  return bytes(14,concat(text(1,"synergy"),text(2,"com.xiaomi.mirror"),
     bytes(3,new byte[]{12,0x0c,0x40,0}),number(4,1)));
 }
 // One short-lived display tag, not a credential or a trust decision.
 private static final int SHARE_TAG=1+new java.security.SecureRandom().nextInt(65534);
 static byte[] tabletShare(boolean receiving,int tag){
  if(!receiving)return new byte[0];
  // Xiaomi tablet, generic model. Only the authenticated LAN service is offered.
  byte[] flags=new byte[]{0,0,(byte)(tag>>>8),(byte)tag,30,0x40,0,1,3};
  String pkg="com.miui.mishare.connectivity";
  return concat(bytes(14,concat(text(1,"miLyraShare"),text(2,pkg),bytes(3,flags),number(4,1))),
                bytes(14,concat(text(1,"miLyraShareTransfer"),text(2,pkg),number(4,1))));
 }
 /** Owned by a single authenticated Networking listener, not by the process.
  * The peer may start its MiShare service long after the link is established.
  * Republish once after its discovery listener has had time to attach. Never
  * withdraw a working service or change its identity to force a rescan. */
 public static final class SharePresence {
  private volatile boolean center;
  public boolean centerAvailable(){return center;}
  // Track peer-originated snapshots separately. A delayed response to our
  // own sync is not evidence that a withdrawn service has restarted.
  private boolean published;
  private long missingSince=-1,lastSnapshot=-1;
  private volatile long restartedAfter=-1;
  public long centerRestartedAfter(){return restartedAfter;}
  private void snapshot(boolean present,boolean response,long now){
   if(now<0)return;
   if(response){
    // ACKs can bootstrap a reconnect but cannot override an authoritative
    // peer list. Keep the worker's live gate and restart history in sync.
    if(present&&lastSnapshot<0){published=true;center=true;}
    return;
   }
   if(now<lastSnapshot)return;
   lastSnapshot=now;
   if(!present){
    if(published&&missingSince<0)missingSince=now;
    restartedAfter=-1;
   }else{
    if(missingSince>=0&&now-missingSince>=5000)restartedAfter=missingSince;
    published=true;
    missingSince=-1;
   }
   center=present;
  }
  private boolean peerPresent,wasLive;
  private long due=-1,lastRefresh=-1;
  private void arm(long now){
   if(now>=0 && due<0 && (lastRefresh<0||now-lastRefresh>=5000))due=now+1200;
  }
  private void observe(boolean present,long now){
   if(!present)due=-1;
   else if(!peerPresent)arm(now);
   peerPresent=present;
  }
  public boolean refresh(long now,boolean receiving){
   if(!receiving){wasLive=false;due=-1;return false;}
   // The main thread may bind the verified route after the first sync.
   if(!wasLive && peerPresent)arm(now);
   wasLive=true;
   if(due<0||now<due)return false;
   due=-1;
   lastRefresh=now;
   return true;
  }
 }
 // Return only local labels, never service strings from an authenticated sync.
 public static String shareCapabilities(byte[] payload,int type,String full,String uid)throws Exception{
  return shareCapabilities(payload,type,full,uid,null,0);
 }
 public static String shareCapabilities(byte[] payload,int type,String full,String uid,SharePresence presence,long now)throws Exception{
  if(payload.length<2||payload[0]!=0||(type!=1&&type!=2))return "";
  Map<Integer,Object> outer=fields(Arrays.copyOfRange(payload,1,payload.length));
  boolean response=Long.valueOf(2).equals(outer.get(1));
  if(!response&&!Long.valueOf(1).equals(outer.get(1)))return "";
  Object body=outer.get(response?6:5);
  if(!(body instanceof byte[]))return "";
  Map<Integer,Object> sync=fields((byte[])body);
  if(response&&!Long.valueOf(0).equals(sync.getOrDefault(1,0L)))return "";
  Object raw=sync.get(response?3:2);
  if(!(raw instanceof byte[]))return "";
  byte[] device=(byte[])raw;
  verifyDevice(device,type,full,uid);
  java.util.List<byte[]> rows=new java.util.ArrayList<>();LyraProtocol.fields(device,14,rows);
  boolean list=false,send=false,clipboard=false,cast=false,center=false,complete=true;
  for(byte[] row:rows){
   Map<Integer,Object> field=fields(row);
   if(!(field.get(1) instanceof byte[])||!(field.get(2) instanceof byte[])){complete=false;continue;}
   String pkg=new String((byte[])field.get(2),StandardCharsets.US_ASCII);
   String name=new String((byte[])field.get(1),StandardCharsets.US_ASCII);
   if("com.xiaomi.mirror".equals(pkg)&&"cast".equals(name))cast=true;
   if("com.milink.service".equals(pkg)&&"shared_channel".equals(name)&&
      Long.valueOf(1).equals(field.getOrDefault(4,1L)))center=true;
   if("com.milink.service".equals(pkg)&&"universalClipboard".equals(name)){
    Object flags=field.get(3);
    clipboard=flags==null || (flags instanceof byte[] &&
        (((byte[])flags).length==0 || (((byte[])flags)[0]&1)!=0));
   }
   if(!"com.miui.mishare.connectivity".equals(pkg))continue;
   if(!Long.valueOf(1L).equals(field.getOrDefault(4,1L)))continue;
   if("miLyraShare".equals(name))list=true;
   if("miLyraShareTransfer".equals(name))send=true;
  }
  // A reply can be delayed or repeat our previous snapshot. It can arm
  // the initial refresh, but only a new peer request may withdraw it.
  if(presence!=null&&(!response||list))presence.observe(list,now);
  if(presence!=null&&complete){
   presence.snapshot(center,response,now);
  }
  if(presence!=null)center=presence.centerAvailable();
  String transfer=send?"对端已公布小米互传文件通道":list?"对端已公布小米互传":"对端尚未公布小米互传";
  return transfer+(clipboard?" · 已公布剪贴板服务":"")+(cast?" · 已公布妙享服务":"")+(center?" · 已公布设备状态服务":"");
 }
 // Only advertise MiShare presence while receiving files.
 static byte[] shareServices(boolean receiving) {return shareServices(receiving,false);}
 static byte[] shareServices(boolean receiving,boolean pc) {return shareServices(receiving,SHARE_TAG,pc);}
 static byte[] shareServices(boolean receiving,int tag,boolean pc) {
  if(!receiving)return new byte[0];
  byte[] flags=new byte[]{0,0,(byte)(tag>>>8),(byte)tag,30,0x40,0,1,3};
  return concat(bytes(14,concat(text(1,"miLyraShare"),text(2,"com.miui.mishare.connectivity"),bytes(3,flags),number(4,1))),
                bytes(14,concat(text(1,"miLyraShare"),text(2,"pcmanager"),bytes(3,flags),number(4,1))),
                bytes(14,concat(text(1,"miLyraShare"),text(2,"com.xiaomi.hyperConnect"),bytes(3,flags),number(4,1))),
                pc?concat(bytes(14,concat(text(1,"miLyraShareTransfer"),text(2,"com.miui.mishare.connectivity"),number(4,1))),
                          bytes(14,concat(text(1,"miLyraShareTransfer"),text(2,"pcmanager"),number(4,1))),
                          bytes(14,concat(text(1,"miLyraShareTransfer"),text(2,"com.xiaomi.hyperConnect"),number(4,1)))):new byte[0]);
 }
 public static byte[] announce(String installationId,String userId,String name,String model,
         LyraAccountAuth.Identity identity,boolean castEnabled,boolean receiving,long version)throws Exception{
  return announce(installationId,userId,name,model,identity,castEnabled,receiving,version,false);
 }
 static byte[] clipboardService(boolean on) {
  if(!on)return new byte[0];
  return bytes(14,concat(text(1,"universalClipboard"),text(2,"com.milink.service"),bytes(3,new byte[]{1}),number(4,1)));
 }
 public static byte[] announce(String installationId,String userId,String name,String model,
         LyraAccountAuth.Identity identity,boolean castEnabled,boolean receiving,long version,boolean clipboard)throws Exception{
  return announce(installationId,userId,name,model,identity,castEnabled,receiving,version,clipboard,false);
 }
 public static byte[] announce(String installationId,String userId,String name,String model,
         LyraAccountAuth.Identity identity,boolean castEnabled,boolean receiving,long version,boolean clipboard,boolean pc)throws Exception{
  return announce(installationId,userId,name,model,identity,castEnabled,receiving,version,clipboard,pc,null);
 }
 // Only advertise the endpoint of the existing authenticated UDP link, never
 // a guessed address, unrelated interface or a second discovery listener.
 static byte[] route(java.net.InetSocketAddress addr){
  if(addr==null||!(addr.getAddress() instanceof java.net.Inet4Address)
     ||!addr.getAddress().isSiteLocalAddress()||addr.getPort()<1024)return new byte[0];
  return concat(number(25,addr.getPort()),text(35,addr.getAddress().getHostAddress()));
 }
 public static byte[] announce(String installationId,String userId,String name,String model,
         LyraAccountAuth.Identity identity,boolean castEnabled,boolean receiving,long version,boolean clipboard,
         boolean pc,java.net.InetSocketAddress local)throws Exception{
  return announce(installationId,userId,name,model,identity,castEnabled,receiving,version,clipboard,pc,local,false);
 }
 public static byte[] announce(String installationId,String userId,String name,String model,
         LyraAccountAuth.Identity identity,boolean castEnabled,boolean receiving,long version,boolean clipboard,
         boolean pc,java.net.InetSocketAddress local,boolean synergy)throws Exception{
  return announce(installationId,userId,name,model,identity,castEnabled,receiving,version,clipboard,pc,local,synergy,false);
 }
 public static byte[] announce(String installationId,String userId,String name,String model,
         LyraAccountAuth.Identity identity,boolean castEnabled,boolean receiving,long version,boolean clipboard,
         boolean pc,java.net.InetSocketAddress local,boolean synergy,boolean direct)throws Exception{
  return announce(installationId,userId,name,model,identity,castEnabled,receiving,version,clipboard,pc,local,synergy,direct,false);
 }
 static byte[] centerService(boolean on){
  return on?bytes(14,concat(text(1,"shared_channel"),text(2,"com.milink.service"),bytes(3,new byte[]{1}),number(4,1))):new byte[0];
 }
 public static byte[] announce(String installationId,String userId,String name,String model,
         LyraAccountAuth.Identity identity,boolean castEnabled,boolean receiving,long version,boolean clipboard,
         boolean pc,java.net.InetSocketAddress local,boolean synergy,boolean direct,boolean center)throws Exception{
  return announce(installationId,userId,name,model,identity,castEnabled,receiving,version,clipboard,
      pc,local,synergy,direct,center,false);
 }
 public static byte[] announce(String installationId,String userId,String name,String model,
         LyraAccountAuth.Identity identity,boolean castEnabled,boolean receiving,long version,boolean clipboard,
         boolean pc,java.net.InetSocketAddress local,boolean synergy,boolean direct,boolean center,
         boolean notices)throws Exception{
  MessageDigest sha=MessageDigest.getInstance("SHA-256");
  byte[] did=sha.digest(installationId.getBytes(StandardCharsets.UTF_8));
  byte[] uid=sha.digest(userId.getBytes(StandardCharsets.UTF_8));
  // These fields name the interoperable service, not the signed APK identity.
  // Status v12: desktop, connectivity, current user, WLAN transport and permission feedback.

  byte[] random=new byte[32];new java.security.SecureRandom().nextBytes(random);
  byte[] der=java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(new java.io.ByteArrayInputStream(identity.certificate())).getEncoded();
  byte[] feature=concat(number(1,3),bytes(4,concat(bytes(1,random),bytes(2,der),bytes(3,identity.sign(random)))));
  byte[] group=concat(number(1,1),bytes(3,feature));
  byte[] dev=concat(text(1,name),number(2,2),text(3,hex(did)),text(4,hex(uid)),number(8,version),
   number(10,1),centerStatus(castEnabled&&!pc),centerService(center),pc?shareServices(receiving,true):tabletShare(receiving,SHARE_TAG),clipboardService(clipboard),synergyService(pc&&synergy),
   pc&&clipboard?concat(bytes(14,concat(text(1,"universalClipboard"),text(2,"pcmanager"),bytes(3,new byte[]{1}),number(4,1))),
                        bytes(14,concat(text(1,"universalClipboard"),text(2,"com.xiaomi.hyperConnect"),bytes(3,new byte[]{1}),number(4,1)))):new byte[0],
   PhoneTopic.advertisement(!pc&&notices),
   bytes(15,group),number(16,1),
   text(20,model),number(21,direct&&(pc||receiving)?416:384),text(23,hex(Arrays.copyOf(did,4))),text(24,model),(pc||receiving)?route(local):new byte[0]);
  Arrays.fill(uid,(byte)0);
  return concat(new byte[]{0},number(1,1),number(3,1),bytes(5,concat(number(1,1),bytes(2,dev))));
 }
 private static String hex(byte[] data){StringBuilder s=new StringBuilder();for(byte b:data)s.append(String.format(java.util.Locale.ROOT,"%02X",b&255));return s.toString();}
 /** Structural diagnostics only: never return device, account, or group contents. */
 public static String describe(byte[] payload){
  if(payload.length<2)return "empty";
  Map<Integer,Object> f=fields(Arrays.copyOfRange(payload,1,payload.length));
  StringBuilder s=new StringBuilder("module=").append(payload[0]&255);
  for(Map.Entry<Integer,Object> e:f.entrySet())s.append(" f").append(e.getKey()).append('=').append(e.getValue() instanceof byte[]?"bytes["+((byte[])e.getValue()).length+"]":e.getValue());
  if(f.get(6) instanceof byte[]){for(Map.Entry<Integer,Object> e:fields((byte[])f.get(6)).entrySet())s.append(" r").append(e.getKey()).append('=').append(e.getValue() instanceof byte[]?"bytes["+((byte[])e.getValue()).length+"]":e.getValue());}
  if(f.get(6) instanceof byte[]){Object d=fields((byte[])f.get(6)).get(3);if(d instanceof byte[]){Map<Integer,Object> df=fields((byte[])d);for(int tag:new int[]{2,3,4,10,15,23}){Object v=df.get(tag);s.append(" d").append(tag).append('=').append(v instanceof byte[]?"bytes["+((byte[])v).length+"]":v);if(tag==15&&v instanceof byte[])for(Map.Entry<Integer,Object> e:fields((byte[])v).entrySet())s.append(" g").append(e.getKey()).append('=').append(e.getValue() instanceof byte[]?"bytes["+((byte[])e.getValue()).length+"]":e.getValue());}}}
  return s.toString();
 }
}
