// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare;

import android.app.*;
import android.content.*;
import android.graphics.ImageFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.*;
import android.view.Surface;
import local.tabletshare.lyra.*;
import java.util.*;
import java.util.function.Consumer;

/** Device-level connection owner. Activities own surfaces and focus, never authentication. */
public final class DesktopConnectionService extends Service {
 public static final String STOP="io.github.e7g.tabletconnect.DISCONNECT_DESKTOP";
 public final class LocalBinder extends Binder {public DesktopConnectionService owner(){return DesktopConnectionService.this;}}
 public static final class AppScreen {
  final android.net.Uri document=android.net.Uri.parse("tabletconnect://window/"+UUID.randomUUID());
  boolean attached;
  public final int id;public int width,height;public final DesktopApps.App app;public boolean ready;
  AppScreen(int id,String app,String name,int w,int h){this.id=id;this.app=new DesktopApps.App(app,name,null);width=w;height=h;}
 }
 private final Handler main=new Handler(Looper.getMainLooper());
 private final Set<DesktopSession.Listener> listeners=new LinkedHashSet<>();
 private final PhoneAppTrial appTrial=new PhoneAppTrial(this);
 public PhoneAppTrial appTrial(){return appTrial;}
 @Override public void onCreate(){super.onCreate();listeners.add(appTrial);}
 private final Map<Integer,AppScreen> screens=new LinkedHashMap<>();
 private final Map<Integer,ImageReader> parking=new HashMap<>();
 // Main-thread admission check for explicit launches from phone reminders.
 private static boolean desktopBusy;
 static boolean desktopBusy(){return desktopBusy;}
 private DesktopSession session;private LanDiscovery.Target target;
 private DesktopFloatingWindow floating;
 private final Map<Integer,DesktopFloatingWindow> appFloating=new LinkedHashMap<>();
 private String status="尚未连接手机";private int width=1200,height=2608,epoch;private boolean mainOwned;
 private List<DesktopApps.App> apps=new ArrayList<>(),recent=new ArrayList<>();private boolean catalogLoaded;
 public List<AppScreen> appWindows(){return new ArrayList<>(screens.values());}
 @Override public IBinder onBind(Intent intent){return new LocalBinder();}
 @Override public int onStartCommand(Intent intent,int flags,int id){if(intent!=null&&STOP.equals(intent.getAction()))disconnect("已断开妙享桌面");else foreground();return START_NOT_STICKY;}
 private void foreground(){NotificationManager manager=getSystemService(NotificationManager.class);manager.createNotificationChannel(new NotificationChannel("desktop_connection","妙享桌面连接",NotificationManager.IMPORTANCE_LOW));
  PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,DesktopActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
  PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,DesktopConnectionService.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
  boolean ready=session!=null&&session.ready(session.mainScreen());
  startForeground(34,new Notification.Builder(this,"desktop_connection").setSmallIcon(android.R.drawable.ic_menu_view).setContentTitle(ready?"妙享桌面已连接":"正在连接妙享桌面").setContentText(ready?"手机窗口共用此连接":"等待手机授权和画面").setContentIntent(open).addAction(new Notification.Action.Builder(null,"断开",stop).build()).setOngoing(true).build());
 }
 public DesktopSession session(){return session;}
 public boolean isFloating(){return floating!=null;}
 public boolean showFloating(){
  if(floating!=null)return true;
  if(session==null||!android.provider.Settings.canDrawOverlays(this))return false;
  DesktopFloatingWindow next=new DesktopFloatingWindow(this);floating=next;
  try{next.show();return true;}catch(RuntimeException error){floating=null;next.close();android.util.Log.w("TabletDesktop","Floating window unavailable",error);return false;}
 }
 public void dismissFloating(){DesktopFloatingWindow old=floating;floating=null;if(old!=null)old.close();if(session!=null)detach(session.mainScreen());}
 @Override public void onConfigurationChanged(android.content.res.Configuration config){super.onConfigurationChanged(config);if(floating!=null)floating.configurationChanged();for(DesktopFloatingWindow window:new ArrayList<>(appFloating.values()))window.configurationChanged();}
 public LanDiscovery.Target target(){return target;}
 public AppScreen screen(int id){return screens.get(id);}
 public boolean catalogLoaded(){return catalogLoaded;}
 public void requestCatalog(){if(session!=null)session.requestAllApps();}
 public void observe(DesktopSession.Listener listener){listeners.add(listener);listener.status(status);if(session==null)return;listener.size(width,height);if(session.ready(session.mainScreen()))listener.ready();listener.apps(apps,false);listener.apps(recent,true);}
 public void forget(DesktopSession.Listener listener){listeners.remove(listener);}
 private void dispatch(int token,Consumer<DesktopSession.Listener> call){main.post(()->{if(token!=epoch)return;for(DesktopSession.Listener listener:new ArrayList<>(listeners))call.accept(listener);});}
 public DesktopSession connect(LanDiscovery.Target phone,Surface output,boolean desktop,String tokenId){
  if(phone.type!=1)throw new IllegalArgumentException();
  if(!desktop)output=parking(-1);
  PcSendRoute route=PeerLinks.INSTANCE.shareRoute(phone);
  String full=PeerLinks.INSTANCE.pinned(phone);
  LyraChannel parent=TextSync.INSTANCE.getChannels().get(phone.id);
  if(tokenId!=null&&(parent==null||route==null||!route.matches(tokenId,1,full)))
   throw new IllegalStateException("手机连接已变更，请重新选择");
  boolean linked=route!=null&&parent!=null&&full!=null;
  TabletDisplayLease lease=linked?TabletDisplayLease.phone(route,route.token(),full,
    ()->TextSync.INSTANCE.getChannels().get(phone.id)==parent):null;
  if(session!=null&&!session.isClosed()){if(!target.id.equals(phone.id))throw new IllegalStateException("请先断开当前手机");if(desktop){mainOwned=true;session.mainSurface(output);}return session;}
  target=phone;mainOwned=desktop;foreground();final int token=++epoch;
  session=new DesktopSession(this,phone,output,new DesktopSession.Listener(){
   public void status(String text){dispatch(token,l->l.status(text));main.post(()->{if(token==epoch)status=text;});}
   public void size(int w,int h){main.post(()->{if(token==epoch){width=w;height=h;}});dispatch(token,l->l.size(w,h));}
   public void ready(){main.post(()->{if(token==epoch&&session!=null&&session.ready(session.mainScreen()))foreground();});dispatch(token,DesktopSession.Listener::ready);}
   public void ended(String reason){main.post(()->{if(token==epoch)disconnect(reason);});}
   public void apps(List<DesktopApps.App> list,boolean isRecent){main.post(()->{if(token==epoch){if(isRecent)recent=list;else {apps=list;catalogLoaded=true;}}});dispatch(token,l->l.apps(list,isRecent));}
   public void appScreen(int id,String app,String name,int w,int h){main.post(()->{if(token!=epoch||session==null)return;screens.put(id,new AppScreen(id,app,name,w,h));launch(id);});dispatch(token,l->l.appScreen(id,app,name,w,h));}
   public void appSize(int id,int w,int h){main.post(()->{
    AppScreen screen=screens.get(id);
    if(token!=epoch||screen==null)return;
    screen.width=w;screen.height=h;
    for(DesktopSession.Listener listener:new ArrayList<>(listeners))listener.appSize(id,w,h);
   });}
   public void appReady(int id){main.post(()->{AppScreen screen=screens.get(id);if(token==epoch&&screen!=null)screen.ready=true;});dispatch(token,l->l.appReady(id));}
   public void appClosed(int id,String reason){main.post(()->{if(token!=epoch)return;DesktopFloatingWindow window=appFloating.remove(id);if(window!=null)window.close();screens.remove(id);releaseParking(id);finishIfUnused();});dispatch(token,l->l.appClosed(id,reason));}
   public void notice(String text){dispatch(token,l->l.notice(text));}
   public void appOpenFailed(String app,String reason){dispatch(token,l->l.appOpenFailed(app,reason));}
   public void appIcon(String app,byte[] icon){dispatch(token,l->l.appIcon(app,icon));}
  },lease,linked?parent:null);desktopBusy=true;session.start();return session;
 }
 public void ownMain(){mainOwned=true;}
 public void leaveMain(boolean changing){if(changing)return;mainOwned=false;finishIfUnused();}
 public void releaseConnectionUi(){finishIfUnused();}
 private void finishIfUnused(){if(!mainOwned&&floating==null&&session!=null&&session.appCount()==0&&!session.opening())disconnect("所有手机窗口已关闭");}
 private Surface parking(int id){ImageReader reader=parking.get(id);if(reader==null){reader=ImageReader.newInstance(16,16,ImageFormat.PRIVATE,3);reader.setOnImageAvailableListener(r->{try(Image image=r.acquireLatestImage()){}catch(IllegalStateException ignored){}},main);parking.put(id,reader);}return reader.getSurface();}
 private void releaseParking(int id){ImageReader reader=parking.remove(id);if(reader!=null)reader.close();}
 public void attach(int id,Surface output){if(session==null)return;if(id==session.mainScreen()||id<0)session.mainSurface(output);else session.attachAppScreen(id,output);}
 public void detach(int id){if(session==null)return;if(id==session.mainScreen()||id<0)session.mainSurface(parking(-1));else if(screens.containsKey(id))session.attachAppScreen(id,parking(id));}
 public boolean openApp(String app,int reason){if(session==null)return false;int id=session.screenForApp(app);if(id>=0){launch(id);return true;}return session.openApp(app,reason);}
 public boolean isAppFloating(int id){return appFloating.containsKey(id);}
 public boolean hasAppWindow(int id){
  AppScreen screen=screens.get(id);
  return screen!=null&&(screen.attached||isAppFloating(id));
 }
 public void closeAppWindow(int id){if(session!=null)session.closeAppScreen(id,"应用窗口已关闭");}
 private void launch(int id){
  AppScreen screen=screens.get(id);
  if(screen==null)return;
  if(!screen.attached&&android.provider.Settings.canDrawOverlays(this)){
   DesktopFloatingWindow existing=appFloating.get(id);if(existing!=null){existing.reveal();return;}
   DesktopFloatingWindow next=new DesktopFloatingWindow(this,id);appFloating.put(id,next);
   try{next.show();return;}catch(RuntimeException error){appFloating.remove(id);next.close();}
  }
  try{
   for(ActivityManager.AppTask task:getSystemService(ActivityManager.class).getAppTasks()){
    ActivityManager.RecentTaskInfo info=task.getTaskInfo();
    if(info!=null&&info.baseIntent!=null&&screen.document.equals(info.baseIntent.getData())){
     task.moveToFront();return;
    }
   }
   startActivity(new Intent(this,PhoneAppActivity.class).putExtra("screen",id).setData(screen.document)
       .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_NEW_DOCUMENT));
   main.postDelayed(()->{
    if(screen==screens.get(id)&&!screen.attached&&!isAppFloating(id))closeAppWindow(id);
   },10000);
  }catch(RuntimeException error){
   closeAppWindow(id);
   android.widget.Toast.makeText(this,"无法打开手机应用窗口，请回到跨端智联重试",android.widget.Toast.LENGTH_LONG).show();
  }
 }
 public void disconnect(String reason){dismissFloating();for(DesktopFloatingWindow window:new ArrayList<>(appFloating.values()))window.close();appFloating.clear();DesktopSession old=session;session=null;desktopBusy=false;epoch++;status=reason;catalogLoaded=false;screens.clear();apps=new ArrayList<>();recent=new ArrayList<>();if(old!=null)old.close();for(ImageReader reader:parking.values())reader.close();parking.clear();for(DesktopSession.Listener listener:new ArrayList<>(listeners))listener.ended(reason);stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
 @Override public void onTaskRemoved(Intent root){
  if(root!=null&&root.getComponent()!=null){
   String name=root.getComponent().getClassName();
   if(PhoneAppActivity.class.getName().equals(name)){
    int id=root.getIntExtra("screen",-1); AppScreen item=screen(id);
    if(session!=null&&item!=null&&item.document.equals(root.getData()))closeAppWindow(id);
   }else if(DesktopActivity.class.getName().equals(name)){mainOwned=false;finishIfUnused();}
  }
  super.onTaskRemoved(root);
 }
 @Override public void onDestroy(){if(session!=null)disconnect("妙享桌面服务已停止");main.removeCallbacksAndMessages(null);super.onDestroy();}
}
