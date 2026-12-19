// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;
import java.util.Map;
import static local.tabletshare.lyra.LyraProtocol.*;

/** Original DeviceStatus/ScreenConfiguration messages; no heuristic based on black frames. */
public final class DesktopRemoteState {
 private DesktopRemoteState(){}
 private static int value(Map<Integer,Object> fields,int tag,int fallback){Object v=fields.get(tag);return v instanceof Long?((Long)v).intValue():fallback;}
 public static String interruption(int type,byte[] data,int currentScreen){
  if(type!=15&&type!=5)return null;
  Map<Integer,Object> f=fields(data);
  if(type==15){
   int kind=value(f,1,-1);boolean enabled=value(f,6,0)!=0;
   if(kind==5)return "手机已主动断开妙享桌面，点击手机可重新连接";
   if(kind==6&&enabled)return "手机已锁屏，解锁后可重新连接";
   if(kind==2&&enabled)return "手机已息屏，亮屏并解锁后可重新连接";
  }else if(currentScreen>=0&&Long.valueOf(0).equals(f.getOrDefault(4,0L))&&Long.valueOf(currentScreen).equals(f.getOrDefault(2,0L))&&Long.valueOf(3).equals(f.get(3))){
   return "手机已关闭桌面，点击手机可重新连接";
  }
  return null;
 }
}
