// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare;

import android.app.*;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import local.tabletshare.lyra.*;

/** A system document task for one phone screen. The service keeps the shared session alive. */
public final class PhoneAppActivity extends androidx.activity.ComponentActivity implements SurfaceHolder.Callback {
 private DesktopConnectionService owner;private DesktopSession session;private DesktopConnectionService.AppScreen screen;
 private int id,width,height;private boolean bound,closing,surfaceReady,stopped;private MotionEvent last;
 private PhoneWindowBar windowBar;private SurfaceView surface;private FrameLayout area;private View cover;private local.tabletshare.ui.PhoneAppChrome chrome;private PhoneAppsDialog appChooser;
 private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
 @Override public void onCreate(Bundle state){super.onCreate(state);Ui.window(this);id=getIntent().getIntExtra("screen",-1);if(id<0){finishAndRemoveTask();return;}
  getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON|WindowManager.LayoutParams.FLAG_SECURE);
  windowBar=new PhoneWindowBar(this);area=new FrameLayout(this);area.setBackgroundColor(0xff111111);surface=new SurfaceView(this);surface.setContentDescription("手机应用画面");area.addView(surface,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
  cover=new View(this);cover.setBackgroundColor(0xff111111);cover.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);area.addView(cover,new FrameLayout.LayoutParams(-1,-1));
  surface.setOnTouchListener((v,e)->touch(e));surface.getHolder().addCallback(this);area.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->fit());
  chrome=new local.tabletshare.ui.PhoneAppChrome(this,area,windowBar);chrome.onPin=()->pin();chrome.onClose=()->closeWindow();chrome.onPhoneBack=()->{cancel();if(session!=null)session.keyPair(id,KeyEvent.KEYCODE_BACK,0);};chrome.onApps=()->{if(owner!=null&&!closing){if(appChooser!=null)appChooser.dismiss();appChooser=new PhoneAppsDialog(this,owner);appChooser.show(()->appChooser=null);}};
  setContentView(chrome.view());bound=bindService(new Intent(this,DesktopConnectionService.class),binding,BIND_AUTO_CREATE);
 }
 private final ServiceConnection binding=new ServiceConnection(){
  public void onServiceConnected(ComponentName name,IBinder binder){if(closing)return;owner=((DesktopConnectionService.LocalBinder)binder).owner();session=owner.session();screen=owner.screen(id);
   if(session==null||screen==null||!screen.document.equals(getIntent().getData())){end("此手机应用窗口已结束");return;}
   screen.attached=true;
   width=screen.width;height=screen.height;chrome.setTitle(screen.app.name);setTitle("手机 · "+screen.app.name);setTaskDescription(new ActivityManager.TaskDescription("手机 · "+screen.app.name));surface.setContentDescription("手机应用画面："+screen.app.name);fit();owner.observe(events);windowBar.bind(owner);if(surfaceReady&&!stopped)owner.attach(id,surface.getHolder().getSurface());if(screen.ready)events.appReady(id);
  }
  public void onServiceDisconnected(ComponentName name){owner=null;end("手机连接已结束");}
 };
 private final DesktopSession.Listener events=new DesktopSession.Listener(){
  public void status(String text){}public void size(int w,int h){}public void ready(){}
  public void ended(String reason){end(reason);}
  public void appSize(int value,int w,int h){
   if(closing||id!=value||(width==w&&height==h))return;
   cancel();width=w;height=h;fit();
  }
  public void appReady(int value){if(closing||id!=value)return;cover.setVisibility(View.GONE);chrome.setStatus("手机应用已连接");surface.requestFocus();}
  public void appClosed(int value,String reason){if(value==id)end(reason);}
  public void notice(String text){if(!closing&&hasWindowFocus())Toast.makeText(PhoneAppActivity.this,text,Toast.LENGTH_LONG).show();}
 };
 private void end(String reason){if(closing)return;cancel();closing=true;Toast.makeText(this,reason,Toast.LENGTH_SHORT).show();finishAndRemoveTask();}
 private void closeWindow(){cancel();if(session!=null)session.closeAppScreen(id,"应用窗口已关闭");closing=true;finishAndRemoveTask();}
 private void pin(){if(screen==null||owner==null||owner.target()==null)return;PinnedPhoneApps store=new PinnedPhoneApps(this);try{PinnedPhoneApps.Pin pin=store.save(owner.target().id,screen.app);chrome.confirmPin(screen.app.name,()->{try{if(!store.pinHome(pin,screen.app.icon))Toast.makeText(this,"当前桌面不支持添加快捷方式",Toast.LENGTH_LONG).show();}catch(RuntimeException error){Toast.makeText(this,"入口已保存，桌面快捷方式未添加",Toast.LENGTH_LONG).show();}});}catch(RuntimeException error){Toast.makeText(this,"固定入口未保存，请重试",Toast.LENGTH_LONG).show();}}
 private void fit(){if(width<=0||height<=0||area.getWidth()<=0||area.getHeight()<=0)return;float scale=Math.min((float)area.getWidth()/width,(float)area.getHeight()/height);int w=Math.max(1,Math.round(width*scale)),h=Math.max(1,Math.round(height*scale));FrameLayout.LayoutParams p=(FrameLayout.LayoutParams)surface.getLayoutParams();if(p.width!=w||p.height!=h){cancel();p.width=w;p.height=h;surface.setLayoutParams(p);}}
 private boolean touch(MotionEvent event){if(closing||session==null||!session.ready(id))return false;int action=event.getActionMasked();if(action==MotionEvent.ACTION_DOWN){cancel();surface.requestFocus();surface.getParent().requestDisallowInterceptTouchEvent(true);}else if(last==null)return true;
  boolean sent=send(event);if(last!=null){last.recycle();last=null;}if(sent&&action!=MotionEvent.ACTION_UP&&action!=MotionEvent.ACTION_CANCEL)last=action==MotionEvent.ACTION_POINTER_UP?DesktopActivity.remainingTouches(event):MotionEvent.obtainNoHistory(event);else surface.getParent().requestDisallowInterceptTouchEvent(false);return true;
 }
 private boolean send(MotionEvent e){if(session==null||surface.getWidth()<=0||surface.getHeight()<=0)return false;int n=e.getPointerCount();int[] ids=new int[n],x=new int[n],y=new int[n];for(int i=0;i<n;i++){ids[i]=e.getPointerId(i);x[i]=LyraDesktopProtocol.mapCoordinate(e.getX(i),surface.getWidth(),width);y[i]=LyraDesktopProtocol.mapCoordinate(e.getY(i),surface.getHeight(),height);}return session.touch(id,e.getAction(),ids,x,y,e.getXPrecision()*width/surface.getWidth(),e.getYPrecision()*height/surface.getHeight());}
 private void cancel(){if(last==null)return;MotionEvent e=last;last=null;e.setAction(MotionEvent.ACTION_CANCEL);try{send(e);}finally{e.recycle();surface.getParent().requestDisallowInterceptTouchEvent(false);}}
 public void surfaceCreated(SurfaceHolder holder){surfaceReady=true;if(owner!=null&&!closing&&!stopped)owner.attach(id,holder.getSurface());}
 public void surfaceChanged(SurfaceHolder holder,int format,int w,int h){}
 public void surfaceDestroyed(SurfaceHolder holder){cancel();surfaceReady=false;if(owner!=null&&!closing)owner.detach(id);}
 @Override protected void onResume(){super.onResume();stopped=false;if(owner!=null&&!closing&&surfaceReady){owner.attach(id,surface.getHolder().getSurface());}}
 @Override protected void onStop(){stopped=true;cancel();if(owner!=null&&!closing)owner.detach(id);super.onStop();}
 @Override public void onBackPressed(){closeWindow();}
 @Override protected void onDestroy(){if(windowBar!=null)windowBar.unbind();if(appChooser!=null)appChooser.dismiss();if(owner!=null){owner.forget(events);if(isFinishing()&&!closing&&session!=null)session.closeAppScreen(id,"应用窗口已关闭");}if(bound)unbindService(binding);super.onDestroy();}
}
