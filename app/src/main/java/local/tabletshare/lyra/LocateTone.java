// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

/** Original two-note locator. Only local track gain changes, never the stream volume. */
public final class LocateTone {
 public static final int RATE=24000, LIMIT=20000;
 private LocateTone(){}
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
