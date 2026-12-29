// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

/** Original two-note locator. Only local track gain changes, never the stream volume. */
public final class LocateTone {
 public static final int RATE=24000, LIMIT=20000, COOLDOWN=30000;
 private LocateTone(){}
 // OS 4 DeviceConstants.RingFindState (notification method 4). These
 // codes describe playback termination, not the START/STOP request result.
 public enum End {
  NOTIFICATION(303), BUTTON(303), REMOTE(101), TIMEOUT(302), FOCUS(301),
  POLICY(300), RELEASE(300), ERROR(300);
  public final int state;
  End(int state){this.state=state;}
 }
 // One object per successful start, including when multiple authenticated
 // children observe the same player. Never retain a device or an Activity.
 public static final class Playback {
  private volatile End ended;
  public synchronized void finish(End cause){
   if(ended==null)ended=java.util.Objects.requireNonNull(cause);
  }
  public int state(){
   End value=ended;
   return value==null?CenterChannel.RINGING:value.state;
  }
 }
 // Elapsed time only. Round up so the UI never invites a tap early.
 public static int cooldownSeconds(long started,long now){
  if(started<0)return 0;
  if(now<started)return COOLDOWN/1000;
  long age=now-started;
  return age>=COOLDOWN?0:(int)((COOLDOWN-age+999)/1000);
 }
 public static boolean rejectEarly(int method,boolean sameOwnerPlaying,long started,long now){
  return method==CenterChannel.START&&!sameOwnerPlaying&&cooldownSeconds(started,now)>0;
 }
 public static boolean audible(boolean granted,boolean alarm,boolean idle,boolean unrestricted,
                               boolean normal,boolean vibrate,boolean audibleStream,long elapsed){
  return granted&&idle&&unrestricted&&audibleStream&&elapsed>=0&&elapsed<LIMIT&&
      (normal||(vibrate&&alarm));
 }
 public static float gain(long elapsed){
  return elapsed<0||elapsed>=LIMIT?0f:Math.min(.72f,.12f+.06f*(elapsed/500));
 }
 public static short[] samples(){
  short[] sound=new short[RATE*2];
  for(int i=0;i<sound.length;i++){
   double t=(double)i/RATE;
   int note=(int)(t/.36);
   double x=t-note*.36;
   if(note>=4||x>=.28)continue;
   double envelope=Math.min(1,Math.min(x/.015,(.28-x)/.045));
   double freq=note%2==0?740:988;
   sound[i]=(short)(24500*envelope*Math.sin(2*Math.PI*freq*x));
  }
  return sound;
 }
}
