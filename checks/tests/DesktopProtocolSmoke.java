// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.*;

public final class DesktopProtocolSmoke {
 public static void main(String[] args)throws Exception{
  WfdCheck.run();
  ScreenCheck.run();
  if(!"44[1n,2b]".equals(LyraDesktopProtocol.controlLayout(new byte[]{8,99,18,2,65,66})))throw new AssertionError("structure only");
  if(!"44".equals(LyraDesktopProtocol.controlLayout(new byte[]{18,127})))throw new AssertionError("truncated fields");
  if(!"44".equals(LyraDesktopProtocol.controlLayout(new byte[4097])))throw new AssertionError("control size cap");
  if(!"44[6b:5(1n,2b)]".equals(LyraDesktopProtocol.controlLayout(new byte[]{50,5,8,1,18,1,65})))throw new AssertionError("nested shape");
  // Independent wire vectors: type 12, LE payload length, session 1, screen 7, action 5.
  byte[] destroy={12,6,0,0,0,8,1,16,7,24,5};
  if(!Arrays.equals(destroy,LyraDesktopProtocol.destroyDesktop(1,7)))throw new AssertionError("destroy wire");
  byte[] move={34,26,0,0,0,8,1,16,7,24,2,34,6,8,100,16,50,24,0,45,0,0,-128,63,53,0,0,-128,63,56,1};
  if(!Arrays.equals(move,LyraDesktopProtocol.fingers(1,7,2,new int[]{0},new int[]{100},new int[]{50},1,1)))throw new AssertionError("finger MOVE wire");
  byte[] back={9,6,0,0,0,8,7,16,1,24,1};
  if(!Arrays.equals(back,LyraDesktopProtocol.navigation(7,false,true)))throw new AssertionError("BACK down");
  byte[] home=back.clone();home[10]=0;
  if(!Arrays.equals(home,LyraDesktopProtocol.navigation(7,true,true)))throw new AssertionError("HOME down");
  home[8]=0;if(!Arrays.equals(home,LyraDesktopProtocol.navigation(7,true,false)))throw new AssertionError("HOME up must be a separate frame");
  for(int action:new int[]{0,1,3}){byte[] expected=move.clone();expected[10]=(byte)action;
   if(!Arrays.equals(expected,LyraDesktopProtocol.fingers(1,7,action,new int[]{0},new int[]{100},new int[]{50},1,1)))throw new AssertionError("touch edges/cancel");}
  byte[] two=LyraDesktopProtocol.fingers(1,7,261,new int[]{2,9},new int[]{100,110},new int[]{50,60},1,1);
  // ACTION_POINTER_DOWN has index 1 in the high byte, encoded as varint 0x85 0x02.
  if(two[10]!=(byte)0x85||two[11]!=2||two[two.length-1]!=2)throw new AssertionError("pointer index/count lost");
  for(int action:new int[]{0,1,517})try{LyraDesktopProtocol.fingers(1,7,action,new int[]{2,9},new int[]{100,110},new int[]{50,60},1,1);throw new AssertionError("invalid pointer action accepted");}catch(IllegalArgumentException expected){}
  if(LyraDesktopProtocol.mapCoordinate(250,500,1200)!=600||LyraDesktopProtocol.mapCoordinate(-20,500,1200)!=0||LyraDesktopProtocol.mapCoordinate(600,500,1200)!=1199)throw new AssertionError("scaled/clamped pointer");
  byte[] joined=LyraProtocol.concat(new byte[]{0,0,0,0,0},destroy,new byte[]{5,2,0,0,0,24,3});
  for(int split=0;split<=joined.length;split++){
   LyraDesktopProtocol.Decoder decoder=new LyraDesktopProtocol.Decoder();List<Integer> types=new ArrayList<>();
   LyraDesktopProtocol.Receiver receive=(type,data)->{types.add(type);if(type==12&&!Arrays.equals(data,Arrays.copyOfRange(destroy,5,destroy.length)))throw new AssertionError("payload changed");};
   decoder.accept(Arrays.copyOfRange(joined,0,split),receive);decoder.accept(Arrays.copyOfRange(joined,split,joined.length),receive);
   if(!types.equals(Arrays.asList(0,12,5)))throw new AssertionError("fragment boundary "+split);
  }
  LyraDesktopProtocol.Decoder bytewise=new LyraDesktopProtocol.Decoder();List<Integer> types=new ArrayList<>();
  for(byte b:joined)bytewise.accept(new byte[]{b},(type,data)->types.add(type));
  if(types.size()!=3)throw new AssertionError("bytewise decode");
  for(byte[] bad:new byte[][]{{5,-1,-1,-1,-1},{5,1,0,16,0}}){
   try{new LyraDesktopProtocol.Decoder().accept(bad,(type,data)->{});throw new AssertionError("invalid length accepted");}catch(IOException expected){}
  }
  LyraChannel channel=new LyraChannel("test",new byte[0],new LyraChannel.Listener(){public void state(String s){}public void opened(){}public void received(byte[] b){}});
  Field id=LyraChannel.class.getDeclaredField("localNetId");id.setAccessible(true);
  if(id.getInt(channel)!=0x170002)throw new AssertionError("anonymous request ID mismatch");
  Field opened=LyraChannel.class.getDeclaredField("opened");opened.setAccessible(true);opened.setBoolean(channel,true);
  Field queue=LyraChannel.class.getDeclaredField("outgoing");queue.setAccessible(true);
  channel.sendPair(back,home);
  Queue<?> events=(Queue<?>)queue.get(channel);if(events.size()!=2||!Arrays.equals((byte[])events.poll(),back)||!Arrays.equals((byte[])events.poll(),home))throw new AssertionError("key edge packet boundaries");
  channel.closeGracefully(destroy);
  try{channel.send(destroy);throw new AssertionError("send accepted during close");}catch(IOException expected){}
  if(((Queue<?>)queue.get(channel)).size()!=1)throw new AssertionError("final message was lost");
  channel.close();channel.close();
  if(!DesktopRemoteState.interruption(15,new byte[]{8,5},0).contains("主动断开"))throw new AssertionError("phone disconnect");
  if(!DesktopRemoteState.interruption(15,new byte[]{8,2,48,1},0).contains("息屏"))throw new AssertionError("screen off");
  if(!DesktopRemoteState.interruption(15,new byte[]{8,6,48,1},0).contains("锁屏"))throw new AssertionError("keyguard locked");
  if(DesktopRemoteState.interruption(15,new byte[]{8,2,48,0},0)!=null||DesktopRemoteState.interruption(15,new byte[]{8,6},0)!=null)throw new AssertionError("screen on/unlock must not interrupt");
  if(DesktopRemoteState.interruption(15,new byte[]{8,4,48,1},0)!=null||DesktopRemoteState.interruption(18,new byte[]{16,26},0)!=null)throw new AssertionError("privacy/call events are not disconnect");
  if(DesktopRemoteState.interruption(5,new byte[]{16,7,24,3},0)!=null||DesktopRemoteState.interruption(5,new byte[]{24,2},0)!=null)throw new AssertionError("unrelated screen state");
  if(!DesktopRemoteState.interruption(5,new byte[]{24,3},0).contains("关闭桌面"))throw new AssertionError("current screen hidden");
  System.out.println("PASS: original finger/navigation wire vectors, pointer index/cancel, coordinate scaling, all split boundaries, malformed lengths, anonymous ID and final-message queue");
 }
}
