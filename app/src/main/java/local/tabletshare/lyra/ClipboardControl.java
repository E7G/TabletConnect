// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import static local.tabletshare.lyra.LyraProtocol.*;

/** One clipboard or CAST SDK child of a verified Networking channel. The
 * Networking thread owns KCP. Only bounded control messages cross threads;
 * application data, authentication state and the SDK socket belong to the child. */
final class ClipboardControl {
 final int local,full;
 private final BooleanSupplier grant;
 private final ArrayBlockingQueue<byte[]> incoming=new ArrayBlockingQueue<>(12);
 private final ArrayBlockingQueue<byte[]> outgoing=new ArrayBlockingQueue<>(12);
 private volatile boolean failed,finished;
 private volatile long lastAuthenticated;
 // Timestamps are set only after a full SDK application payload authenticates.
 // Neither an outbound heartbeat nor a UDP/KCP ACK counts as peer activity.
 void authenticated(long now){if(!failed&&!finished)lastAuthenticated=now;}
 long activity(long primary){
  long t=lastAuthenticated;
  return t>primary&&!failed&&!finished&&grant.getAsBoolean()?t:primary;
 }
 private int remote;

 ClipboardControl(int local,int full,BooleanSupplier grant){
  if(local<2||local>127||full<=0)throw new IllegalArgumentException();
  this.local=local;this.full=full;this.grant=grant;
 }
 private static Map<Integer,Object> header(byte[] f){
  if(f.length<5||f[0]!=17||f[1]!=4||(ByteBuffer.wrap(f).getShort(2)&65535)!=f.length)
   throw new IllegalArgumentException();
  return fields((byte[])fields((byte[])fields(Arrays.copyOfRange(f,4,f.length)).get(2)).get(1));
 }
 private byte[] wrap(int to,boolean encrypted,byte[] body){
  byte[] meta=concat(number(1,local),to==0?new byte[0]:number(2,to),number(3,full),
     encrypted?number(4,1):new byte[0],bytes(5,body));
  byte[] env=bytes(2,bytes(1,meta));
  return ByteBuffer.allocate(env.length+4).put((byte)17).put((byte)4).putShort((short)(env.length+4)).put(env).array();
 }
 void check()throws IOException{
  if(failed||finished||!grant.getAsBoolean())throw new IOException("协同通道授权已结束");
 }
 void send(byte[] packet)throws IOException{
  check();
  if(packet[0]==17){
   Map<Integer,Object> h=header(packet);
   if(!Long.valueOf(full).equals(h.get(3)))throw new IOException("协同会话不匹配");
   packet=wrap(((Long)h.getOrDefault(2,0L)).intValue(),Long.valueOf(1).equals(h.get(4)),(byte[])h.get(5));
  }else if(packet[0]!=33)throw new IOException("协同控制消息无效");
  if(!outgoing.offer(packet))throw new IOException("协同控制消息过多");
 }
 byte[] take(long waitMs)throws IOException,InterruptedException{
  check();return incoming.poll(waitMs,TimeUnit.MILLISECONDS);
 }
 boolean queued(){return !outgoing.isEmpty();}
 void finish(){finished=true;}
 // Only recheck the bound ticket; do not run file I/O on the parent.
 boolean pump(InboundShare.Wire wire)throws Exception{
  if(!finished&&!grant.getAsBoolean())failed=true;
  if(finished||failed){
   incoming.clear();outgoing.clear();
   if(remote!=0)wire.send(wrap(remote,false,concat(number(1,4),bytes(5,number(1,15001)))));
   return false;
  }
  byte[] next;
  while(!finished&&(next=outgoing.poll())!=null)wire.send(next);
  return true;
 }
 // IDs 1 and 128 are reserved for Networking and the incoming service.
 // Drop late replies for retired clients instead of forwarding them to either.
 static boolean route(ClipboardControl active,byte[] packet){
  return route(active,null,packet);
 }
 // Both client IDs are allocated by the parent. Never route stale packets
 // for retired slots to a current clipboard, center or relay session.
 static boolean route(ClipboardControl active,ClipboardControl center,byte[] packet){
  if(packet.length<5)return false;
  int kind=(packet[0]&255)>>>3;
  if(kind==4||kind==5){
   int id=packet[4]&255;
   if(id<2||id>127)return false;
   if(center!=null&&center.local==id)active=center;
   if(active!=null&&active.local==id&&active.remote!=0&&
       (kind==4||(packet.length>6&&packet[5]==1)))active.enqueue(packet);
   return true;
  }
  if(packet[0]!=17)return false;
  try{
   Map<Integer,Object> meta=header(packet);
   long to=(Long)meta.getOrDefault(2,0L);
   if(to<2||to>127)return false;
   if(center!=null&&center.local==to)active=center;
   if(active==null||to!=active.local||!Long.valueOf(active.full).equals(meta.get(3)))return true;
   long from=(Long)meta.get(1);
   if(from<1||from>255||active.remote!=0&&active.remote!=from)return true;
   Object mark=meta.getOrDefault(4,0L);
   if(Long.valueOf(0).equals(mark)){
    Object type=fields((byte[])meta.get(5)).get(1);
    // Never treat a cleartext service response as an authenticated grant.
    if(!Long.valueOf(5).equals(type)&&!Long.valueOf(6).equals(type)&&!Long.valueOf(4).equals(type))return true;
    if(active.remote==0&&!Long.valueOf(5).equals(type))return true;
   }else if(!Long.valueOf(1).equals(mark)||active.remote==0)return true;
   active.remote=(int)from;
   active.enqueue(packet);
   return true;
  }catch(RuntimeException invalid){return true;}
 }
 private void enqueue(byte[] data){
  if(!finished&&!failed&&!incoming.offer(data))failed=true;
 }
}
