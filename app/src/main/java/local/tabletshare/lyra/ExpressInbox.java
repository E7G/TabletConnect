// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import local.tabletshare.PcFileBatch;
import static local.tabletshare.lyra.LyraProtocol.*;
import static local.tabletshare.lyra.LyraExpress.*;

/** PC or handheld -> tablet MiExpress. Requires a verified parent and authenticated child, plus a live receive grant.
 * One ordered lane. ACK the task only after the Downloads transaction commits. */
public final class ExpressInbox implements AutoCloseable {
 // A live parent can outlast several screen unlocks. A file child, its
 // pending writes and queued UI callbacks must never cross a revocation.
 // Keep a cancelled ticket reserved until its worker finishes rollback.
 public static final class ScreenWindow<T> {
  /** A dismissed credential challenge is not a dismissed keyguard (swipe, trust agent). */
  public static boolean unlocked(boolean interactive,boolean deviceLocked,boolean keyguardShowing){
   return interactive && !deviceLocked && !keyguardShowing;
  }
  public static final class Epoch {private Epoch(){}}
  // A foreground visit can end and restart between two socket polls,
  // even if the device never locked. Never reactivate a retired visit.
  public static final class Visit {
   private final ScreenWindow<?> screen;
   private final Epoch opened;
   private volatile boolean stopped;
   private Visit(ScreenWindow<?> screen){this.screen=screen;opened=screen.epoch();}
   public boolean live(){return !stopped&&screen.valid(opened);}
   public void stop(){stopped=true;}
  }
  public Visit visit(){return new Visit(this);}
  private volatile Epoch epoch=new Epoch();
  private T current;
  private String marker;
  public Epoch epoch(){return epoch;}
  public boolean valid(Epoch e){return epoch==e;}
  public synchronized T current(){return current;}
  public synchronized String marker(){return marker;}
  public synchronized T revoke(){
   marker=null;
   deliveries.clear();
   epoch=new Epoch();
   return current;
  }
  public synchronized boolean admit(Epoch e,T ticket,String action){
   if(!valid(e)||current!=null||ticket==null||action==null)return false;
   current=ticket;
   marker=action;
   return true;
  }
  public synchronized boolean release(T ticket){
   if(ticket==null||ticket!=current)return false;
   current=null;
   return true;
  }
  public synchronized boolean accepts(Epoch e,String action){
   return valid(e)&&Objects.equals(marker,action);
  }
  // Store only successful automatic deliveries, before the next admission can
  // replace marker. These handles never go into an Intent or savedInstanceState.
  public static final class Delivery {
   public static final long TTL_MS=300_000L;
   public final long created,bytes;
   public final int count,source;
   private Delivery(List<TransferProof> items,int source,long now){
    created=now;count=items.size();this.source=source;
    long total=0;
    for(TransferProof item:items)total+=item.size;
    bytes=total;
   }
  }
  private final LinkedHashMap<Delivery,List<TransferProof>> deliveries=new LinkedHashMap<>();
  private void trim(long now){
   deliveries.keySet().removeIf(d->now<d.created||now-d.created>=Delivery.TTL_MS);
  }
  public synchronized boolean finish(T ticket,Epoch e,String action,List<TransferProof> saved,int source,long now){
   // A revoked worker must release its own reservation, but cannot publish.
   if(!release(ticket)||action==null||!accepts(e,action))return false;
   if(now>=0&&!saved.isEmpty()){
    trim(now);
    List<TransferProof> frozen=Collections.unmodifiableList(new ArrayList<>(saved));
    deliveries.put(new Delivery(frozen,source,now),frozen);
    if(deliveries.size()>5)deliveries.remove(deliveries.keySet().iterator().next());
   }
   return true;
  }
  public synchronized List<Delivery> recent(long now){
   trim(now);
   List<Delivery> list=new ArrayList<>(deliveries.keySet());
   Collections.reverse(list);
   return Collections.unmodifiableList(list);
  }
  public synchronized List<TransferProof> details(Delivery d,boolean unlocked,long now){
   if(!unlocked)return Collections.emptyList();
   trim(now);
   return deliveries.getOrDefault(d,Collections.emptyList());
  }
  public synchronized void clearRecent(){deliveries.clear();}
  // Only the public, random lookup token goes into the immutable notification.
  // The cancellation marker stays separate. A late tap cannot select a new batch.
  public synchronized Receipt receipt(Epoch e,String action,List<TransferProof> proofs,long now){
   if(current!=null||action==null||!accepts(e,action)||proofs.isEmpty()||now<0)return null;
   return new Receipt(this,e,action,proofs,now);
  }
  public static final class Receipt {
   public static final long TTL_MS=30000;
   public final String token=UUID.randomUUID().toString();
   private final ScreenWindow<?> screen;
   private final Epoch issued;
   private final String marker;
   private final List<TransferProof> batch;
   private final long created;
   private Receipt(ScreenWindow<?> screen,Epoch e,String marker,List<TransferProof> items,long now){
    this.screen=screen;issued=e;this.marker=marker;created=now;
    batch=Collections.unmodifiableList(new ArrayList<>(items));
   }
   public List<TransferProof> resolve(String id,boolean unlocked,long now){
    if(!unlocked||!token.equals(id)||now<created||now-created>=TTL_MS)return Collections.emptyList();
    synchronized(screen){
     return screen.current==null&&screen.accepts(issued,marker)?batch:Collections.emptyList();
    }
   }
  }
 }
 public enum Stage { VERIFIED, LAN_ONLY_INLINE, ACCEPTED, PORT_REPLIED, WAITING_FOR_OFFER,
                     PC_JOIN_FAILED, PC_JOIN_TIMEOUT, PC_JOIN_RELEASE_SENT, PC_JOIN_RELEASE_FAILED,
                     MOBILE_JOIN_FAILED, MOBILE_JOIN_TIMEOUT, MOBILE_JOIN_RELEASE_SENT, MOBILE_JOIN_RELEASE_FAILED,
                     FILE_RETRY_HELLO, DIRECT_ENDED_BEFORE_OFFER,
                     DIRECT_WAIT_INVITE, DIRECT_JOINING, DIRECT_LINK_VERIFIED, DIRECT_RETIRED,
                     STORAGE_READY, STORAGE_UNAVAILABLE, SPACE_LOW, DOWNLOAD_PUBLISHED,
                     MOBILE_DIRECT_REQUEST, MOBILE_DIRECT_DISABLED, MOBILE_LAN_REQUEST,
                     MOBILE_NO_REQUEST, MOBILE_NO_PORT, MOBILE_CHANNEL_ERROR, MOBILE_CLOSE }
 public interface Gate extends LyraChannel.Receiver {
  default void stage(Stage stage){}
  default void directUnavailable(){status("小米互传 · 临时直连未建成，未收到文件");}
  // Only a background gate may accept a new hello while a group is forming.
  // A single-use foreground choice must not carry over to another attempt.
  default boolean allowRetryHello(){return false;}
  default boolean handheld(){return false;}
  default boolean directEnabled(){return false;}
  default DirectUpgrade.Join direct(){return null;}
  // The authenticated sender did not proceed to an offer. This is
  // not a save failure, and a listening session remains reusable.
  default void noOffer(){
   status("电脑互传 · 已核验身份，但电脑没有继续发送文件邀请。");
  }
  default void noLane(boolean replied){
   status(replied?"已回复局域网端口，但对端未完成数据连接":"对端未继续协商局域网文件通道");
  }
  PendingBatch.Store<?> storage(ExpressInbox transfer);
  boolean approve(ExpressInbox transfer,String peer,List<Entry> items,long total);
  void progress(ExpressInbox transfer,long received,long total);
  default void saving(ExpressInbox transfer){}
  default void verifying(ExpressInbox transfer,long read,long total){}
  default void published(ExpressInbox transfer,List<TransferProof> proofs){}
  void finished(ExpressInbox transfer,String status,boolean saved);
 }
 public static final class Entry {
  public final String name;
  public final long size;
  private final String tag,sha256,wireName;
  Entry(String name,String tag,long size,String sha256){
   this(name,tag,size,sha256,name);
  }
  private Entry(String name,String tag,long size,String sha256,String wireName){
   this.name=name;this.tag=tag;this.size=size;this.sha256=sha256;
   this.wireName=wireName;
  }
  public boolean renamed(){return !name.equals(wireName);}
  TransferProof readback(TransferProof proof)throws IOException{
   if(proof.size!=size || !proof.name.equals(name))throw new IOException("下载项与清单不一致");
   return proof.compareSender(sha256);
  }
  boolean matches(byte[] digest){
   if(sha256==null)return true;
   StringBuilder h=new StringBuilder(64);
   for(byte b:digest)h.append(String.format(Locale.ROOT,"%02x",b&255));
   return sha256.equalsIgnoreCase(h.toString());
  }
 }
 private static final long LIMIT=16L*1024*1024*1024;
 private final Gate gate;
 private final String peerName;
 private final InetAddress peer;
 private final byte[] key=new byte[16];
 private final ServerSocket server;
 private volatile Socket lane;
 private final BlockingQueue<Frame> incoming=new ArrayBlockingQueue<>(16);
 private final BlockingQueue<byte[]> outgoing=new ArrayBlockingQueue<>(16);
 private final Thread job;
 private volatile boolean stopped,ended,saved;
 private boolean notified;
 private boolean committing;
 private boolean cancelled;
 // The silent-parent watchdog and next hello may wait for this local operation.
 // No sockets, credentials, grant or file data are retained by the window.
 static final class CommitWindow {
  // The background ticket is released in Gate.finished, not when the
  // storage write returns. A fresh handshake must not race that callback.
  enum Result { BUSY, PUBLISHED, ABORTED }
  private volatile Result result=Result.BUSY;
  Result result(){return result;}
  private final long started,total;
  private long lastRead;
  private volatile long until;
  CommitWindow(long now,long total){
   started=now;this.total=total;until=now+60_000L;
  }
  void verified(long now,long bytes){
   if(bytes>lastRead&&bytes<=total&&pending(now)){
    lastRead=bytes;
    until=now+60_000L;
   }
  }
  void queued(long now){
   // Bounded chance to drain the final ACK on the already-open transport.
   if(pending(now))until=now+5_000L;
  }
  boolean pending(long now){return now-until<=0 && now-started<=1_800_000L;}
 }
 private final AtomicReference<CommitWindow> saving;
 private CommitWindow window;
 private static long nowMs(){return System.nanoTime()/1_000_000L;}
 private void clearWindow(){if(window!=null)saving.compareAndSet(window,null);}
 private boolean receiptQueued;
 private volatile boolean receiptDrained;
 /** Local publication and transport completion are separate facts. Even
  * a drained receipt is not proof of what the remote UI displayed. */
 public boolean receiptPending(){return saved&&!receiptDrained;}
 // Only after publication and queuing the receipt can another file hello
 // be retained during the transport drain. This grants no file access.
 synchronized boolean awaitingReceiptAck(){return !stopped&&saved&&receiptQueued&&!receiptDrained;}
 synchronized CommitWindow committingWindow(){
  return committing&&!ended&&!stopped?window:null;
 }
 private volatile String result="小米互传已中断";
 private volatile boolean publicationUnknown;
 public boolean publicationUnknown(){return publicationUnknown;}
 private int serial=1;
 private long total,received;
 private volatile long lastBlockMs;
 long lastBlockMs(){return stopped?0:lastBlockMs;}
 static boolean allowedLink(InetAddress local,InetAddress remote){
  // Either a private LAN route, or both ends on the exact same loopback
  // address (local transport tests). Never bind wildcard or external routes.
  return (local.isSiteLocalAddress()&&remote.isSiteLocalAddress())||
      (local.isLoopbackAddress()&&local.equals(remote));
 }
 ExpressInbox(Gate gate,InetAddress local,InetAddress peer,String name,AtomicReference<CommitWindow> saving)throws IOException{
  this.saving=Objects.requireNonNull(saving);
  this.gate=gate;this.peer=peer;peerName=name;
  check(gate.active() && allowedLink(local,peer));
  new SecureRandom().nextBytes(key);
  server=new ServerSocket(0,1,local);server.setSoTimeout(12000);
  job=new Thread(this::receive,"MiExpress-Inbox");job.setDaemon(true);
 }
 byte[] start(){
  byte[] hello=choice(1,integer(0,0),integer(1,1),integer(2,0),integer(3,server.getLocalPort()),
   node(5,4,key),node(1,5,new byte[]{1}),node(1,6,new byte[]{0}));
  job.start();return hello;
 }
 // MiExpress can split a large offer over multiple business events. Parse
 // the protobuf only after the last segment, never a manifest prefix.
 static final class Control {
  private int serial;
  private final ByteArrayOutputStream body=new ByteArrayOutputStream();
  Frame accept(Frame ev)throws IOException{
   if(ev.branch!=2){check(body.size()==0);return ev;}
   int n=intField(ev,0);
   byte[] bytes=ev.fields.get(1),flag=ev.fields.get(2);
   check(Integer.valueOf(5).equals(ev.types.get(1))&&bytes!=null&&bytes.length>0&&
    Integer.valueOf(1).equals(ev.types.get(2))&&flag!=null&&flag.length==1&&(flag[0]==0||flag[0]==1));
   if(body.size()==0)serial=n;
   check(n==serial&&body.size()+bytes.length<=1048576);
   body.write(bytes);
   if(flag[0]==1)return null;
   ev.fields.put(1,body.toByteArray());body.reset();
   return ev;
  }
 }
 private final Control control=new Control();
 void put(byte[] msg)throws IOException{
  check(msg.length<=60000);Frame ev=control.accept(parse(msg));if(ev==null)return;
  if(ev.branch==2 && ev.fields.get(1)!=null){
   Object kind=fields(ev.fields.get(1)).get(1);
   if(Long.valueOf(3).equals(kind)||Long.valueOf(5).equals(kind)){close();return;}
  }
  check(incoming.offer(ev));
 }
 byte[] poll(){return outgoing.poll();}
 boolean done(){return ended&&outgoing.isEmpty();}
 private static void check(boolean ok)throws IOException{if(!ok)throw new IOException("互传数据不完整或不匹配");}
 private void live()throws IOException{check(!stopped && gate.active()&&!Thread.currentThread().isInterrupted());}
 static String utf(Object obj)throws IOException{
  return utfBounded(obj,256);
 }
 static String utfBounded(Object obj,int maxBytes)throws IOException{
  check(obj instanceof byte[] && ((byte[])obj).length<=maxBytes);
  String s=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap((byte[])obj)).toString();
  check(!s.isBlank()&&!s.matches("(?s).*[\\p{Cc}\\p{Cf}].*"));return s;
 }
 static String baseName(String rawPathOrLabel){
  int split=Math.max(rawPathOrLabel.lastIndexOf('\\'),rawPathOrLabel.lastIndexOf('/'));
  return rawPathOrLabel.substring(split+1);
 }
 static boolean sameBaseName(String expectedName,String rawPathOrLabel){
  String base=baseName(rawPathOrLabel);
  return java.text.Normalizer.normalize(expectedName,java.text.Normalizer.Form.NFC)
      .equals(java.text.Normalizer.normalize(base,java.text.Normalizer.Form.NFC));
 }
 static List<Entry> manifest(byte[] body)throws IOException{
  List<Entry> entries=new ArrayList<>();int[] at={0};long total=0;
  List<String> names=new ArrayList<>();
  Set<String> ids=new HashSet<>();
  while(at[0]<body.length){
   long k=readVarint(body,at);int tag=(int)(k>>>3),wire=(int)(k&7);check(tag>0);
   if(wire==0){readVarint(body,at);continue;}
   if(wire==1||wire==5){int w=wire==1?8:4;check(w<=body.length-at[0]);at[0]+=w;continue;}
   check(wire==2);long length=readVarint(body,at);check(length>=0&&length<=body.length-at[0]);
   int pos=at[0];at[0]+=(int)length;if(tag!=5)continue;
   Map<Integer,Object> f;
   try{f=fieldsWithSingleBytes(Arrays.copyOfRange(body,pos,at[0]),4);}
   catch(IllegalArgumentException bad){throw new IOException("文件清单格式无效",bad);}
   String name=utf(f.get(1)),id=utf(f.get(3));
   check(!name.startsWith(".")&&!name.contains("/")&&!name.contains("\\")&&!name.contains(":")&&
      name.equals(name.trim())&&name.getBytes(StandardCharsets.UTF_8).length<=240);
   check(ids.add(id)&&entries.size()<256);
   names.add(name);
   Object n=f.getOrDefault(2,0L);check(n instanceof Long&&(long)n>=0&&(long)n<=LIMIT-total);
   String digest=null;
   // Ordinary MiShare invitations may omit the hash or explicitly send "".
   // A nonempty claim must survive validation and match the saved bytes.
   byte[] claim=(byte[])f.get(4);
   if(claim!=null&&claim.length!=0){
    check(claim.length==64);
    digest=new String(claim,StandardCharsets.US_ASCII);
    check(digest.matches("[a-fA-F0-9]{64}"));
   }
   total+=(long)n;entries.add(new Entry(name,id,(long)n,digest));
  }
  check(!entries.isEmpty());
  // Identify each item by its unique tag, never by its display name.
  // Assign Download names in manifest order, not arrival order.
  List<String> unique=PcFileBatch.uniqueNames(names);
  for(int i=0;i<entries.size();i++){
   Entry e=entries.get(i);
   if(!e.name.equals(unique.get(i)))
    entries.set(i,new Entry(unique.get(i),e.tag,e.size,e.sha256,e.wireName));
  }
  return Collections.unmodifiableList(entries);
 }
 private Frame take(int branch)throws Exception{
  live();Frame ev=incoming.poll(40,TimeUnit.SECONDS);live();check(ev!=null&&ev.branch==branch);return ev;
 }
 private byte[] message(int kind)throws Exception{
  Frame ev=take(2);
  check(Integer.valueOf(5).equals(ev.types.get(1))&&ev.fields.get(2)!=null&&Arrays.equals(ev.fields.get(2),new byte[]{0}));
  Map<Integer,Object> env=fields(ev.fields.get(1));check(Long.valueOf(kind).equals(env.get(1)));
  Object b=env.getOrDefault(2,new byte[0]);check(b instanceof byte[]);return (byte[])b;
 }
 private static long request(byte[] body)throws IOException{
  Object id=fields(body).getOrDefault(1,0L);check(id instanceof Long&&(long)id>=Integer.MIN_VALUE&&(long)id<=Integer.MAX_VALUE);return (long)id;
 }
 private void reply(int kind,long id,byte[] extra)throws IOException{
  byte[] body=concat(id==0?new byte[0]:number(1,id),extra);
  check(outgoing.offer(business(serial++,concat(number(1,kind),bytes(2,body),number(3,1)))));
 }
 private static long longField(Frame f,int t)throws IOException{
  byte[] v=f.fields.get(t);check(v!=null&&v.length==8&&Integer.valueOf(4).equals(f.types.get(t)));return ByteBuffer.wrap(v).getLong();
 }
 // One reader per TCP lane, not per packet or file. The first 28 bytes
 // are IV || tag. Read the payload straight into the JCA input buffer,
 // append the tag, and expose no bytes until the GCM and TLV checks pass.
 static final class ChunkReader implements AutoCloseable {
  private static final int MAX=4194304+1024;
  private final byte[] header=new byte[28];
  private byte[] wire=new byte[0],plain=new byte[0];
  private int valid=-1;
  private boolean closed;
  private void reserve(int size){
   if(wire.length>=size)return;
   Arrays.fill(plain,(byte)0);
   int capacity=Math.min(MAX,Math.max(size,wire.length*2));
   wire=new byte[capacity];plain=new byte[capacity];
  }
  int read(DataInputStream input,byte[] key,int id,long offset,long remaining)throws Exception{
   valid=-1;
   check(!closed&&offset>=0&&remaining>=0);
   input.readUnsignedShort();input.readInt();
   int len=input.readInt();check(len>=48&&len<=MAX);
   input.readFully(header);
   int encrypted=len-28;
   reserve(encrypted+16);
   input.readFully(wire,0,encrypted);
   System.arraycopy(header,12,wire,encrypted,16);
   Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
   c.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,header,0,12));
   int length=c.doFinal(wire,0,encrypted+16,plain,0);
   check(length==encrypted&&length>=2);
   int tail=length-2;
   int n=tail-(((plain[tail]&255)<<8)|(plain[tail+1]&255));
   check(n>=0&&n<=remaining&&(n>0||remaining==0));
   Frame meta=parse(Arrays.copyOfRange(plain,n,tail));
   check(meta.branch==256&&streamInt(meta,1)==id&&longField(meta,2)==offset&&streamInt(meta,3)==n);
   valid=n;
   return n;
  }
  void writeTo(OutputStream out,MessageDigest digest)throws IOException{
   int n=valid;valid=-1;
   check(!closed&&n>0);
   out.write(plain,0,n);
   digest.update(plain,0,n);
  }
  public void close(){
   valid=-1;closed=true;
   Arrays.fill(header,(byte)0);Arrays.fill(plain,(byte)0);Arrays.fill(wire,(byte)0);
   plain=wire=new byte[0];
  }
 }
 private static int streamInt(Frame f,int tag)throws IOException{
  byte[] v=f.fields.get(tag);
  if(v!=null&&v.length==1&&Integer.valueOf(1).equals(f.types.get(tag)))return v[0];
  return intField(f,tag);
 }
 private void receive(){
  String phase="等待邀请";
  try{
   live();
   gate.status("电脑互传 · 等待文件邀请");
   byte[] offer=message(1);long req=request(offer);
   phase="文件清单";
   List<Entry> entries;
   try{entries=manifest(offer);}
   catch(IOException|IllegalArgumentException invalid){
    // The envelope and request id are valid. Decline this request instead
    // of making the sender time out while waiting for an acceptance.
    live();reply(2,req,number(3,1));result="文件清单无效，已拒绝接收";return;
   }
   Map<String,Entry> left=new HashMap<>();for(Entry file:entries){left.put(file.tag,file);total+=file.size;}
   // A sender may connect before sending its offer, or wait for acceptance.
   // The kernel can queue one early connection. Do not read any file bytes yet.
   phase="收件授权";
   if(!gate.approve(this,peerName,entries,total)){
    reply(2,req,number(3,1));result="已拒绝接收";return;
   }
   phase="准备存储";
   live();
   // Only preflight may decline the offer. After accepting it, never send
   // a second decision for a write/readback failure. Keep storage details
   // local; the wire response is identical to a normal refusal.
   PendingBatch<?> pending;
   try{
    pending=new PendingBatch<>(gate.storage(this),entries,total);
   }catch(PendingBatch.UnavailableException|PendingBatch.SpaceException failure){
    live();
    boolean missing=failure instanceof PendingBatch.UnavailableException;
    gate.stage(missing?Stage.STORAGE_UNAVAILABLE:Stage.SPACE_LOW);
    reply(2,req,number(3,1));
    result=missing?"下载存储暂不可用，请检查存储状态后重发":"下载空间不足，未保存文件";
    return;
   }
   try(pending){
   gate.stage(Stage.STORAGE_READY);
   reply(2,req,number(3,0));Set<Integer> used=new HashSet<>();
   phase="等待文件连接";
   long limit=System.nanoTime()+12000000000L;
   while(true){
    live();long leftMs=(limit-System.nanoTime())/1000000L;
    check(leftMs>0);server.setSoTimeout((int)leftMs);
    lane=server.accept();
    if(peer.equals(lane.getInetAddress()))break;
    lane.close();
   }
   server.close();live();
   lane.setSoTimeout(30000);DataInputStream in=new DataInputStream(new BufferedInputStream(lane.getInputStream()));
   Map<Entry,byte[]> hashes=new IdentityHashMap<>();
   try(ChunkReader chunks=new ChunkReader()){
   while(!left.isEmpty()){
    phase="等待文件流";
    Frame stream=take(3);
    phase="文件流编号";
    // Stream IDs are opaque signed i32, not counts. Reject every reuse.
    int id=streamInt(stream,1);check(used.add(id));
    phase="清单匹配";
    Entry file=left.remove(utf(stream.fields.get(5)));long declared=longField(stream,2);
    check(file!=null&&(declared==file.size||declared==-1));
    phase="名称匹配";
    byte[] label=stream.fields.get(4);
    if(label!=null&&label.length!=0){
     String display=utfBounded(label,4096);
     // A PC/Mac may include the directory path in the display label.
     // Never use the label or its path to create a file.
     check(sameBaseName(file.wireName,display));
    }
    phase="创建待发布下载项";
    try(OutputStream out=new BufferedOutputStream(pending.open(file),65536)){
     check(outgoing.offer(choice(4,integer(0,serial++),integer(1,id),integer(2,1))));
     long pos=0;
     MessageDigest digest=MessageDigest.getInstance("SHA-256");
     for(;;){
      phase=pos==file.size?"流结束校验":"数据块校验";
      live();int n=chunks.read(in,key,id,pos,file.size-pos);if(n==0)break;
      phase="写入下载项";
      live();chunks.writeTo(out,digest);pos+=n;received+=n;
      // Only authenticated non-empty content with the expected stream id,
      // offset and length counts. Never refresh on an offer, socket accept,
      // local readback or an unauthenticated UDP packet.
      lastBlockMs=System.nanoTime()/1_000_000L;
      gate.progress(this,received,total);
     }
     byte[] hash=digest.digest();
     phase="大小与摘要";
     check(pos==file.size&&file.matches(hash));
     hashes.put(file,hash);
    }
    check(outgoing.offer(choice(5,integer(0,serial++),integer(1,id),integer(2,1))));
   }
   }
   phase="完成应答";
   byte[] end=message(7);long finishId=request(end);check(received==total);
   phase="任务匹配";
   Object jobId=fields(end).get(2);
   if(jobId!=null)check(jobId instanceof byte[] && fields(offer).get(3) instanceof byte[]&&
    Arrays.equals((byte[])jobId,(byte[])fields(offer).get(3)));
   phase="保存与回读";
   live();
   // Once the authenticated completion, manifest, lengths and digests
   // agree, the received bytes no longer depend on a live TCP channel.
   // Serialize this transition with transportClosed; user cancellation
   // remains effective via close() and the per-write grant checks.
   synchronized(this){
    check(!stopped);
    window=new CommitWindow(nowMs(),total);
    saving.set(window);
    committing=true;
   }
   gate.saving(this);
   List<TransferProof> proofs=pending.commit(hashes,n->{
    window.verified(nowMs(),n);
    gate.verifying(this,n,total);
   });saved=true;
   gate.published(this,proofs);
   gate.stage(Stage.DOWNLOAD_PUBLISHED);
   synchronized(this){
    if(!stopped){
     reply(8,finishId==0?req:finishId,text(3,"wifi"));
     receiptQueued=true;
     window.queued(nowMs());
    }
   }
   result="已接收 "+entries.size()+" 个文件，已保存到 Download";
   }
  }catch(PendingBatch.PublicationUnknown uncertain){
   publicationUnknown=true;
   result=PendingBatch.PublicationUnknown.MESSAGE;
  }catch(Exception failure){
   // No exception text, payloads, addresses, paths, keys, or names.
   if(gate.directEnabled())android.util.Log.w("TabletDirect","收件停止："+phase+" "+
      (failure instanceof GeneralSecurityException?"校验":failure instanceof EOFException?"提前结束":
       failure instanceof InterruptedException?"中断":failure instanceof SocketException?"连接":"未通过"));
   result=saved?"文件已保存，对方尚未确认":"小米互传已中断，未保存文件 · "+phase;
  }
  finally{
   closeSockets();Arrays.fill(key,(byte)0);
   synchronized(this){
    ended=true;
    if(stopped||!receiptQueued)clearWindow();
   }
   notifyIfFinished();
  }
 }
 private void closeSockets(){
  try{server.close();}catch(IOException ignored){}
  try{Socket s=lane;if(s!=null)s.close();}catch(IOException ignored){}
 }
 // close() can race a final save. Never report a failed transfer while
 // a pending Download transaction is still being committed or rolled back.
 private void notifyIfFinished(){
  synchronized(this){
   if(!stopped||!ended||notified)return;
   notified=true;
  }
  boolean released=false;
  try{
   gate.finished(this,receiptPending()?"文件已校验并保存到 Download。回执送达状态未知，无需重发。":result,saved);
   released=true;
  }finally{
   synchronized(this){
    if(window!=null)window.result=released&&saved&&!cancelled?
        CommitWindow.Result.PUBLISHED:CommitWindow.Result.ABORTED;
   }
  }
 }
 void transportClosed(boolean drained){
  synchronized(this){
   if(!stopped&&ended&&receiptQueued&&drained)receiptDrained=true;
  }
  stop(false);
 }
 @Override public void close(){stop(true);}
 private void stop(boolean cancel){
  boolean interrupt;
  synchronized(this){
   if(cancel)cancelled=true;
   if(stopped&&(!cancel||ended))return;
   stopped=true;
   interrupt=!ended&&(cancel||!committing);
   if(cancel||ended||receiptQueued)clearWindow();
  }
  if(interrupt)job.interrupt();
  closeSockets();notifyIfFinished();
 }
}
