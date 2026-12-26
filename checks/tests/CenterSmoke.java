// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import static local.tabletshare.lyra.LyraProtocol.*;
public final class CenterSmoke {
 private static byte[] announce(int type,String fullId) {
  byte[] dev=concat(number(2,type),text(3,fullId));
  return concat(new byte[]{0},number(1,1),bytes(5,concat(number(1,1),bytes(2,dev))));
 }
 public static void main(String[] args) throws Exception {
  for(int mask=0; mask<32; mask++){
   int count=(mask&1)==0?0:2;
   boolean connecting=(mask&2)!=0,saved=(mask&4)!=0,files=(mask&8)!=0,text=(mask&16)!=0;
   if(!"解锁后查看".equals(CenterTileStatus.subtitle(true,count,connecting,saved,files,text)))
       throw new AssertionError("lock-screen disclosure");
   String label=CenterTileStatus.subtitle(false,count,connecting,saved,files,text);
   String expected=count==0?(connecting?"正在验证":saved?"等待上线":"打开设备中心")
        :files?"文件待确认":text?"正在接收文字":"已同步 2 台";
   if(!expected.equals(label))throw new AssertionError("incorrect tile status");
  }
  System.out.println("PASS: tile verified count, pending file/text, stale hints, lock redaction (64 combinations)");
  String selected="ABCD1234",device=selected+"A".repeat(56);
  PcSendRoute ticket=new PcSendRoute(4,selected,device), reconnect=new PcSendRoute(4,selected,device);
  String shortcut=ticket.shortcut();
  if(!ticket.selectedBy(shortcut)||ticket.selectedBy(null)||ticket.selectedBy(ticket.token())||
     ticket.selectedBy(device)||ticket.selectedBy("")||reconnect.selectedBy(shortcut)||
     shortcut.contains(ticket.token())||shortcut.contains(device))throw new AssertionError("external selector isolation");
  if(!ticket.matches(ticket.token(),4,device) || ticket.matches(null,4,device) ||
      ticket.matches(ticket.token(),21,device) || ticket.matches(ticket.token(),14,device) ||
      ticket.matches(ticket.token(),4,selected+"B".repeat(56)) ||
      reconnect.matches(ticket.token(),4,device)) throw new AssertionError("wrong PC selected");
  PcSendRoute macTicket=new PcSendRoute(14,selected,device);
  if(!macTicket.matches(macTicket.token(),14,device)||macTicket.matches(macTicket.token(),4,device))
    throw new AssertionError("macOS session isolation");
  macTicket.revoke();
  if(macTicket.live()||macTicket.matches(macTicket.token(),14,device))throw new AssertionError("revoked macOS transfer");
  PcSendRoute tabletTicket=PcSendRoute.forHandheld(2,selected,device);
  if(!tabletTicket.matches(tabletTicket.token(),2,device)||tabletTicket.matches(tabletTicket.token(),4,device)||
     tabletTicket.matches(tabletTicket.token(),1,device)||tabletTicket.matches(tabletTicket.token(),2,selected+"B".repeat(56)))
    throw new AssertionError("tablet session isolation");
  tabletTicket.revoke();
  if(tabletTicket.selectedBy(tabletTicket.shortcut()))throw new AssertionError("revoked tablet shortcut");
  if(tabletTicket.live())throw new AssertionError("tablet revocation");
  try{PcSendRoute.forHandheld(21,selected,device);throw new AssertionError("wrong route");}
  catch(IllegalArgumentException expected){}
  ticket.revoke();
  if(ticket.selectedBy(shortcut))throw new AssertionError("revoked PC shortcut");
  System.out.println("PASS: session-local Android Sharesheet IDs, reconnect, revocation and private token separation");
  if(ticket.live()||ticket.matches(ticket.token(),4,device))throw new AssertionError("revoked PC transfer");
  for(int type:new int[]{1,2,3,0}){
   try{new PcSendRoute(type,selected,device);throw new AssertionError("non-PC destination");}
   catch(IllegalArgumentException expected){}
  }
  System.out.println("PASS: directed PC session token, type, certificate, reconnection and revocation");

  byte[] addr=LyraNetworking.route(new java.net.InetSocketAddress("192.168.1.7",18832));
  if(!java.util.Arrays.equals(addr,concat(number(25,18832),text(35,"192.168.1.7"))))throw new AssertionError("missing LAN address");
  for(String ip:new String[]{"127.0.0.1","0.0.0.0","203.0.113.12","::1"}){
   if(LyraNetworking.route(new java.net.InetSocketAddress(ip,18832)).length!=0)throw new AssertionError("wrong address scope");
  }
  if(LyraNetworking.route(null).length!=0)throw new AssertionError("inactive route");
  byte[] control=LyraProtocol.bytes(6,LyraProtocol.concat(LyraProtocol.number(1,1920),LyraProtocol.number(2,1080),
   LyraProtocol.number(3,1),LyraProtocol.number(4,2),LyraProtocol.text(5,"private-name"),LyraProtocol.text(6,"unprinted")));
  java.util.ArrayList<byte[]> replies=new java.util.ArrayList<>();
  class TestPad implements SynergyProtocol.Pad {
   boolean live=true;int clicks,arrows;
   public boolean active(){return live;}
   public void status(String text){}
   public void observed(int t,boolean v){}
   public void ended(){live=false;}
   public void pointer(float dx,float dy,boolean click){if(click&&dx==1f&&dy==0f)clicks++;}
   public void key(int x,int y,boolean activate){if(x==1&&y==0&&!activate)arrows++;}
  }
  TestPad testPad=new TestPad();
  SynergyProtocol.Stream stream=new SynergyProtocol.Stream(testPad,replies::add);
  byte[] reg=LyraDesktopProtocol.frame(44,control);
  byte[] shareReq=LyraDesktopProtocol.frame(44,bytes(1,new byte[0]));
  byte[] movement=LyraDesktopProtocol.frame(36,bytes(3,new byte[]{13,0,0,(byte)128,63,24,1}));
  byte[] arrow=LyraDesktopProtocol.frame(36,bytes(2,number(1,77)));
  stream.receive(concat(movement,arrow,LyraDesktopProtocol.frame(44,concat(control,control))));
  if(testPad.arrows+testPad.clicks+replies.size()!=0)throw new AssertionError("unnegotiated");
  stream.receive(java.util.Arrays.copyOf(reg,4));
  stream.receive(concat(java.util.Arrays.copyOfRange(reg,4,reg.length),shareReq,movement,arrow));
  if(replies.size()!=2||!java.util.Arrays.equals(replies.get(0),LyraDesktopProtocol.frame(44,bytes(7,number(1,1920))))
    ||!java.util.Arrays.equals(replies.get(1),LyraDesktopProtocol.frame(44,bytes(2,new byte[0]))))
     throw new AssertionError("PadShare register and share response");
  stream.receive(concat(LyraDesktopProtocol.frame(44,bytes(5,new byte[0])),movement,arrow,reg));
  if(testPad.live||testPad.arrows!=1||testPad.clicks!=1||replies.size()!=2)throw new AssertionError("HID lifetime");
  TestPad rawPad=new TestPad();
  SynergyProtocol.Stream rawStream=new SynergyProtocol.Stream(rawPad,replies::add);
  String description="05010902a10185010901a100050919012903750195038102750595018101050109300931750895028106c0c005010906a1018502050719002965750895068100c0";
  byte[] descriptor=new byte[description.length()/2];
  for(int j=0;j<descriptor.length;j++)descriptor[j]=(byte)Integer.parseInt(description.substring(j*2,j*2+2),16);
  rawStream.receive(concat(LyraDesktopProtocol.frame(44,bytes(6,concat(number(1,1),bytes(6,descriptor)))),shareReq));
  for(byte[] report:new byte[][]{{1,1,1,0},{2,79,0,0,0,0,0},{2,79,0,0,0,0,0},{1,1},{2,41,0,0,0,0,0}}){
   byte[] cmd=concat(number(1,1),bytes(2,report));
   rawStream.receive(LyraDesktopProtocol.frame(36,bytes(6,cmd)));
  }
  if(rawPad.arrows!=1||rawPad.clicks!=1||rawPad.live)throw new AssertionError("typed HID raw commands");
  for(int dir=0;dir<4;dir++){
   SynergyProtocol.Edge edge=new SynergyProtocol.Edge();
   edge.enter(concat(number(1,dir),new byte[]{21,0,0,0,63}));
   int[] dx={60,0,-60,0},dy={0,50,0,-50};
   if(edge.cross(-dx[dir],-dy[dir])||edge.cross(dx[dir],dy[dir])||!edge.cross(dx[dir],dy[dir]))
     throw new AssertionError("wrong return edge");
   byte[] back=edge.back();
   if(back[0]!=44||edge.back()!=null)throw new AssertionError("return frame lifetime");
   byte[] inner=(byte[])fields(java.util.Arrays.copyOfRange(back,5,back.length)).get(3);
   edge.enter(inner);
   if(edge.side!=dir||Math.abs((dir%2==0?edge.y:edge.x)-.5f)>.001)throw new AssertionError("return position");
  }
  System.out.println("PASS: MouseTransfer return on all four edges");
  System.out.println("PASS: PadShare registration, HID controls, end of grant");
  if(SynergyProtocol.input(3,control)||SynergyProtocol.input(4,control)||SynergyProtocol.input(4,new byte[]{1}))throw new AssertionError("false input");
  byte[] keyFrame=LyraDesktopProtocol.keyboard(1,1,11,0,true);
  if(!SynergyProtocol.input(4,java.util.Arrays.copyOfRange(keyFrame,5,keyFrame.length)))throw new AssertionError("key envelope");
  if(!SynergyProtocol.input(3,LyraProtocol.concat(LyraProtocol.number(3,1),LyraProtocol.number(5,4),LyraProtocol.number(6,12))))throw new AssertionError("mouse envelope");
  System.out.println("PASS: Synergy control shape, private text redaction and rejection of false input");

  Map<Integer,Object> service=fields((byte[])fields(LyraNetworking.centerStatus(false)).get(14));
  if(!"FusionDevice".equals(new String((byte[])service.get(1),StandardCharsets.UTF_8))) throw new AssertionError("center");
  if(!"com.milink.service".equals(new String((byte[])service.get(2),StandardCharsets.UTF_8))) throw new AssertionError("app");
  byte[] state=(byte[])service.get(3);
  if(!java.util.Arrays.equals(state,new byte[]{0,0,0,1}) || !Long.valueOf(1L).equals(service.get(4)))
      throw new AssertionError("invalid FusionDevice v1");
  byte[] status=bytes(14,concat(text(1,"cast"),text(2,"com.xiaomi.mirror"),
     bytes(3,new byte[]{12,12,64,0}),number(4,1)));
  byte[] advertisement=LyraNetworking.centerStatus(false);
  if(!java.util.Arrays.equals(status,java.util.Arrays.copyOf(advertisement,status.length)))throw new AssertionError("desktop status");
  byte[] phoneStatus=bytes(14,concat(text(1,"cast"),text(2,"com.xiaomi.mirror"),
     bytes(3,new byte[]{12,(byte)0xcc,64,16}),number(4,1)));
  if(!java.util.Arrays.equals(concat(phoneStatus,java.util.Arrays.copyOfRange(advertisement,status.length,advertisement.length)),
          LyraNetworking.centerStatus(true)))throw new AssertionError("phone handoff missing");
  System.out.println("PASS: phone handoff and desktop flags, base fusion unchanged");
  String pc="A".repeat(64), tablet="B".repeat(64);
  byte[] req=announce(4,pc), own=announce(2,tablet);
  byte[] services=concat(number(2,4),text(3,pc),
    bytes(14,concat(text(1,"synergy"),text(2,"pcmanager"))),
    bytes(14,concat(text(1,"universalClipboard"),text(2,"pcmanager"))),
    bytes(14,concat(text(1,"miLyraShare"),text(2,"unknown"))),
    bytes(14,concat(text(1,"synergy"),text(2,"pcmanager"))));
  byte[] pcAck=concat(new byte[]{0},number(1,2),bytes(6,bytes(3,services)));
  if(!"键鼠、剪贴板".equals(LyraNetworking.computerServices(pcAck,4,pc,"123")))throw new AssertionError("advertisements");
  byte[] macServices=concat(number(2,14),text(3,pc),
    bytes(14,concat(text(1,"miLyraShareTransfer"),text(2,"com.xiaomi.hyperConnect"))),
    bytes(14,concat(text(1,"universalClipboard"),text(2,"com.milink.service"))),
    bytes(14,concat(text(1,"miLyraShare"),text(2,"unknown"))));
  byte[] macAck=concat(new byte[]{0},number(1,2),bytes(6,bytes(3,macServices)));
  if(!"互传、剪贴板".equals(LyraNetworking.computerServices(macAck,14,pc,"123")))throw new AssertionError("macOS advertisements");
  try{LyraNetworking.computerServices(pcAck,4,tablet,"123");throw new AssertionError("wrong PC");}catch(java.security.GeneralSecurityException expected){}
  if(!LyraNetworking.computerServices(pcAck,1,pc,"123").isEmpty())throw new AssertionError("phone");
  System.out.println("PASS: verified PC repeated service list, dedupe and package filter");
  byte[] reply=LyraNetworking.respondToSync(req,4,pc,"123",own);
  if(!LyraNetworking.peerAccepted(reply,2,tablet,"123"))throw new AssertionError("missing authenticated reply");
  if(LyraNetworking.peerAccepted(req,4,pc,"123") || LyraNetworking.respondToSync(reply,4,pc,"123",own)!=null)
      throw new AssertionError("sync loop");
  try {LyraNetworking.respondToSync(req,4,tablet,"123",own);throw new AssertionError("peer swap");}
  catch(java.security.GeneralSecurityException expected){}
  if(LyraNetworking.shareServices(false).length!=0)throw new AssertionError("accidental sharing");
  System.out.println("PASS: center publishes connected WLAN status with desktop/remote control disabled, independent of MiShare");
 }
}
