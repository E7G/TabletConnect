// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.SystemClock;
import android.view.Surface;
import local.tabletshare.account.*;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static local.tabletshare.lyra.LyraProtocol.*;

/** Account-authenticated networking, cast control and encrypted video lifetime. */
public final class DesktopSession implements AutoCloseable {
 public interface Listener {void status(String text);void size(int width,int height);void ready();void ended(String reason);
  default void apps(java.util.List<DesktopApps.App> apps,boolean recent){}
  default void appSize(int id,int width,int height){}
  default void appScreen(int id,String app,String name,int width,int height){} default void appReady(int id){} default void appClosed(int id,String reason){}
  default void notice(String text){}
  default void appOpenFailed(String app,String reason){}
  default void appIcon(String app,byte[] icon){}
  default void relayChanged(){}
 }
 private final Context context;private final LanDiscovery.Target target;private volatile Surface surface;private final Listener listener;
 private final ExecutorService connections=Executors.newFixedThreadPool(2),media=Executors.newSingleThreadExecutor();
 private final ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor();
 private final AtomicBoolean closed=new AtomicBoolean(),castStarted=new AtomicBoolean();
 private final LyraDesktopProtocol.Decoder decoder=new LyraDesktopProtocol.Decoder();
 private volatile LyraChannel network,cast;private volatile DesktopVideo video;
 private volatile boolean inputReady;
 private volatile String diagnosticState="created",diagnosticMessage="none";
 private final java.util.concurrent.atomic.AtomicLong messageIds=new java.util.concurrent.atomic.AtomicLong(new java.security.SecureRandom().nextLong());
 private volatile DesktopScreen desktop;private boolean remoteHidden;private volatile ScheduledFuture<?> screenTimeout;
 private final ConcurrentHashMap<Integer,AppScreen> appScreens=new ConcurrentHashMap<>();
 private volatile String openingApp;private ScheduledFuture<?> appTimeout;private volatile long searchId;private volatile int phoneScreenLimit;
 private long openToken;
 private static final class AppScreen {
  final int id,port;final String app;final byte[] material;
  volatile DesktopScreen config;volatile DesktopVideo video;volatile Surface surface;
  volatile boolean ready,closed,attached;ScheduledFuture<?> firstFrameTimeout;
  AppScreen(DesktopScreen config,int port,byte[] key){
   this.config=config;id=config.id;app=config.app;this.port=port;material=key.clone();
  }
  void retire(){
   closed=true;ready=false;
   if(firstFrameTimeout!=null)firstFrameTimeout.cancel(false);
   Arrays.fill(material,(byte)0);
  }
 }
 private final TabletDisplayLease tablet;
 private final TabletDisplayLease lease;
 private final LyraChannel parent;
 private final MirrorRelay relay;
 private final PhoneNotices notices;
 private final RelayWaiting waiting=new RelayWaiting();
 private volatile boolean relayConnected;
 private volatile MirrorRelay.Launch launch;
 private long relayOutput;
 public static DesktopSession phoneRelay(Context c,LanDiscovery.Target phone,Listener listener,
                         TabletDisplayLease lease,LyraChannel parent,String preset){
  if(phone.type!=1||lease==null||!lease.phone||parent==null)throw new IllegalArgumentException();
  return new DesktopSession(c,phone,null,listener,lease,parent,
      preset==null?new MirrorRelay(true):MirrorRelay.preset(preset));
 }
 public DesktopSession(Context context,LanDiscovery.Target target,Surface surface,Listener listener){
  this(context,target,surface,listener,null,null);
 }
 public DesktopSession(Context context,LanDiscovery.Target target,Surface surface,Listener listener,
                       TabletDisplayLease tablet,LyraChannel parent){
  this(context,target,surface,listener,tablet,parent,null);
 }
 private DesktopSession(Context context,LanDiscovery.Target target,Surface surface,Listener listener,
                       TabletDisplayLease tablet,LyraChannel parent,MirrorRelay relay){
  this.relay=relay;
  notices=relay==null?null:waiting.inbox;
  if((tablet==null)!=(parent==null))throw new IllegalArgumentException();
  this.context=context.getApplicationContext();this.target=target;this.surface=surface;this.listener=listener;
  // The device center owns parent. Never put it in network, even during shutdown.
  this.lease=tablet;this.tablet=tablet!=null&&!tablet.phone?tablet:null;this.parent=parent;
 }
 private boolean live(){
  return !closed.get() && (lease==null || (lease.live(target.id,target.type) && parent.lanEndpoint()!=null));
 }
 private String label(String text){return tablet==null?text:text.replace("手机","对端平板").replace("接力","桌面");}
 private void state(String text){if(!closed.get()){diagnosticState=text;android.util.Log.i("TabletDesktop",text);listener.status(text);}}
 private synchronized void connectTask(Runnable task){if(!closed.get())connections.execute(task);}
 public void start(){connectTask(()->{
  try{
   MiCredential credential=new CredentialStore(context).load();if(credential==null)throw new IOException("请先登录小米账号");
   if(!live())throw new IOException("设备连接已失效");
   PairingIdentity identity=new PairingIdentity(context,credential,target.id,tablet==null?1:2);
   byte[] sign=context.getPackageManager().getPackageInfo(context.getPackageName(),PackageManager.GET_SIGNING_CERTIFICATES).signingInfo.getApkContentsSigners()[0].toByteArray();
   StringBuilder digest=new StringBuilder();for(byte b:MessageDigest.getInstance("SHA-256").digest(sign))digest.append(String.format(Locale.ROOT,"%02X",b&255));
   byte[] appIdentity=channelUserInfo(context.getPackageName(),digest.toString());
   if(lease!=null){
    identity.requireFullId(lease.pin);
    timer.scheduleWithFixedDelay(()->{
     if(!live())end("本次桌面连接已失效");
     else if(relay!=null&&!relay.isPreset())checkWait();
    },0,200,TimeUnit.MILLISECONDS);
    connectCast(identity,appIdentity);
    return;
   }
   network=new LyraChannel("00150323",new byte[0],new LyraChannel.Listener(){
    public void state(String text){DesktopSession.this.state(text);}
    private byte[] announced;
    public void opened(){try{
     announced=LyraNetworking.announce(identity.installationId,credential.userId,Build.MODEL,Build.MODEL,identity);
     network.send(announced);
     timer.schedule(()->{if(!closed.get()&&!castStarted.get())end("手机上线超时，请检查同一 WLAN 和手机互联开关");},20,TimeUnit.SECONDS);
    }catch(Exception e){fail(e);}}
    public void received(byte[] data)throws Exception{
     String peer=identity.verifiedPeer();
     byte[] reply=LyraNetworking.respondToSync(data,1,peer,credential.userId,announced);
     if(reply!=null){network.send(reply);return;}
     if(!castStarted.get()&&LyraNetworking.peerAccepted(data,1,peer,credential.userId)&&castStarted.compareAndSet(false,true)){
      identity.requireFullId(peer);
      connectTask(()->connectCast(identity,appIdentity));
     }
    }
   },new LyraAccountAuth(identity),identity.discoveryId,Build.MODEL);
   if(!closed.get())network.run(target.address,target.port);
   if(!closed.get())end("设备上线连接已断开，请重连");
  }catch(Exception e){fail(e);}
 });}
 private void startVideo(DesktopVideo sink,int port,int width,int height,byte[] key,Surface output)throws IOException{
  LyraChannel session=parent==null?network:parent;
  java.net.InetSocketAddress route=session==null?null:session.lanEndpoint();
  if(route==null||!live()||(tablet!=null&&tablet.probe))throw new IOException("已验证的局域网会话已结束");
  sink.start(local.tabletshare.ConnectKt.nativeMediaAvailable(context),route.getAddress(),target.address,port,width,height,key,output);
 }
 private void connectCast(PairingIdentity identity,byte[] appIdentity){try{
  cast=new LyraChannel(MirrorRelay.SERVICE,appIdentity,new LyraChannel.Listener(){
   public boolean relaySdk(){return tablet!=null||relay!=null;}
   public void state(String text){DesktopSession.this.state(label(text));}
   public void opened(){try{
    if(!live()){end("设备连接已失效");return;}
    if(relay!=null){
     relayConnected=true;
     if(relay.isPreset()){
      if(!relay.beginPreset(SystemClock.elapsedRealtime())){end("应用请求已结束，请重新选择");return;}
      timer.schedule(()->expireMonitor(),30,TimeUnit.SECONDS);
      listener.relayChanged();
      return;
     }
     synchronized(DesktopSession.this){
      if(!live())return;
      waiting.begin(SystemClock.elapsedRealtime());
     }
     state("已连接 · 请在手机打开支持接力的应用");
     return;
    }
    if(tablet!=null){
     byte[] request=tablet.request(target.id,target.type);
     if(request==null){end("桌面通道检测通过，未请求画面");return;}
     cast.send(request);
     state("已请求画面，请在对端平板上确认");
     screenTimeout=timer.schedule(()->end("未收到首帧，请确认对端支持并允许妙享桌面"),45,TimeUnit.SECONDS);
     return;
    }
    cast.send(LyraDesktopProtocol.handshake(Build.MODEL,identity.discoveryId,Build.PRODUCT,Build.VERSION.RELEASE));
    cast.send(LyraDesktopProtocol.openDesktop(1));state("请在手机上允许妙享桌面连接");
    screenTimeout=timer.schedule(()->end("未收到手机画面，请确认手机授权后重连"),45,TimeUnit.SECONDS);
    timer.scheduleAtFixedRate(()->{try{if(!closed.get())cast.send(LyraDesktopProtocol.frame(0,new byte[0]));}catch(Exception e){fail(e);}},5,5,TimeUnit.SECONDS);
   }catch(Exception e){fail(e);}}
   public void received(byte[] data)throws Exception{
    if(relay==null){decoder.accept(data,DesktopSession.this::message);return;}
    try{decoder.acceptScoped(data,notices.scope(),(scope,type,body)->{
     try{
      if(type==PhoneNotices.POST||type==PhoneNotices.INTERACTION){
       if(scope!=null&&acceptsNotices())notices.accept(scope,type,body,SystemClock.elapsedRealtime());
      }else message(type,body);
     }finally{Arrays.fill(body,(byte)0);}
    });}finally{Arrays.fill(data,(byte)0);}
   }
  },new LyraAccountAuth(identity),identity.discoveryId,Build.MODEL);
  if(live()){
   if(relay!=null)cast.runPhoneRelay(parent,lease,target.id);
   else cast.run(target.address,target.port);
  }
  if(!closed.get())end("手机已关闭桌面连接");
 }catch(Exception e){fail(e);}}
 private static int value(Map<Integer,Object> f,int tag,int fallback){Object v=f.get(tag);return v instanceof Long?((Long)v).intValue():fallback;}
 private synchronized void expireMonitor(){
  if(launch==null&&!closed.get())end("接力等待已结束，请重新连接");
 }
 private synchronized void checkWait(){
  if(launch==null&&waiting.expired(SystemClock.elapsedRealtime()))expireMonitor();
 }
 private boolean onPage(){
  return relay!=null&&launch==null&&live()&&(relay.isPreset()||waiting.foreground(SystemClock.elapsedRealtime()));
 }
 public synchronized MirrorRelay.App relayApp(){
  return onPage()?relay.application(SystemClock.elapsedRealtime()):null;
 }
 public synchronized MirrorRelay.Offer relayWeb(){
  return onPage()?relay.peek(SystemClock.elapsedRealtime()):null;
 }
 private synchronized boolean acceptsNotices(){
  return notices!=null&&!relay.isPreset()&&relayConnected&&launch==null&&live()&&waiting.acceptsNotices(SystemClock.elapsedRealtime());
 }
 public synchronized boolean canShowNotices(){
  return onPage()&&!relay.isPreset()&&relayConnected;
 }
 /** Background ownership permits only an expiring, redacted summary.
  * Never return metadata, redeem a link or start a screen while parked. */
 public synchronized String parkRelay(boolean counts){
  if(!canShowNotices())return null;
  return waiting.park(SystemClock.elapsedRealtime(),counts);
 }
 public synchronized boolean returnRelay(String id,String shortcut){
  long now=SystemClock.elapsedRealtime();
  if(relay==null||!relayConnected||launch!=null||!live()||!waiting.resume(id,now))return false;
  if(shortcut!=null){
   notices.configure(false,false);
   if(!relay.selectShortcut(shortcut,now))return false;
   timer.schedule(()->expireMonitor(),30,TimeUnit.SECONDS);
  }
  return true;
 }
 public static final class Hint {
  public final long remaining;
  public final boolean app,web;
  public final int count;
  Hint(long time,boolean a,boolean w,int n){remaining=time;app=a;web=w;count=n;}
 }
 public synchronized Hint relayHint(String id){
  long now=SystemClock.elapsedRealtime(),left=waiting.left(id,now);
  if(left<=0||!live()||launch!=null||!relayConnected)return null;
  return new Hint(left,relay.application(now)!=null,relay.peek(now)!=null,notices.snapshot(now).size());
 }
 public synchronized boolean configureNotices(boolean enabled,boolean preview){
  if(notices==null||!onPage())return false;
  boolean allow=enabled&&canShowNotices();
  notices.configure(allow,allow&&preview);
  return allow;
 }
 public synchronized List<PhoneNotices.Notice> phoneNotices(){
  return canShowNotices()?notices.snapshot(SystemClock.elapsedRealtime()):Collections.emptyList();
 }
 public synchronized void dismissPhoneNotice(PhoneNotices.Notice item){
  if(canShowNotices())notices.dismiss(item,SystemClock.elapsedRealtime());
 }
 public synchronized void clearPhoneNotices(){
  if(canShowNotices())notices.dismissAll(SystemClock.elapsedRealtime());
 }
 public synchronized String takeWeb(MirrorRelay.Offer item){
  return onPage()?relay.consume(item,SystemClock.elapsedRealtime()):null;
 }
 public synchronized boolean continueApp(MirrorRelay.App item,Surface output){
  if(!onPage()||cast==null||output==null||!output.isValid())return false;
  MirrorRelay.Launch selected=relay.take(item,SystemClock.elapsedRealtime());
  if(selected==null)return false;
  surface=output;launch=selected;
  notices.configure(false,false);
  try{
   if(!live())throw new IOException("接力连接已结束");
   if(selected.second==null)cast.send(selected.first);else cast.sendPair(selected.first,selected.second);
   state("已请求接力，请在手机确认授权");
   screenTimeout=timer.schedule(()->end("未收到应用画面，请检查手机授权或尝试妙享桌面"),45,TimeUnit.SECONDS);
   return true;
  }catch(IOException e){fail(e);return false;}
 }
 private synchronized boolean relayMessage(int type,byte[] data)throws Exception{
  if(!live())return true;
  if(type==15)return false;
  if(launch!=null)return type!=5&&type!=56&&type!=12;
  long now=SystemClock.elapsedRealtime();
  if(relay.accept(type,data,now)){
   MirrorRelay.Offer web=relay.peek(now);
   if(web!=null&&(type==30||type==32)&&live())cast.send(web.receipt());
   if(type==22||type==18)markRelay(relay.application(now)==null?"CLEARED":"OFFER");
   listener.relayChanged();
  }else if(type==22)markRelay("FILTERED");
  return true;
 }
 private String lastRelayStage;
 private void markRelay(String stage){
  // Fixed phase names only. Never log identities, application lists,
  // notification data, addresses or any part of a ScreenUpdate.
  if(stage.equals(lastRelayStage))return;
  lastRelayStage=stage;
  android.util.Log.i("TabletRelay",stage);
 }
 private void message(int type,byte[] data)throws Exception{
  if(closed.get())return;
  if(relay!=null&&relayMessage(type,data))return;
  if(tablet!=null&&(tablet.probe||!live()||(type!=5&&type!=15&&type!=56)))return;
  if(type==5||type==56||type==12){Map<Integer,Object> summary=fields(data);diagnosticMessage="type="+type+" id="+value(summary,2,0)+" kind="+value(summary,3,0)+" port="+value(summary,5,0)+" size="+value(summary,6,0)+"x"+value(summary,7,0);}
  if(type==20){Map<Integer,Object> response=fields(data);if(response.get(1) instanceof Long&&((Long)response.get(1))==searchId)listener.apps(DesktopApps.searchResult(data),false);return;}
  if(type==72){listener.apps(DesktopApps.recent(data),true);return;}
  if(type==12){Map<Integer,Object> f=fields(data);if(value(f,3,-1)==12&&value(f,12,0)!=0){
   if(relay!=null)end("手机未接受本次应用接力");else failOpening("手机暂时无法打开此应用（"+value(f,12,0)+"）");
  }return;}
  if(type==5){screenUpdate(fields(data));return;}
  String interruption=DesktopRemoteState.interruption(type,data,mainScreen());if(interruption!=null){end(interruption);return;}
  if(type==56){int permission=value(fields(data),3,0);if(permission==1000)state(label("等待手机确认授权…"));else if(permission==0||permission==2)state(label("手机已允许，正在准备画面…"));else end("手机授权未完成，请在手机解锁后重连");return;}
 }
 private synchronized void screenUpdate(Map<Integer,Object> f)throws IOException{
  DesktopScreen.Update u=DesktopScreen.Update.read(f);
  if(closed.get())return;
  if(u==null){if(relay!=null)markRelay("IGNORED_UPDATE");return;}
  if(tablet!=null&&u.id!=0)return;
  AppScreen item=appScreens.get(u.id);
  boolean single=relay!=null;
  if(single&&(launch==null||!live()))return;
  if(single&&desktop!=null&&desktop.id!=u.id)return;
  DesktopScreen current=single||u.id==0?desktop:item==null?null:item.config;
  if(single&&current!=null&&launch.choice.reason!=2&&!u.app.isEmpty()&&
     !u.matches(current.app!=null?current.app:launch.choice.source)){
   end("手机已切换应用，本次接力结束");return;
  }
  if(u.kind==7||u.kind==11||u.kind==14){
   if(single){end(u.kind==7?"手机窗口数量已达上限":"手机不支持该应用独立接力，请尝试妙享桌面");return;}
   if(openingApp==null || (!u.app.isEmpty()&&!u.matches(openingApp)))return;
   if(u.kind==7){
    phoneScreenLimit=Math.max(0,value(f,12,0));
    failOpening("手机的同时开启数量已达上限"+(phoneScreenLimit>0?"（共 "+phoneScreenLimit+" 个屏幕，含手机桌面）":"")+"，请先关闭一个应用窗口");
   }else failOpening(u.kind==14?"手机未安装此应用":"手机暂时无法在独立窗口中打开此应用");
   return;
  }
  if(u.kind==3){
   if((u.id==0||current==null)&&u.matches(openingApp)){failOpening("手机已关闭此应用窗口");return;}
   if(!u.hides(current))return;
   if(item!=null)finishApp(item,"手机已关闭此应用窗口",false);
   else {remoteHidden=true;end(inputReady?"手机已关闭桌面，点击手机可重新连接":
     "手机在显示首帧前结束了桌面连接，请重新连接");}
   return;
  }
  if(current!=null){
   DesktopScreen next=u.merge(current);
   if(next==null)return;
   if(item==null)desktop=next;else item.config=next;
   // A duplicate resize still needs its ACK, but not a second gesture cancel.
   if(u.kind==1)cast.send(next.ack());
   if(!current.sameSize(next)){
    if(item==null)listener.size(next.width,next.height);
    else listener.appSize(next.id,next.width,next.height);
   }
   return;
  }
  DesktopScreen assigned=single?launch.assign(u):u.assign(openingApp);
  if(single&&assigned==null){
   markRelay(u.id==0?"DESKTOP_INSTEAD":u.kind!=0?"NON_INITIAL":
      u.port<1024||u.width==0||u.height==0?"INCOMPLETE":u.app.isEmpty()?"NO_IDENTITY":"WRONG_TARGET");
  }
  if(assigned==null || (!single&&u.id!=0&&(!inputReady||desktop==null)))return;
  Object material=f.get(26);
  if(!(material instanceof byte[])||((byte[])material).length<32){
   if(single||u.id==0)throw new IOException("手机未返回加密视频参数，请重连");
   cast.send(assigned.closeFrame());failOpening("手机未返回应用窗口的视频参数");return;
  }
  int width=assigned.width,height=assigned.height,port=u.port;
  if(!single&&u.id!=0){
   clearOpening();
   String app=assigned.app,name=DesktopApps.string(f,15);
   Object icon=f.get(16);
   if(icon instanceof byte[]&&((byte[])icon).length>0&&((byte[])icon).length<=65536)listener.appIcon(app,((byte[])icon).clone());
   AppScreen created=new AppScreen(assigned,port,(byte[])material);
   appScreens.put(u.id,created);
   created.firstFrameTimeout=timer.schedule(()->appTimedOut(created),30,TimeUnit.SECONDS);
   listener.appScreen(u.id,app,name,width,height);return;
  }
  desktop=assigned;listener.size(width,height);
  final long initialOutput=relayOutput;
  byte[] key=((byte[])material).clone();
  state("已取得屏幕配置，正在连接加密视频…");
  synchronized(this){if(closed.get()){Arrays.fill(key,(byte)0);return;}media.execute(()->{try{
   if(closed.get())return;
   video=new DesktopVideo(new DesktopVideo.Listener(){
    public void connected(){state("视频连接已建立，等待首帧…");}
    public void firstFrame(){mainRendered(initialOutput);}
    public void disconnected(){remoteDisconnected();}
    public void error(String text){end(text);}
   });
   if(!closed.get())startVideo(video,port,width,height,key,surface);
  }catch(Exception|LinkageError e){fail(e);}finally{Arrays.fill(key,(byte)0);}});}
 }
 public boolean touch(int action,int[] ids,int[] x,int[] y,float xPrecision,float yPrecision){
  return touch(mainScreen(),action,ids,x,y,xPrecision,yPrecision);
 }
 public boolean ready(int id){if(closed.get())return false;if(id==mainScreen())return inputReady;AppScreen item=appScreens.get(id);return item!=null&&item.ready&&!item.closed;}
 public int mainScreen(){DesktopScreen main=desktop;return main==null?-1:main.id;}
 public boolean isClosed(){return closed.get();}
 public int appCount(){return appScreens.size();}
 public boolean opening(){return openingApp!=null;}
 public boolean opening(String app){return app.equals(openingApp);}
 public int phoneScreenLimit(){return phoneScreenLimit;}
 public int screenForApp(String app){for(AppScreen screen:appScreens.values())if(!screen.closed&&screen.app.equals(app))return screen.id;return -1;}
 private synchronized void mainRendered(long output){
  if(output!=relayOutput||!live())return;
  if(relay!=null&&(surface==null||!surface.isValid()||inputReady))return;
  if(screenTimeout!=null)screenTimeout.cancel(false);
  inputReady=tablet==null;
  state(tablet==null?"已连接，可点击、滑动或长按手机画面":"正在显示对端画面 · 仅查看");
  listener.ready();
 }
 private synchronized void relayOutputTimeout(long output){
  if(output==relayOutput&&!inputReady&&!closed.get())end("未恢复接力画面，请重新连接");
 }
 public synchronized void mainSurface(Surface next){
  if(closed.get())return;
  surface=next;
  if(relay==null){
   if(video!=null)try{video.surface(next);}catch(IOException e){end(e.getMessage());}
   return;
  }
  inputReady=false;
  long output=++relayOutput;
  if(desktop==null)return;
  if(screenTimeout!=null)screenTimeout.cancel(false);
  screenTimeout=timer.schedule(()->relayOutputTimeout(output),15,TimeUnit.SECONDS);
  state("正在恢复接力画面…");
  if(next==null||!next.isValid())return;
  // Serialize behind startVideo; a stale decoder must not unlock a later view.
  media.execute(()->{
   synchronized(DesktopSession.this){
    if(closed.get()||relayOutput!=output||video==null)return;
    try{video.relaySurface(next,()->mainRendered(output));}
    catch(IOException e){end(e.getMessage());}
   }
  });
 }
 private DesktopScreen inputScreen(int id){
  if(!ready(id)||id<0||cast==null||!live())return null;
  return id==mainScreen()?desktop:appScreens.get(id).config;
 }
 public synchronized boolean touch(int id,int action,int[] ids,int[] x,int[] y,float xPrecision,float yPrecision){
  DesktopScreen screen=inputScreen(id);if(screen==null)return false;
  try{cast.send(screen.fingers(action,ids,x,y,xPrecision,yPrecision));return true;}catch(IOException e){fail(e);return false;}
 }
 public synchronized boolean keyPair(int id,int code,int meta){
  DesktopScreen screen=inputScreen(id);if(screen==null)return false;
  try{cast.sendPair(screen.key(code,meta,true),screen.key(code,meta,false));return true;}catch(IOException e){fail(e);return false;}
 }
 public void requestApps(String keyword){if(closed.get()||cast==null||!inputReady)return;try{searchId=messageIds.incrementAndGet();cast.send(LyraDesktopProtocol.searchApps(searchId,keyword==null||keyword.trim().isEmpty()?"*":keyword.trim()));cast.send(LyraDesktopProtocol.recentApps());}catch(IOException e){fail(e);}}
 public void requestAllApps(){requestApps("*");}
 public void requestRecentApps(){if(closed.get()||cast==null||!inputReady)return;try{cast.send(LyraDesktopProtocol.recentApps());}catch(IOException e){fail(e);}}
 public synchronized boolean openApp(String app,int from){if(relay!=null||!live()||!inputReady||cast==null)return false;if(openingApp!=null){listener.notice("正在等待手机打开应用，请稍候");return false;}
  try{
   openingApp=app;long token=++openToken;
   cast.send(LyraDesktopProtocol.appWindow(app,from));
   appTimeout=timer.schedule(()->openingTimedOut(token),20,TimeUnit.SECONDS);return true;
  }catch(IOException|IllegalArgumentException e){failOpening("应用窗口请求未发送，请重新连接后重试");return false;}
 }
 private synchronized void openingTimedOut(long token){
  if(!closed.get()&&token==openToken)failOpening("手机未返回应用窗口，请确认手机授权及应用支持情况");
 }
 private synchronized void failOpening(String reason){
  String app=openingApp;if(app==null)return;
  clearOpening();listener.appOpenFailed(app,reason);listener.notice(reason);
 }
 public synchronized void cancelAppOpen(String app){if(app.equals(openingApp))clearOpening();}
 private void clearOpening(){openingApp=null;openToken++;if(appTimeout!=null){appTimeout.cancel(false);appTimeout=null;}}
 private synchronized void appTimedOut(AppScreen item){
  if(!item.ready)finishApp(item,"未收到应用画面，请重新打开此应用",true);
 }
 private synchronized void appFirstFrame(AppScreen item){
  if(closed.get()||item.closed||item.ready||appScreens.get(item.id)!=item)return;
  item.ready=true;item.firstFrameTimeout.cancel(false);listener.appReady(item.id);
 }
 public synchronized void attachAppScreen(int id,Surface surface){
  AppScreen item=appScreens.get(id);if(closed.get()||item==null||item.closed)return;
  item.surface=surface;
  if(item.video!=null){try{item.video.surface(surface);}catch(IOException e){finishApp(item,e.getMessage(),true);}return;}
  if(item.attached)return;
  item.attached=true;
  media.execute(()->{
   try{
    if(closed.get()||item.closed)return;
    item.video=new DesktopVideo(new DesktopVideo.Listener(){
     public void connected(){}
     public void firstFrame(){appFirstFrame(item);}
     public void disconnected(){finishApp(item,"应用视频连接已结束",true);}
     public void error(String text){finishApp(item,text,true);}
    });
    synchronized(DesktopSession.this){
     if(!closed.get()&&!item.closed)startVideo(item.video,item.port,item.config.width,item.config.height,item.material,item.surface);
    }
   }catch(Exception|LinkageError e){finishApp(item,"应用画面启动失败，请重试",true);}
   finally{Arrays.fill(item.material,(byte)0);}
  });
 }
 public synchronized void closeAppScreen(int id,String reason){finishApp(appScreens.get(id),reason,true);}
 private synchronized void finishApp(AppScreen item,String reason,boolean tellPhone){
  // IDs may be reused; a timeout or decoder callback belongs only to its original binding.
  if(item==null||!appScreens.remove(item.id,item))return;
  item.retire();
  if(tellPhone)try{cast.send(item.config.closeFrame());}catch(IOException ignored){}
  media.execute(()->{if(item.video!=null)item.video.close();});
  listener.appClosed(item.id,reason);
 }
 public void navigate(boolean home){
  int screenId=mainScreen();LyraChannel channel=cast;if(closed.get()||!inputReady||screenId<0||channel==null)return;
  try{channel.sendPair(LyraDesktopProtocol.navigation(screenId,home,true),LyraDesktopProtocol.navigation(screenId,home,false));}catch(IOException e){fail(e);}
 }
 private synchronized void remoteDisconnected(){
  if(closed.get())return;inputReady=false;
  // Control status can follow RTSP teardown; give its precise reason priority.
  timer.schedule(()->end("手机视频连接已中断，点击手机可重新连接"),350,TimeUnit.MILLISECONDS);
 }
 private void fail(Throwable error){if(closed.get())return;String message=error.getMessage();String safe=error instanceof IOException&&message!=null&&message.matches("[\\p{IsHan}\\p{Punct}\\p{N}\\s（）…]+")?message:"桌面连接失败（"+error.getClass().getSimpleName()+"）";end(safe);}
 private void end(String reason){if(!shutdown())return;android.util.Log.i("TabletDesktop",label(reason));listener.ended(label(reason));}
 @Override public void close(){shutdown();}
 private synchronized boolean shutdown(){
  if(!closed.compareAndSet(false,true))return false;
  if(relay!=null){waiting.close();relayConnected=false;relay.clear();launch=null;}
  inputReady=false;
  timer.shutdownNow();if(network!=null)network.close();
  clearOpening();
  java.util.List<AppScreen> closing=new ArrayList<>(appScreens.values());appScreens.clear();
  for(AppScreen item:closing){
   item.retire();
   if(cast!=null)try{cast.send(item.config.closeFrame());}catch(IOException ignored){}
  }
  if(cast!=null){
   if(desktop!=null)cast.closeGracefully(remoteHidden?null:desktop.closeFrame());else cast.close();
  }
  connections.shutdown();
  media.execute(()->{for(AppScreen item:closing)if(item.video!=null)item.video.close();if(video!=null)video.close();});media.shutdown();
  return true;
 }
}
