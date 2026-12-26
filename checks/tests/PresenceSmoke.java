// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;
import java.util.Arrays;
import static local.tabletshare.lyra.LyraProtocol.*;
public final class PresenceSmoke {
 public static void main(String[] args) {
  int tag=0x2356;
  byte[] flags=new byte[]{0,0,0x23,0x56,30,0x40,0,1,3};
  byte[] a=bytes(14,concat(text(1,"miLyraShare"),text(2,"com.miui.mishare.connectivity"),bytes(3,flags),number(4,1)));
  byte[] b=bytes(14,concat(text(1,"miLyraShare"),text(2,"pcmanager"),bytes(3,flags),number(4,1)));
  byte[] c=bytes(14,concat(text(1,"miLyraShare"),text(2,"com.xiaomi.hyperConnect"),bytes(3,flags),number(4,1)));
  if(LyraNetworking.shareServices(false).length!=0) throw new AssertionError("idle device visible");
  if(!Arrays.equals(concat(a,b,c), LyraNetworking.shareServices(true,tag,false))) throw new AssertionError("invalid active services");
  if(LyraNetworking.shareServices(false).length!=0) throw new AssertionError("failed to withdraw");
  byte[] transfer=concat(
      bytes(14,concat(text(1,"miLyraShareTransfer"),text(2,"com.miui.mishare.connectivity"),number(4,1))),
      bytes(14,concat(text(1,"miLyraShareTransfer"),text(2,"pcmanager"),number(4,1))),
      bytes(14,concat(text(1,"miLyraShareTransfer"),text(2,"com.xiaomi.hyperConnect"),number(4,1))));
  if(!Arrays.equals(concat(a,b,c,transfer),LyraNetworking.shareServices(true,tag,true))||
     LyraNetworking.shareServices(false,tag,true).length!=0)throw new AssertionError("active PC service gate");
  long v1=LyraNetworking.nextStateVersion(0L),v2=LyraNetworking.nextStateVersion(v1);
  long v3=LyraNetworking.nextStateVersion(v2+500L);
  if(v1<=0||v2<=v1||v3<=v2+500L||v3>Integer.MAX_VALUE)throw new AssertionError("state version monotonicity");
  byte[] packet=LyraProtocol.request("01020304","Test Pad",2,true);
  byte[] outer=(byte[])fields(Arrays.copyOfRange(packet,4,packet.length)).get(2);
  byte[] physical=(byte[])fields(outer).get(2);
  java.util.Map<Integer,Object> sync=fields((byte[])fields(physical).get(3));
  if(!Long.valueOf(128).equals(sync.get(3))||!sync.get(3).equals(sync.get(5))||
      !Long.valueOf(384).equals(fields((byte[])sync.get(2)).get(9)))throw new AssertionError("LAN declaration");
  if(!Long.valueOf(2).equals(fields((byte[])sync.get(2)).get(5))||
     !Long.valueOf(1).equals(fields((byte[])sync.get(2)).get(3)))throw new AssertionError("LAN sync must still identify a tablet");
  if(!Arrays.equals(LyraNetworking.tabletShare(true,0x2356),concat(
      bytes(14,concat(text(1,"miLyraShare"),text(2,"com.miui.mishare.connectivity"),
      bytes(3,new byte[]{0,0,0x23,0x56,30,64,0,1,3}),number(4,1))),
      bytes(14,concat(text(1,"miLyraShareTransfer"),text(2,"com.miui.mishare.connectivity"),number(4,1))))))
    throw new AssertionError("tablet must not use PC file services");
  System.out.println("PASS: LAN medium consistency, gated PC Express presence and withdrawal");
 }
}
