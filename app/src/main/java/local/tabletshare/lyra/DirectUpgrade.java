// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static local.tabletshare.lyra.LyraProtocol.*;

/** Client-only secondary physical link. Wire layout: HyperClix lyra.proto.
 * Only an authenticated service request on the selected PC can reach Join. */
public final class DirectUpgrade {
 private DirectUpgrade(){}
 // A local selector, NOT a password or an authorization token. Never sent
 // over Lyra. The authenticated offer and child handshake are mandatory.
 public static final class OwnerChoice {
  private final String selector;
  private String target;
  public OwnerChoice(String code){
   if(code==null||!code.matches("[0-9]{10}")||Long.parseLong(code)>0xffffffffL)
    throw new IllegalArgumentException("无效的电脑识别码");
   selector=code;
  }
  static String label(String addr){
   if(addr==null||!addr.matches("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}"))return "";
   String hw=addr.replace(":","").toUpperCase(Locale.ROOT);
   if((Integer.parseInt(hw.substring(0,2),16)&1)!=0||hw.equals("000000000000")||hw.equals("020000000000"))return "";
   try{
    byte[] d=java.security.MessageDigest.getInstance("SHA-256").digest(
        ("TabletConnect/GO/1:"+hw).getBytes(StandardCharsets.US_ASCII));
    return String.format(Locale.ROOT,"%010d",Integer.toUnsignedLong(java.nio.ByteBuffer.wrap(d).getInt()));
   }catch(java.security.NoSuchAlgorithmException e){throw new AssertionError(e);}
  }
  public boolean matches(String address){return selector.equals(label(address));}
  public boolean select(String address,boolean available,boolean owner,boolean pushButton){
   if(target!=null||!available||!owner||!pushButton||!matches(address))return false;
   target=address;return true;
  }
  public boolean selected(String address){return target!=null&&target.equalsIgnoreCase(address);}
 }
 // Windows can be the group/AP host for gc-sta:go-ap. Pure GC advertises
 // gc:go alone and its role filter rejects a GC-only 0x00401840 endpoint.
 private static final int GC_STATION=1<<3, P2P_STATION=1<<6, P2P=1<<11, BAND_5G=1<<12, GC=1<<22;
 public static int clientCapabilities(boolean has5GHz){
  return GC|P2P|P2P_STATION|GC_STATION|(has5GHz?BAND_5G:0);
 }
 public interface Join extends AutoCloseable {
  void begin(Offer offer) throws IOException;
  Inet4Address poll() throws IOException;
  /** Operating channel of this verified group, not the requested band or the LAN. */
  int groupChannel();
  default String failure(){return null;}
  @Override void close();
 }
 /** Process-wide P2P ownership, distinct from per-service authorization.
  * A service lease can end before Android acknowledges group removal.
  * Never let a stale callback or a timed-out waiter free another turn. */
 public static final class Radio {
  public enum Decision { START, WAIT, BUSY, STOP }
  private Turn owner;
  public Turn ticket(){return new Turn();}
  public final class Turn {
   private volatile boolean closed;
   private boolean started,removing;
   private Turn draining;
   private long until;
   private Turn(){}
   public boolean closed(){return closed;}
   public Decision claim(long now){
    synchronized(Radio.this){
     if(closed||started)return Decision.STOP;
     if(draining!=null && (now>=until || (owner!=null && owner!=draining)))
      return Decision.BUSY;
     if(owner==null){owner=this;started=true;draining=null;return Decision.START;}
     if(!owner.closed)return Decision.BUSY;
     if(draining==null){draining=owner;until=now+3500;}
     return Decision.WAIT;
    }
   }
   public boolean close(){
    synchronized(Radio.this){
     if(closed)return false;
     closed=true;draining=null;return true;
    }
   }
   // A late connect success and the posted close may both request cleanup.
   public boolean startRemoval(){
    synchronized(Radio.this){
     if(owner!=this||!closed||removing)return false;
     removing=true;return true;
    }
   }
   public void finish(){
    synchronized(Radio.this){if(owner==this && closed)owner=null;}
   }
  }
 }
 /** One temporary radio group for all background sessions. This holds no
  * credentials and cannot create a group until an authenticated offer arrives. */
 public static final class Background {
  private final java.util.concurrent.atomic.AtomicReference<Join> owner=
      new java.util.concurrent.atomic.AtomicReference<>();
  public Join reserve(java.util.function.BooleanSupplier permitted,
                      java.util.function.Supplier<Join> factory){
   if(!permitted.getAsBoolean()||owner.get()!=null)return null;
   final class Lease implements Join {
    private Join impl;
    private boolean live(){return owner.get()==this&&permitted.getAsBoolean();}
    public synchronized void begin(Offer offer)throws IOException{
     if(!live()||impl!=null)throw new IOException("当前连接不可用");
     impl=Objects.requireNonNull(factory.get());
     if(!live()){close();throw new IOException("自动收件已停止");}
     impl.begin(offer);
    }
    public synchronized Inet4Address poll()throws IOException{
     if(!live()||impl==null)throw new IOException("直连已停止");
     return impl.poll();
    }
    public synchronized int groupChannel(){return live()&&impl!=null?impl.groupChannel():0;}
    public synchronized String failure(){
     return !live()?"自动收件已停止":impl==null?null:impl.failure();
    }
    public synchronized void close(){
     if(owner.get()!=this)return;
     try{if(impl!=null)impl.close();}
     finally{impl=null;owner.compareAndSet(this,null);}
    }
   }
   Lease lease=new Lease();
   if(!owner.compareAndSet(null,lease))return null;
   if(!permitted.getAsBoolean()){lease.close();return null;}
   return lease;
  }
  public void cancel(){Join lease=owner.get();if(lease!=null)lease.close();}
  public boolean busy(){return owner.get()!=null;}
 }
 public static final class Offer {
  public final String ssid,passphrase;
  public final Inet4Address owner;
  public final int port;
  final byte[] server;
  Offer(String name,String key,Inet4Address ip,int p,byte[] id){
   ssid=name;passphrase=key;owner=ip;port=p;server=id;
  }
 }
 private static void require(boolean ok)throws IOException{if(!ok)throw new IOException("直连参数不兼容");}
 private static byte[] raw(Map<Integer,Object> msg,int k)throws IOException{
  require(msg.get(k) instanceof byte[]);return (byte[])msg.get(k);
 }
 private static long n(Map<Integer,Object> msg,int k){
  return msg.get(k) instanceof Long?(Long)msg.get(k):0;
 }
 private static String string(Map<Integer,Object> msg,int k)throws IOException{
  return new String(raw(msg,k),StandardCharsets.UTF_8);
 }
 private static String shape(Map<Integer,Object> fields){
  StringJoiner s=new StringJoiner(",");
  for(int i=1;i<=16;i++){
   Object o=fields.get(i);
   if(o instanceof Long)s.add(i+":n");
   else if(o instanceof byte[])s.add(i+":b"+((byte[])o).length);
  }
  return s.toString();
 }
 static Offer parse(byte[] packet)throws IOException{
  require(packet.length<8192);
  Map<Integer,Object> msg=fields(packet);require(n(msg,1)==1);
  Map<Integer,Object> adv=fields(raw(msg,2));
  android.util.Log.w("TabletDirect","offer fields "+shape(adv));
  Map<Integer,Object> cfg=fields(raw(adv,1));
  android.util.Log.w("TabletDirect","offer media="+n(cfg,1)+" fields "+shape(cfg));
  // When the host doesn't issue a separate introduction ID, omit it.
  // The already authenticated full logical ID still binds the migration.
  byte[] id=adv.containsKey(3)?raw(adv,3):new byte[0];
  require(n(cfg,1)==32&&id.length<=128);
  Map<Integer,Object> wifi=fields(raw(cfg,5));
  android.util.Log.w("TabletDirect","offer network fields "+shape(wifi));
  Map<Integer,Object> kcp=fields(wifi.containsKey(8)?raw(wifi,8):raw(cfg,4));
  android.util.Log.w("TabletDirect","offer endpoint fields "+shape(kcp));
  String ssid=string(wifi,1),pass=string(wifi,2);
  require(raw(wifi,1).length<=32 && ssid.matches("DIRECT-[A-Za-z0-9]{2}[^\\p{Cntrl}]*") &&
          pass.matches("[ -~]{8,63}"));
  String host=string(kcp,1);
  require(host.matches("[0-9]{1,3}([.][0-9]{1,3}){3}"));
  InetAddress ip=InetAddress.getByName(host);
  long port=n(kcp,2);
  require(host.equals(ip.getHostAddress())&&ip instanceof Inet4Address && ip.isSiteLocalAddress() && port>=1024&&port<=65535);
  return new Offer(ssid,pass,(Inet4Address)ip,(int)port,id);
 }
 // The platform masks the local P2P hardware address. An omitted optional
 // address is unspecified; a placeholder is not a real peer address.
 private static final int ROLE_GC_GO=1,ROLE_GC_STA_GO_AP=2,LINK_GO=1,LINK_GC=32;
 // ClientConfig is sent twice. During the query there is no group yet.
 // A missing measurement must not be inferred from the other interface.
 private static byte[] client(int wlanChannel,int groupChannel){
  byte[] config=number(1,32);
  if(wlanChannel>0&&wlanChannel<=233)config=concat(config,number(2,wlanChannel));
  if(groupChannel>0&&groupChannel<=233)config=concat(config,number(3,groupChannel));
  return config;
 }
 static byte[] query(byte[] attached,int wlanChannel)throws IOException{
  int role=ROLE_GC_GO,server=LINK_GO,clientType=LINK_GC;
  if(attached!=null){
   Map<Integer,Object> frame=fields(attached);
   if(n(frame,1)==2){
    Map<Integer,Object> query=fields(raw(frame,3));
    // The request's authenticated ServiceRequest already pins medium 32.
    // Windows can omit the nested medium (or ClientConfig entirely).
    long configMedium=query.containsKey(1)?n(fields(raw(query,1)),1):0;
    require(configMedium==0||configMedium==32);
    if(query.containsKey(5)){
     List<byte[]> entries=new ArrayList<>();
     Map<Integer,Object> roles=fields(raw(query,5),3,entries);
     long rolesMedium=n(roles,1);
     require(rolesMedium==0||rolesMedium==32);
     long mask=n(roles,2);
     Map<Integer,Object> preferred=null,fallback=null;
     for(byte[] entry:entries){
      Map<Integer,Object> e=fields(entry);
      long r=n(e,1);
      if(r!=ROLE_GC_GO && r!=ROLE_GC_STA_GO_AP)continue;
      if(n(e,2)==1 || n(query,2)==1){
       if(r==ROLE_GC_STA_GO_AP)preferred=e;
       else fallback=e;
      }
      android.util.Log.w("TabletDirect","role entry="+r+" s="+n(e,2)+" c="+n(e,3)+
          " client-path="+n(e,5)+"/"+n(e,6)+" server-path="+n(e,7)+"/"+n(e,8));
     }
     Map<Integer,Object> e=preferred!=null?preferred:fallback;
     if(e!=null){
      role=(int)n(e,1);
      // The sender's server path maps to our client path.
      if(n(e,7)>0 && n(e,7)<=255)clientType=(int)n(e,7);
      if(n(e,8)>0 && n(e,8)<=255)server=(int)n(e,8);
     }else if((mask&ROLE_GC_STA_GO_AP)!=0){
      role=ROLE_GC_STA_GO_AP;
      // Let the original host pick the AP below; no assumed GO.
      server=0;
     }
     android.util.Log.w("TabletDirect","role-mask="+mask+" entries="+entries.size());
    }
    android.util.Log.w("TabletDirect","query config="+query.containsKey(1)+" roles="+query.containsKey(5)+
       " explicitMedium="+(configMedium!=0)+" role="+role);
   }else android.util.Log.w("TabletDirect","query attachment kind="+n(frame,1));
  }
  byte[] entry=concat(number(1,role),number(2,0),number(3,1),number(5,clientType),
      server!=0?number(6,server):new byte[0]);
  byte[] roles=concat(number(1,32),number(2,role),bytes(3,entry));
  // Native Windows ConnectMediumClientConfig: field 2 is the caller's
  // current WLAN channel, field 3 is the P2P channel (not known yet).
  // Include neither an SSID nor a BSSID. Omit an unavailable primary channel.
  byte[] config=client(wlanChannel,0);
  return concat(number(1,2),bytes(3,concat(bytes(1,config),number(2,0),number(3,1),number(4,1),bytes(5,roles))));
 }
 static byte[] introduction(String id,Offer offer,int wlanChannel,int groupChannel){
  return concat(number(1,3),bytes(4,concat(text(1,id),offer.server.length>0?bytes(2,offer.server):new byte[0],
      number(3,1),bytes(5,client(wlanChannel,groupChannel)))));
 }
}
