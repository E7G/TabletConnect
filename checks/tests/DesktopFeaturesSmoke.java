// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;
import java.util.*;
import static local.tabletshare.lyra.LyraProtocol.*;
public final class DesktopFeaturesSmoke {
 public static void main(String[] args)throws Exception{
  String id="1234ABCD",pin=id+"B".repeat(56);
  PcSendRoute ticket=PcSendRoute.forHandheld(2,id,pin);
  boolean[] foreground={true};
  TabletDisplayLease view=new TabletDisplayLease(ticket,ticket.token(),pin,false,()->foreground[0]);
  PcSendRoute phoneRoute=PcSendRoute.forHandheld(1,id,pin);
  TabletDisplayLease phone=TabletDisplayLease.phone(phoneRoute,phoneRoute.token(),pin,()->true);
  if(!phone.live(id,1)||phone.live(id,2)||phone.live("00000000".equals(id)?"11111111":"00000000",1)||
      TabletDisplayLease.phone(phoneRoute,"stale",pin,()->true).live(id,1)||
      TabletDisplayLease.phone(phoneRoute,phoneRoute.token(),pin,()->false).live(id,1))throw new AssertionError("phone binding");
  try{phone.request(id,1);throw new AssertionError("no tablet requests from phone");}
  catch(IllegalStateException expected){}
  phoneRoute.revoke();
  if(phone.live(id,1))throw new AssertionError("revoked phone");
  TabletDisplayLease probe=new TabletDisplayLease(ticket,ticket.token(),pin,true,()->true);
  if(probe.request(id,2)!=null || !Arrays.equals(view.request(id,2),new byte[]{12,2,0,0,0,24,4}))
   throw new AssertionError("SDK display request or probe isolation");
  if(view.live("1234ABCE",2)||view.live(id,1)||view.live("",2)||
     new TabletDisplayLease(ticket,ticket.token(),id+"C".repeat(56),false,()->true).live(id,2)||
     new TabletDisplayLease(ticket,"stale",pin,false,()->true).live(id,2))throw new AssertionError("tablet binding");
  foreground[0]=false;
  try{view.request(id,2);throw new AssertionError("background display");}catch(IllegalStateException expected){}
  foreground[0]=true;ticket.revoke();
  if(view.live(id,2)||probe.live(id,2))throw new AssertionError("stale session");
  byte[] key={4,14,0,0,0,8,1,16,7,26,6,8,4,16,0,24,1,40,1};
  if(!Arrays.equals(key,LyraDesktopProtocol.keyboard(1,7,4,0,true)))throw new AssertionError("App screen BACK down wire");
  byte[] allApps={19,5,0,0,0,8,1,18,1,42};
  if(!Arrays.equals(allApps,LyraDesktopProtocol.searchApps(1,"*")))throw new AssertionError("Original wildcard catalog request");
  byte[] window=LyraDesktopProtocol.appWindow("com.android.settings",19);Map<Integer,Object> config=fields(Arrays.copyOfRange(window,5,window.length));
  if(window[0]!=62||!Long.valueOf(1).equals(config.get(1))||!Long.valueOf(19).equals(config.get(9))||config.containsKey(5)||config.containsKey(6)||config.containsKey(7)||config.containsKey(11)||!"com.android.settings".equals(DesktopApps.string(config,4)))throw new AssertionError("Mac parallel screen allocation request");
  byte[] rows=concat(number(1,9),bytes(2,concat(text(1,"com.android.settings"),text(2,"设置"))),bytes(2,concat(text(1,"com.android.calculator2"),text(2,"计算器"))),bytes(2,concat(text(1,"com.android.settings"),text(2,"duplicate"))));
  List<DesktopApps.App> apps=DesktopApps.searchResult(rows);if(apps.size()!=2||!apps.get(1).name.equals("计算器"))throw new AssertionError("repeated apps/dedup");
  if(DesktopApps.validId("intent://bad")||DesktopApps.validId("../../tmp")||DesktopApps.validId(""))throw new AssertionError("untrusted app id");
  for(byte[] bad:new byte[][]{{18,100,1},{18,-1,-1,-1,-1,-1,-1,-1,-1,-1,2},{0},{15}})try{DesktopApps.searchResult(bad);throw new AssertionError("malformed accepted");}catch(IllegalArgumentException expected){}
  try{DesktopApps.repeated(concat(bytes(2,new byte[0]),bytes(2,new byte[0])),2,1);throw new AssertionError("row bound");}catch(IllegalArgumentException expected){}
  System.out.println("PASS navigation key wire, independent app request, repeated metadata, malformed data and app ID bounds");
 }
}
