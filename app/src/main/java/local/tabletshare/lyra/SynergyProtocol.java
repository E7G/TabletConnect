// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.util.*;
import static local.tabletshare.lyra.LyraProtocol.*;

/** Mirror PadShare. A separate explicit grant is required for system HID. */
public final class SynergyProtocol {
 private SynergyProtocol(){}
 static final String SERVICE="com.xiaomi.mirror:synergy";
 /** Presence can authenticate a new invitation, but must not open a
  * proxy/media socket or deliver any data before a foreground grant. */
 public interface Invitation extends LyraChannel.Receiver {
  Gate foreground();
  default boolean afterDisplay(){return false;}
  void pending(Request request);
 }
 /** One authenticated child only. No peer data, persistence or reusable grant. */
 public static final class Request {
  private final long deadline;
  private boolean consumed,closed;
  Request(long deadline){this.deadline=deadline;}
  public synchronized boolean pending(){return !closed&&!consumed&&System.nanoTime()-deadline<0;}
  public synchronized boolean live(){return !closed&&(consumed||pending());}
  public synchronized void dismiss(){closed=true;}
  synchronized boolean claim(Gate gate){
   if(gate==null||gate.request()!=this||!gate.active()||!pending())return false;
   consumed=true;
   return true;
  }
 }
 public interface Gate extends LyraChannel.Receiver {
  // null only for explicitly pre-armed foreground tests.
  default Request request(){return null;}
  /** Never forward key codes, text or pointer coordinates out of the decoder. */
  void observed(int type,boolean validInput);
 }
 /** A virtual HID sink in the visible activity, never an OS HID registration.
  * The name is ignored and the descriptor is used only for layout metadata.
  * Only recognized navigation fields are delivered; no system input dispatch. */
 public interface Pad extends Gate {
  void pointer(float dx,float dy,boolean click);
  void key(int horizontal,int vertical,boolean activate);
  default void entered(float x,float y){}
  void ended();
 }
 public interface DirectGate extends Gate {
  DirectUpgrade.Join direct();
 }
 public interface SystemPad extends Pad, DirectGate {
  default boolean inputAllowed(){return true;}
  default boolean exitRequested(){return false;}
  default PcProjection.Display backgroundDisplay(){return null;}
  default boolean preferLan(){return false;}
  default void lanReady(){throw new IllegalStateException();}
  default LyraChannel.InputWait inputWait(){return null;}
  default DirectUpgrade.Join direct(){return null;}
  default void connected(){}
  default boolean prepareInput(){return true;}
  default boolean takeBackRequest(){return false;}
  int screenWidth();
  int screenHeight();
  void mouse(int dx,int dy,int buttons,int wheel);
  void keyboard(int modifiers,int[] usages);
  void released();
 }
 public static byte[] exitFrame(){return LyraDesktopProtocol.frame(44,bytes(5,new byte[0]));}
 public interface Sender { void send(byte[] frame)throws Exception; }
 /** PC sends the tablet side, not the edge of the tablet to exit from.
  * A return is a fresh MouseTransfer on the same link, not ShareExit. */
 static final class Edge {
  int side;
  float x,y,speed;
  boolean inside;
  void enter(byte[] transfer){
   int[] at={0};side=0;float position=0;speed=1;
   while(at[0]<transfer.length){
    long k=readVarint(transfer,at);
    if(k==8){
     long v=readVarint(transfer,at);
     if(v<0||v>3)throw new IllegalArgumentException("side");
     side=(int)v;
    }else if(k==21||k==29){
     if(transfer.length-at[0]<4)throw new IllegalArgumentException("size");
     float f=java.nio.ByteBuffer.wrap(transfer,at[0],4).order(java.nio.ByteOrder.LITTLE_ENDIAN).getFloat();
     at[0]+=4;
     if(!Float.isFinite(f))throw new IllegalArgumentException("position");
     if(k==21)position=clamp(f);else speed=f;
    }else throw new IllegalArgumentException("transfer");
   }
   x=side==0?.94f:side==2?.06f:position;
   y=side==1?.90f:side==3?.10f:position;
   inside=true;
  }
  private static float clamp(float v){return Math.max(0,Math.min(1,v));}
  boolean cross(float dx,float dy){
   return cross(dx,dy,500,240);
  }
  boolean cross(float dx,float dy,int width,int height){
   if(!inside)return false;
   float nx=x+dx/Math.max(width,1),ny=y+dy/Math.max(height,1);
   x=clamp(nx);y=clamp(ny);
   return side==0?nx>1:side==1?ny>1:side==2?nx<0:ny<0;
  }
  byte[] back(){
   if(!inside)return null;
   inside=false;
   float position=side%2==0?y:x;
   byte[] xy=java.nio.ByteBuffer.allocate(10).order(java.nio.ByteOrder.LITTLE_ENDIAN)
     .put((byte)21).putFloat(Math.max(.01f,Math.min(.99f,position))).put((byte)29).putFloat(speed).array();
   return LyraDesktopProtocol.frame(44,bytes(3,concat(number(1,side),xy)));
  }
 }
 public static final class Stream {
  private final Edge edge=new Edge();
  private boolean atPC;
  private final SystemPad navigation=new SystemPad(){
   public boolean active(){return gate.active()&&!atPC;}
   public void observed(int kind,boolean valid){}
   public void status(String s){gate.status(s);}
   public int screenWidth(){return ((SystemPad)gate).screenWidth();}
   public int screenHeight(){return ((SystemPad)gate).screenHeight();}
   public void released(){((SystemPad)gate).released();}
   public void keyboard(int mods,int[] keys){if(active()&&edge.inside)((SystemPad)gate).keyboard(mods,keys);}
   public void mouse(int x,int y,int buttons,int wheel){
    if(!active()||!edge.inside)return;
    boolean outside=edge.cross(x,y,screenWidth(),screenHeight());
    if(outside&&buttons==0){
     try{returnMouse();}catch(Exception e){ended();}
    }else ((SystemPad)gate).mouse(x,y,buttons,wheel);
   }
   public void pointer(float dx,float dy,boolean click){
    if(edge.cross(dx,dy)){
     try{returnMouse();}catch(Exception e){ended();}
    }else ((Pad)gate).pointer(dx,dy,click);
   }
   public void key(int h,int v,boolean activate){
    if(edge.inside){edge.x=Edge.clamp(edge.x+h*.05f);edge.y=Edge.clamp(edge.y+v*.1f);}
    ((Pad)gate).key(h,v,activate);
   }
   public void ended(){
    try{returnMouse();}catch(Exception ignored){}
    ((Pad)gate).ended();
   }
  };
  public synchronized boolean returnMouse()throws Exception{
   if(stopped)return false;
   byte[] frame=edge.back();
   if(frame==null)return false;
   atPC=true;
   if(gate instanceof SystemPad)((SystemPad)gate).released();
   sender.send(frame);
   gate.status("已发送回屏请求 · 可再次从电脑移入");
   return true;
  }
  // An incoming stream's transport is owned by the parent LAN thread.
  // A notification must never send on that socket from the UI thread.
  synchronized boolean canExitInput(){
   return !stopped&&shared&&display==null&&gate instanceof SystemPad;
  }
  synchronized void exitInput()throws Exception{
   if(!canExitInput())throw new IllegalStateException();
   try{
    returnMouse();
    sender.send(exitFrame());
   }finally{
    stopped=true;shared=false;awaitingInput=false;devices.clear();layouts.clear();
   }
  }
  public synchronized void pollReturn()throws Exception{
   if(stopped||display!=null||!(gate instanceof SystemPad)||!gate.active()||!((SystemPad)gate).inputAllowed())return;
   if(awaitingInput&&((SystemPad)gate).prepareInput())acceptInput();
   if(((SystemPad)gate).takeBackRequest())returnMouse();
  }
  private boolean awaitingInput;
  private void acceptInput()throws Exception{
   if(stopped||!gate.active())return;
   awaitingInput=false;
   shared=true;
   reply(2,new byte[0]);
   gate.status("已应答共享请求 · 将鼠标移向平板一侧");
  }
  private final Gate gate;
  private final Sender sender;
  private final Set<Integer> devices=new HashSet<>();
  private boolean stopped,shared,warned;
  private final Map<Integer,PadHid> layouts=new LinkedHashMap<>();
  private final LyraDesktopProtocol.Decoder decoder=new LyraDesktopProtocol.Decoder();
  private PcProjection display;
  private PcProjection.Display candidate,selected;
  private java.net.InetAddress displayLocal,displayPeer;
  // Only InboundShare can offer an already verified, migrated P2P link.
  void offerDisplay(PcProjection.Display screen,java.net.InetAddress local,java.net.InetAddress peer){
   if(!(gate instanceof SystemPad)||screen==null||local==null||peer==null||shared||awaitingInput||display!=null)
    throw new IllegalStateException();
   candidate=screen;displayLocal=local;displayPeer=peer;
  }
  PcProjection.Display selectedDisplay(){return selected;}
  boolean displayEnded(){return display!=null&&display.ended();}
  public Stream(Gate gate,Sender sender){this.gate=gate;this.sender=sender;}
  void attachDisplay(java.net.InetAddress local,java.net.InetAddress peer){
   display=new PcProjection((PcProjection.Display)gate,local,peer,sender);
  }
  public synchronized void receive(byte[] packet)throws Exception{
   if(stopped||!gate.active())return;
   decoder.accept(packet,(kind,body)->{
    try{
     if(stopped||!gate.active())return;
     if(gate instanceof PcProjection.Display||display!=null){
      if(kind==PcProjection.WIRE_TYPE&&display!=null)display.message(body);
      else if(kind==44)gate.observed(kind,false);
      return;
     }
     if(gate instanceof SystemPad&&kind==PcProjection.WIRE_TYPE){
      if(candidate!=null&&!shared&&!awaitingInput&&candidate.active()){
       // Do not launch the Activity on a service hello or HID registration.
       // Only a validated display negotiation can invoke screen.mode().
       display=new PcProjection(candidate,displayLocal,displayPeer,sender);
       display.message(body);
       if(!display.negotiated())throw new java.io.IOException("缺少投屏请求");
       selected=candidate;
       devices.clear();layouts.clear();
       return;
      }
      // Same Lyra service, separate permissions. Never derive an input
      // grant from a projection or let it upgrade to input later.
      stopped=true;awaitingInput=false;
      android.util.Log.i("TabletKeys","DISPLAY_NOT_INPUT");
      ((SystemPad)gate).ended();
      return;
     }
     if(gate instanceof SystemPad&&!((SystemPad)gate).inputAllowed()){
      if(kind==44){stopped=true;((SystemPad)gate).ended();}
      return;
     }
     if(gate instanceof Pad && kind==44){control((Pad)gate,body);return;}
     if(gate instanceof Pad && kind==36){
      if(shared&&!atPC&&!devices.isEmpty()&&(!(gate instanceof SystemPad)||edge.inside))report(navigation,body);
      return;
     }
     gate.observed(kind,input(kind,body));
    }finally{Arrays.fill(body,(byte)0);}
   });
  }
  private void reply(int field,byte[] payload)throws Exception{
   if(gate.active()&&!stopped)sender.send(LyraDesktopProtocol.frame(44,bytes(field,payload)));
  }
  private static long num(Map<Integer,Object> m,int k){
   Object n=m.getOrDefault(k,0L);
   if(!(n instanceof Long))throw new IllegalArgumentException("invalid number");
   return (Long)n;
  }
  private void control(Pad pad,byte[] body)throws Exception{
   if(body.length>8192)return;
   Map<Integer,Object> m=fields(body);
   if(m.size()!=1)return;
   int tag=m.keySet().iterator().next();
   if(!(m.get(tag) instanceof byte[]))return;
   byte[] payload=(byte[])m.get(tag);
   if(!Arrays.equals(bytes(tag,payload),body))return;
   Map<Integer,Object> p=fields(payload);
   if(tag==6){
    long id=num(p,1);
    if(id<Integer.MIN_VALUE||id>Integer.MAX_VALUE||!(p.get(6) instanceof byte[]))return;
    int length=((byte[])p.get(6)).length;
    if(length==0||length>4096||(!devices.contains((int)id)&&devices.size()>=8))return;
    PadHid layout=PadHid.parse((byte[])p.get(6));
    if(layout!=null)layouts.put((int)id,layout);else layouts.remove((int)id);
    devices.add((int)id);
    reply(7,id==0?new byte[0]:number(1,id)); // proto3 SUCCESS = 0
    pad.status("已应答键鼠注册 · "+(layout==null?"仅标准消息":(layout.mouse()?"鼠标 ":"")+(layout.keys()?"键盘":"")));
   }else if(tag==1 && num(p,1)>=0 && num(p,1)<=3){
    if(devices.isEmpty()){reply(2,number(1,1));return;}
    // Registration only describes the device. Wait for a real ShareRequest
    // before the platform opens HID and before acknowledging success.
    if(pad instanceof SystemPad&&!((SystemPad)pad).prepareInput()){
     awaitingInput=true;
     return;
    }
    acceptInput();
   }else if(tag==3 && shared && !devices.isEmpty()){
    if(pad instanceof SystemPad && edge.inside)((SystemPad)pad).released();
    edge.enter(payload);atPC=false;
    pad.entered(edge.x,edge.y);
    pad.status("沿"+new String[]{"右","下","左","上"}[edge.side]+"边缘移回电脑 · Esc 退出");
   }else if(tag==5||tag==8){
    returnMouse();stopped=true;devices.clear();pad.ended();
   }else pad.observed(44,false);
  }
  private void report(Pad pad,byte[] body){
   if(body.length>128)return;
   Map<Integer,Object> m=fields(body);
   if(!gate.active())return;
   if(m.get(6) instanceof byte[] && !m.containsKey(2) && !m.containsKey(3)){
    Map<Integer,Object> command=fields((byte[])m.get(6));
    if(num(command,1)!=1||!(command.get(2) instanceof byte[]))return;
    byte[] raw=(byte[])command.get(2);
    try{
     for(PadHid hid:layouts.values()){
      if(gate instanceof SystemPad ? hid.system(raw,navigation):hid.accept(raw,pad))return;
     }
     if(!warned){warned=true;pad.status("已忽略不支持的设备报告，等待标准键鼠输入");}
    }finally{Arrays.fill(raw,(byte)0);}
    return;
   }
   if(m.containsKey(2)==m.containsKey(3)||m.containsKey(6))return;
   if(m.get(2) instanceof byte[]){
    Map<Integer,Object> k=fields((byte[])m.get(2));
    long key=num(k,1);
    if(key<=0||key>65535||num(k,2)!=0)return;
    // Translate only navigation and activate; no raw code or text leaves this decoder.
    int scan=(int)key&255;
    if(gate instanceof SystemPad&&scan==1){navigation.ended();return;}
    pad.key(scan==75?-1:scan==77?1:0,scan==72?-1:scan==80?1:0,scan==57||scan==28);
   }else if(m.get(3) instanceof byte[]){
    byte[] raw=(byte[])m.get(3);
    float x=0,y=0;int[] pos={0};
    while(pos[0]<raw.length){
     long key=LyraProtocol.readVarint(raw,pos);
     if(key==13||key==21){
      if(raw.length-pos[0]<4)return;
      float f=java.nio.ByteBuffer.wrap(raw,pos[0],4).order(java.nio.ByteOrder.LITTLE_ENDIAN).getFloat();
      if(!Float.isFinite(f)||Math.abs(f)>65536)return;
      if(key==13)x=f;else y=f;pos[0]+=4;
     }else if(key==24||key==32)LyraProtocol.readVarint(raw,pos);
     else return;
    }
    boolean click=(num(fields(raw),3)&1)!=0;
    if(gate instanceof SystemPad)navigation.mouse(Math.round(x),Math.round(y),(int)num(fields(raw),3)&7,0);
    else if(x!=0||y!=0||click)pad.pointer(x,y,click);
   }
  }
 }
 /** A frame number by itself is not proof of an input message. Only count
  * well-formed Mirror envelopes; never extract text or forward events. */
 public static boolean input(int type,byte[] body){
  if((type!=3&&type!=4)||body.length>4096)return false;
  try{
   Map<Integer,Object> f=fields(body);
   if(type==3)return f.get(3) instanceof Long&&f.get(5) instanceof Long&&f.get(6) instanceof Long;
   if(!(f.get(3) instanceof byte[]))return false;
   Map<Integer,Object> k=fields((byte[])f.get(3));
   return k.get(1) instanceof Long && (Long)k.get(1)>=0 && (Long)k.get(1)<=400 &&
        (Long.valueOf(1).equals(k.get(3))||Long.valueOf(0).equals(k.getOrDefault(3,0L)));
  }catch(IllegalArgumentException e){return false;}
 }
}
