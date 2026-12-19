// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static local.tabletshare.lyra.LyraProtocol.*;

/** Xiaomi Mirror relay envelopes (HyperClix mirror.proto, MIT).
 * One ephemeral decoder per authenticated foreground channel. No external
 * intent, icon, cookie, target package, Office file or header is imported. */
public final class MirrorRelay {
 public static final String SERVICE="com.xiaomi.mirror:cast";
 public static final long TTL=60000L;
 private final boolean phone;
 private volatile String preset;
 private boolean issued;
 public MirrorRelay(){this(false);}
 public MirrorRelay(boolean phone){this(phone,null);}
 private MirrorRelay(boolean phone,String preset){this.phone=phone;this.preset=preset;}
 // A user-tapped local tile is not an offer from the phone. Do not let a
 // concurrent incoming offer, including a full desktop, replace its target.
 private static boolean infrastructure(String pkg){
  return "com.xiaomi.mirror".equals(pkg)||"com.milink.service".equals(pkg)||
         "com.xiaomi.mi_connect_service".equals(pkg);
 }
 private static boolean validPreset(String pkg){
  return DesktopApps.validId(pkg)&&pkg.indexOf('/')<0&&!"com.miui.home".equals(pkg)
      &&!"local.tabletshare.desktop".equals(pkg)&&!infrastructure(pkg);
 }
 static MirrorRelay preset(String pkg){
  if(!validPreset(pkg))throw new IllegalArgumentException("无效的应用快捷方式");
  return new MirrorRelay(true,pkg);
 }
 // A locally selected shortcut can take over a parked monitor, never an
 // existing screen. Discard competing phone offers before publishing it.
 synchronized boolean selectShortcut(String pkg,long now){
  if(!phone||isPreset()||issued||now<0||!validPreset(pkg))return false;
  clear();preset=pkg;
  return beginPreset(now);
 }
 boolean isPreset(){return preset!=null;}
 synchronized boolean beginPreset(long now){
  if(!isPreset()||issued||now<0)return false;
  issued=true;
  app=new App(preset,null,0,0,now,0);
  return true;
 }
 private App app;
 private final Set<Long> preparations=new HashSet<>();
 /** Only display metadata from the phone. Never a local Android Intent. */
 public static final class App {
  public final String source,label;
  public final int kind,reason;
  private final long stamp,session;
  private App(String pkg,String name,int kind,int reason,long now,long session){
   source=pkg;this.kind=kind;this.reason=reason;stamp=now;this.session=session;
   label=name==null||name.isBlank()||name.length()>48||name.matches("(?s).*[\\p{Cc}\\p{Cf}].*")?pkg:name.trim();
  }
 }
 public synchronized App application(long now){
  if(app!=null&&!fresh(now,app.stamp))app=null;
  return app;
 }
 static final class Launch {
  final App choice;
  final byte[] first,second;
  Launch(App a){
   choice=a;
   if(a.reason==0){
    // A fresh phone-sized CAST app, not the Mac parallel-window command.
    first=LyraDesktopProtocol.frame(62,concat(number(1,0),text(4,a.source)));
    second=null;
   }else{
    first=LyraDesktopProtocol.frame(18,concat(number(1,a.session),number(2,17),number(4,1)));
    second=LyraDesktopProtocol.frame(12,a.reason==1?concat(number(3,4),number(7,6)):number(3,4));
   }
  }
  DesktopScreen assign(DesktopScreen.Update u){
   if(u==null||u.port<1024)return null;
   if(choice.reason==2)return u.id==0?u.assign(null):null;
   if(u.id==0)return null;
   // Never substitute a desktop for an app. A phone-initiated Send App
   // without a preceding app announcement must identify its sub-screen.
   String pkg=choice.source;
   if(pkg==null){
    if(!DesktopApps.validId(u.app))return null;
    pkg=u.app.split("/",2)[0];
   }
   if(!u.matches(pkg)||"com.miui.home".equals(pkg)||infrastructure(pkg))return null;
   return u.assign(pkg);
  }
 }
 synchronized Launch take(App selection,long now){
  if(!phone||selection==null||application(now)!=selection)return null;
  clear();return new Launch(selection);
 }
 // Respond to a Send App / Mirror prepare only after a local tap. An
 // unrelated SimpleEvent must not disturb a pending application.
 private boolean prepare(byte[] body,long now){
  if(!phone||body==null||body.length>128||now<0)return false;
  try{
   int[] at={0};long id=0,event=0,reason=0;int bits=0;
   while(at[0]<body.length){
    long key=read(body,at);
    require(key==8||key==16||key==32);
    int bit=(int)key;require((bits&bit)==0);bits|=bit;
    long n=read(body,at);
    if(key==8)id=n;else if(key==16)event=n;else reason=n;
   }
   if(event!=16||id==0||(reason!=1&&reason!=2)||preparations.size()>=128||!preparations.add(id))return false;
   App old=application(now);
   boolean known=reason==1&&old!=null&&old.source!=null;
   current=null;
   app=new App(known?old.source:null,known?old.label:null,known?old.kind:0,(int)reason,now,id);
   return true;
  }catch(IllegalArgumentException bad){return false;}
 }
 private String source;
 private long announced;
 private Offer current;
 private final Set<Long> sessions=new HashSet<>();
 public static final class Offer {
  public final String source,host;
  private final String link;
  private final long stamp,session;
  private Offer(String origin,URI uri,long now,long session){
   source=origin;host=uri.getHost().toLowerCase(Locale.ROOT);
   link=uri.toASCIIString();stamp=now;this.session=session;
  }
  // Event 15 acknowledges receipt of content, NOT opening a web page.
  public byte[] receipt(){
   return session==0?null:LyraDesktopProtocol.frame(18,concat(number(1,session),number(2,15),number(4,1)));
  }
 }
 private static boolean fresh(long now,long stamp){return stamp>=0&&now>=stamp&&now-stamp<TTL;}
 public synchronized Offer peek(long now){
  if(current!=null&&!fresh(now,current.stamp))current=null;
  return current;
 }
 public synchronized String consume(Offer choice,long now){
  if(choice==null || peek(now)!=choice)return null;
  current=null;
  return choice.link;
 }
 public synchronized void clear(){source=null;app=null;current=null;announced=-1;}
 private static void require(boolean ok){if(!ok)throw new IllegalArgumentException();}
 static long read(byte[] data,int[] at){
  int start=at[0];
  long value=readVarint(data,at);
  int count=at[0]-start;
  // Reject truncated/overlong encodings rather than interpreting an aliased
  // field, length or session number as the canonical value.
  require(count==1 || data[at[0]-1]!=0);
  require(count<10 || data[at[0]-1]==1);
  return value;
 }
 private static String readString(byte[] body,int at,int size,int limit){
  require(size>0&&size<=limit);
  try{return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body,at,size)).toString();}
  catch(CharacterCodingException e){throw new IllegalArgumentException();}
 }
 private static URI safe(String url){
  require(url!=null&&url.startsWith("https://")&&url.matches("[!-~]+")&&url.indexOf('\\')<0);
  URI uri=URI.create(url);
  String host=uri.getHost();
  require(!uri.isOpaque()&&host!=null&&uri.getRawUserInfo()==null&&
    (uri.getPort()==-1||uri.getPort()==443)&&host.matches("[a-zA-Z0-9.-]{1,248}\\.[a-zA-Z]{2,24}"));
  String authority=host+(uri.getPort()==443?":443":"");
  require(authority.equalsIgnoreCase(uri.getRawAuthority())&&!host.toLowerCase(Locale.ROOT).endsWith(".local"));
  return uri;
 }
 /** Returns true only for a relay event; a withdrawal/replacement immediately
  * invalidates a previous button even before the main thread recomposes. */
 public synchronized boolean accept(int type,byte[] body,long now){
  if(isPreset())return false;
  if(type==18)return prepare(body,now);
  if(type!=22&&type!=30&&type!=32&&type!=23)return false;
  if(type==23&&!phone){clear();return true;}
  try{
   require(body!=null && body.length>0 && body.length<=(type==22?1048576:32768) && now>=0);
   int pkgTag=type==22?4:type==32?6:type==23?9:5;
   int linkTag=type==22||type==23?-1:type==32?2:3;
   int sessionTag=type==22?-1:type==32?5:type==23?8:4;
   String pkg=null,link=null,label=null;
   int kind=0;
   int[] at={0};
   long session=0;
   boolean hidden=false,available=false,capabilities=false,icon=false;
   int fields=0;
   Set<Integer> unique=new HashSet<>();
   while(at[0]<body.length){
    require(++fields<=64);
    long key=read(body,at);
    require(key>7&&key<=0xffffffffL);
    int field=(int)(key>>>3),wire=(int)(key&7);
    boolean flag=type==22&&(field==6||field==7||field==11||field==12||(phone&&field==10));
    if(type==22&&phone&&field==1)require(wire==2&&unique.add(field));
    if(type==22&&phone&&field==2)require(wire==2&&unique.add(field));
    if(type==22&&phone&&field==5)require(wire==0&&unique.add(field));
    if(field==pkgTag||field==linkTag)require(wire==2&&unique.add(field));
    if(field==sessionTag||flag)require(wire==0&&unique.add(field));
    if(wire==0){
     long n=read(body,at);
     if(field==sessionTag)session=n;
     if(type==22&&field==5&&n>=0&&n<=3)kind=(int)n;
     if(flag){
      require(n==0||n==1);
      if(field==7||field==12)hidden|=n==1;
      else {capabilities=true;available|=n==1;}
     }
    }else{
     require(wire==1||wire==2||wire==5);
     long size=wire==2?read(body,at):wire==5?4:8;
     require(size>=0&&size<=body.length-at[0]);
     if(field==pkgTag)pkg=readString(body,at[0],(int)size,255);
     if(type==22&&field==1&&phone&&size>0&&size<=192)label=readString(body,at[0],(int)size,192);
     if(type==22&&field==2&&phone)icon=size>0;
     if(field==linkTag)link=readString(body,at[0],(int)size,4096);
     at[0]+=(int)size;
    }
   }
   require(pkg!=null&&pkg.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")&&!"com.miui.home".equals(pkg));
   if(type==22){
    // Opening the phone's connection UI can itself publish a foreground
    // event. Never launch that service or bind a pending send to it.
    if(phone&&infrastructure(pkg)){
     if(hidden)return false;
     clear();
     return true;
    }
    // Older announcements can omit all three capability flags. A label
    // or icon is only a hint for a user-selected app request; never decode
    // icon bytes or treat an explicit false/withdrawal as permission.
    if(phone&&!capabilities&&(icon||label!=null&&!label.isBlank()))available=true;
    if(hidden||!available){
     if(!phone||!hidden||app==null||app.source==null||pkg.equals(app.source))clear();
    }else{
     boolean refresh=phone&&pkg.equals(source)&&fresh(now,announced);
     if(!refresh){source=pkg;announced=now;current=null;}
     if(phone){
      // Send App prepare and the source label may arrive in either order.
      // A metadata refresh must not extend the prepare's authorization time.
      App pending=application(now);
      boolean attach=pending!=null&&pending.reason==1&&(pending.source==null||pending.source.equals(pkg));
      App updated=attach?new App(pkg,label,kind,1,pending.stamp,pending.session)
                        :new App(pkg,label,kind,0,announced,0);
      // A refresh can interleave the press and surfaceCreated callback.
      // Preserve the exact tap target only for identical displayed metadata.
      if(refresh&&pending!=null&&pending.kind!=kind)current=null;
      if(!refresh||pending==null||!pkg.equals(pending.source)||pending.kind!=kind||
         !updated.label.equals(pending.label)||updated.reason!=pending.reason)app=updated;
     }
    }
    return true;
   }
   // A late event for the previous foreground app must not revoke a newer
   // selection or cause DesktopSession to ACK the current URL again.
   if(phone&&(!pkg.equals(source)||session!=0&&sessions.contains(session)))return false;
   current=null;
   require(pkg.equals(source)&&fresh(now,announced));
   // Documents stay on the phone. Do not import download paths, cookies,
   // intent flags, requested packages or signatures from the remote app.
   if(type==23)return true;
   URI uri;
   try{uri=safe(link);}catch(IllegalArgumentException invalid){if(phone)return true;throw invalid;}
   require(session!=0&&sessions.size()<128&&sessions.add(session));
   current=new Offer(pkg,uri,now,session);
  }catch(IllegalArgumentException invalid){clear();}
  return true;
 }
}
