// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;
import android.view.Surface;
import com.xiaomi.mirrorcontrol.MirrorControl;
import java.io.IOException;
import java.util.Arrays;

/** Prefer the original sink if bundled. Otherwise use protected WFD only. */
public final class DesktopVideo extends com.xiaomi.mirrorcontrol.MirrorControlSink implements AutoCloseable {
 public interface Listener {void connected();void firstFrame();void disconnected();void error(String text);}
 private final Listener listener;
 private MirrorControl nativeApi;
 private WfdReceiver fallback;
 private long option,handle;
 private volatile boolean closed;
 private volatile int lastInfo;
 public DesktopVideo(Listener listener){this.listener=listener;}
 public synchronized void start(boolean useNative,java.net.InetAddress local,java.net.InetAddress remote,int port,int width,int height,byte[] keyMaterial,Surface surface)throws IOException{
  if(closed)throw new IOException("视频接收已停止");
  if(handle!=0||fallback!=null)return;
  if(keyMaterial==null||keyMaterial.length<32)throw new IOException("手机未提供加密视频参数");
  if(surface==null||!surface.isValid())throw new IOException("显示区域尚未就绪");
  if(!useNative){
   fallback=new WfdReceiver(local,remote,port,width,height,keyMaterial,surface,new WfdReceiver.Events(){
    @Override public void connected(){if(!closed)listener.connected();}
    @Override public void firstFrame(){if(!closed)listener.firstFrame();}
    @Override public void ended(String status){if(!closed)listener.error(status);}
   });
   fallback.start();
   return;
  }
  String host=remote.getHostAddress();
  try{nativeApi=new MirrorControl();option=nativeApi.createMirrorOption();}catch(LinkageError error){android.util.Log.e("TabletDesktop","JNI initialization",error);throw error;}
  if(option==0)throw new IOException("无法创建视频接收器");
  nativeApi.setMirrorLogInfo(option,option);
  // Original p4.c splits the authenticated control-channel material directly.
  byte[] key=Arrays.copyOfRange(keyMaterial,0,16),iv=Arrays.copyOfRange(keyMaterial,16,32);
  try{nativeApi.setMirrorOptionByte(option,41,key,16);nativeApi.setMirrorOptionByte(option,7,key,16);nativeApi.setMirrorOptionByte(option,8,iv,16);}
  finally{Arrays.fill(key,(byte)0);Arrays.fill(iv,(byte)0);}
  for(int[] setting:new int[][]{{43,3},{9,0},{12,4},{13,256},{14,3},{15,0},{16,0},{33,3},{19,0},{37,60},{39,200}})nativeApi.setMirrorOption(option,setting[0],setting[1]);
  handle=nativeApi.createSinkMirror(this,host,port,0,surface,option);
  if(handle==0)throw new IOException("视频接收器初始化失败");
  for(int[] setting:new int[][]{{257,width},{258,height},{259,60},{273,-1},{274,-1},{275,-1},{272,-1},{262,48000},{264,2},{265,16},{263,3},{261,192000},{267,2}})nativeApi.setDeviceInfo(handle,setting[0],setting[1]);
  if(!nativeApi.startSinkMirror(handle))throw new IOException("无法启动加密视频连接");
 }
 public void onSinkConnected(){if(!closed)listener.connected();}
 public void onSinkDisconnected(){if(!closed)listener.disconnected();}
 public void onSinkError(int code,int extra){if(!closed)listener.error("视频接收失败（"+code+" / "+extra+"）");}
 public void onSinkInfo(int code,long value){if(!closed){lastInfo=code;android.util.Log.i("TabletMedia","info="+code);if(code==100002)listener.firstFrame();}}
 public void onSinkInfo(int code,long value,long extra){onSinkInfo(code,value);}
 public void onSinkTsStreamData(byte[] data){}
 synchronized void relaySurface(Surface value,Runnable rendered)throws IOException{
  if(closed)return;
  if(fallback==null)throw new IOException("显示区域已变化，请重新接力");
  fallback.surface(value,rendered);
 }
 public synchronized void surface(Surface value)throws IOException{if(closed)return;if(fallback!=null){fallback.surface(value);return;}if(handle!=0&&value!=null&&value.isValid()&&!nativeApi.updateOutputSurface(handle,value))throw new IOException("视频显示区域切换失败");}
 @Override public synchronized void close(){
  if(closed)return;closed=true;
  if(fallback!=null){fallback.close();fallback=null;}
  if(nativeApi!=null){if(handle!=0){nativeApi.stopSinkMirror(handle);nativeApi.closeSinkMirror(handle);handle=0;}if(option!=0){nativeApi.releaseMirrorLogInfo(option);nativeApi.closeMirrorOption(option);option=0;}}
 }
}
