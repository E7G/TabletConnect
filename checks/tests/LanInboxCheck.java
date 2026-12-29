// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.crypto.Cipher;
import local.tabletshare.FileTransfer;
import static local.tabletshare.lyra.LyraProtocol.*;
import static local.tabletshare.lyra.LyraExpress.*;
import static local.tabletshare.lyra.InboxCheck.ok;

/** Real localhost UDP and TCP, synthetic ephemeral peer, no device or user files. */
final class LanInboxCheck implements ExpressInbox.Gate {
 private boolean mobile,tablet;
 @Override public boolean handheld(){return mobile||tablet;}
 static final byte[] DATA=("TC-OSS-CHECK-1234ABCD\n").repeat(4).getBytes(java.nio.charset.StandardCharsets.UTF_8);
 static final String SHA="db97a68dc26390c7b61dec25046fbb716818f935ce929bb8e092a1b56e6090da";
 static final String SERVICE="com.miui.mishare.connectivity:miLyraShareTransfer";
 static final int FULL=4271;
 private final ArrayDeque<byte[]> replies=new ArrayDeque<>();
 private final byte[] mediaKey=new byte[32];
 private final InetAddress loop;
 private final File folder;
 private DatagramSocket udp;
 private final LyraChannel link;
 private final InboundShare server;
 private LyraChannel.Receiver activeReceiver=this;
 private DirectLoop direct;
 @Override public boolean directEnabled(){return direct!=null;}
 private final DirectUpgrade.Background background=new DirectUpgrade.Background();
 @Override public DirectUpgrade.Join direct(){
  return direct==null?null:background.reserve(this::active,()->direct);
 }
 private volatile boolean confirmed,saved,ended;
 private BigBatch big;
 private boolean productionWriter;
 private enum BreakAt { TCP_EOF, SENDER_CANCEL, UNCERTAIN_PUBLISH, LOCK_WRITE, LOCK_READBACK }
 private BreakAt breakAt;
 private final CountDownLatch partialWritten=new CountDownLatch(1);
 private int discarded;
 private static final class BigBatch {
  final String[] names={"block-128MiB.bin",FILE,"多文件-验证.txt",EMPTY};
  final long[] sizes={128L<<20,DATA.length,137,0};
  final long total=sizes[0]+sizes[1]+sizes[2];
  final String[] hashes=new String[4];
  long written,verified;
  boolean proved;
  static final int BLOCK=256*1024;
  BigBatch()throws Exception{
   for(int i=0;i<4;i++){
    MessageDigest digest=MessageDigest.getInstance("SHA-256");
    Random generator=new Random(124+i);
    for(long offset=0;offset<sizes[i];offset+=BLOCK)digest.update(block(i,offset,generator));
    hashes[i]=hex(digest.digest());
   }
   ok(hashes[1].equals(SHA)&&hashes[3].equals(EMPTY_SHA));
  }
  byte[] block(int i,long offset,Random generator){
   if(i==1)return DATA;
   byte[] b=new byte[(int)Math.min(BLOCK,sizes[i]-offset)];
   generator.nextBytes(b);return b;
  }
  // Regenerate the same reference bytes without materializing a second
  // 128 MiB file or relying on the chunk sizes chosen by the sender.
  FileTransfer.Source source(int i){
   return new FileTransfer.Source(names[i],null,sizes[i],()->new InputStream(){
    final Random generator=new Random(124+i);
    long offset;
    byte[] bytes;
    int cursor;
    @Override public int read(byte[] out,int start,int length){
     Objects.checkFromIndexSize(start,length,out.length);
     if(length==0)return 0;
     if(offset==sizes[i])return -1;
     if(bytes==null||cursor==bytes.length){
      bytes=block(i,offset,generator);
      cursor=0;
     }
     int take=Math.min(length,bytes.length-cursor);
     System.arraycopy(bytes,cursor,out,start,take);
     cursor+=take;offset+=take;
     return take;
    }
    @Override public int read(){
     byte[] one=new byte[1];
     return read(one,0,1)==1?one[0]&255:-1;
    }
   });
  }
  String hex(byte[] hash){
   StringBuilder s=new StringBuilder();
   for(byte b:hash)s.append(String.format(Locale.ROOT,"%02x",b&255));
   return s.toString();
  }
  void checkPublished(List<File> files)throws IOException{
   ok(files.size()==names.length&&written==total&&verified==total);
   byte[] block=new byte[65536];
   for(int i=0;i<names.length;i++){
    File f=files.get(i);
    ok(f.getName().equals(names[i])&&f.length()==sizes[i]);
    try(InputStream in=Files.newInputStream(f.toPath())){
     MessageDigest d=MessageDigest.getInstance("SHA-256");
     int n;
     while((n=in.read(block))!=-1)d.update(block,0,n);
     ok(hex(d.digest()).equals(hashes[i]));
    }catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
   }
  }
 }
 private volatile String step="";
 private int sent,next;
 private final Map<Integer,byte[]> received=new HashMap<>();
 private boolean loseOneAck;
 private int awaitingRetry=-1;
 private int retries;
 private volatile boolean live=true;
 private final ExpressInbox.ScreenWindow<ExpressInbox> screen=new ExpressInbox.ScreenWindow<>();
 private ExpressInbox.ScreenWindow.Epoch epoch=screen.epoch();
 private ExpressInbox.ScreenWindow.Visit foreground;
 // No channel poll between the two events: the worker can be busy
 // parsing an invitation or reading a block while the UI is paused.
 private void lockAndRestore(){
  live=false;
  screen.revoke();
  live=true;
 }
 public boolean active(){return live&&(foreground!=null?foreground.live():screen.valid(epoch));}
 public PendingBatch.Store<File> storage(ExpressInbox job){
  ok(confirmed&&active()&&!saved);
  return new PendingBatch.Store<File>(){
   public void checkGrant(){if(!confirmed||!active())throw new IllegalStateException();}
   public long available(){
    if(batch==Batch.NO_VOLUME)return -1;
    if(batch==Batch.LOW_SPACE)return (16L<<20)+DATA.length-1;
    return folder.getUsableSpace();
   }
   public File insert(String name)throws IOException{
    File f=new File(folder,name);
    ok(f.getParentFile().equals(folder)&&f.createNewFile());
    return f;
   }
   public OutputStream write(File row)throws IOException{return Files.newOutputStream(row.toPath());}
   public InputStream read(File row)throws IOException{return Files.newInputStream(row.toPath());}
   public void publish(List<File> files)throws IOException{
    ok(!saved&&confirmed&&active()&&(batch==null||batch==Batch.GOOD));
    if(breakAt==BreakAt.UNCERTAIN_PUBLISH)throw new PendingBatch.PublicationUnknown(new IOException());
    ok(breakAt==null);
    if(big!=null)big.checkPublished(files);
    else{
     ok(files.size()==(batch==null?1:2)&&files.get(0).getName().equals(FILE));
     ok(Arrays.equals(DATA,Files.readAllBytes(files.get(0).toPath())));
     if(batch!=null)ok(files.get(1).getName().equals(localEmpty())&&Files.size(files.get(1).toPath())==0);
    }
    for(File f:files)Files.delete(f.toPath());
    saved=true;
   }
   public void discard(File file)throws IOException{ok(!saved);Files.delete(file.toPath());discarded++;}
  };
 }
 private int joinErrors;
 public void directUnavailable(){joinErrors++;}
 public boolean allowRetryHello(){return !retryDisabled&&foreground==null&&active()&&directEnabled();}
 private int missed;
 private int stalled;
 private final List<ExpressInbox.Stage> stages=new java.util.concurrent.CopyOnWriteArrayList<>();
 public void stage(ExpressInbox.Stage s){stages.add(s);}
 public void noLane(boolean replied){stalled+=replied?2:1;}
 public void noOffer(){missed++;ExpressInbox.Gate.super.noOffer();}
 public void status(String s){step=s;}
 private static final String FILE="TC-OSS-CHECK-1234ABCD.txt",EMPTY="空 文件.txt";
 private static final String EMPTY_SHA="e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
 private enum Batch { GOOD, BAD_SECOND, WRONG_NAME, DECLINE, CANCEL, WRONG_ID, BAD_JOB, NO_VOLUME, LOW_SPACE }
 private volatile Batch batch;
 private boolean sameName;
 private String localEmpty(){return sameName?"TC-OSS-CHECK-1234ABCD (1).txt":EMPTY;}
 private volatile boolean asked;
 private enum Finish { NORMAL, PAUSE, LOST_DURING_COMMIT, LOST_AFTER_SEND, USER_CANCEL, LOST_THEN_CANCEL }
 private boolean cancelSave(){return scenario==Finish.USER_CANCEL||scenario==Finish.LOST_THEN_CANCEL;}
 private boolean pauseSave(){return scenario==Finish.PAUSE||scenario==Finish.LOST_DURING_COMMIT||cancelSave();}
 private Finish scenario=Finish.NORMAL;
 private final CountDownLatch savingStarted=new CountDownLatch(1),resumeSave=new CountDownLatch(1);
 private volatile ExpressInbox savingJob;
 private volatile boolean unconfirmed;
 private boolean skipReceiptAck;
 public boolean approve(ExpressInbox job,String peer,List<ExpressInbox.Entry> items,long total){
  ok(active()&&screen.admit(epoch,job,"fixture"));
  if(big!=null){
   ok(!asked&&!saved&&peer.equals("pc")&&total==big.total&&items.size()==4&&folder.list().length==0);
   for(int i=0;i<4;i++)ok(items.get(i).name.equals(big.names[i])&&items.get(i).size==big.sizes[i]);
   asked=true;return confirmed=true;
  }
  ok(!asked&&!saved&&peer.equals("pc")&&total==DATA.length&&items.size()==(batch==null?1:2));
  ok(items.get(0).name.equals(FILE)&&items.get(0).size==DATA.length);
  if(batch!=null)ok(items.get(1).name.equals(localEmpty())&&items.get(1).size==0&&
      items.get(1).renamed()==sameName&&!items.get(0).renamed());
  try{items.clear();throw new AssertionError("mutable invitation");}catch(UnsupportedOperationException expected){}
  ok(folder.list().length==0);
  asked=true;
  return confirmed=batch!=Batch.DECLINE;
 }
 public void progress(ExpressInbox job,long n,long total){
  ok(confirmed&&n<=total);
  if(big!=null){ok(big.written<n&&total==big.total);big.written=n;}
  if(big!=null&&n>=big.sizes[2]+(4L<<20))partialWritten.countDown();
 }
 public void verifying(ExpressInbox job,long n,long total){
  if(scenario==Finish.LOST_DURING_COMMIT){
   long now=System.nanoTime()/1_000_000L;
   ok(!server.usingSocket()&&server.idleMillis(now,now-65_000)==65_000);
   ok(!server.idleExpired(now,now-65_000));
  }
  if(big!=null){ok(big.verified<=n&&n<=total&&big.written==total&&!saved);big.verified=n;}
  if(breakAt==BreakAt.LOCK_READBACK&&n>=(4L<<20)){
   ok(active()&&screen.current()==job);
   lockAndRestore();
  }
 }
 public void saving(ExpressInbox job){
  if(pauseSave()){
   savingJob=job;
   savingStarted.countDown();
   try{ok(resumeSave.await(4,TimeUnit.SECONDS));}
   catch(InterruptedException cancelled){
    ok(cancelSave());
    Thread.currentThread().interrupt();
   }
   ok(!ended);
  }
  ok(!saved&&confirmed&&active()&&(batch==null||batch==Batch.GOOD));
 }
 public void published(ExpressInbox job,List<TransferProof> proofs){
  // The real invitation has no field 4; compare independent proof
  // values here instead of claiming the sender provided a manifest hash.
  for(TransferProof proof:proofs)ok(proof.senderMatched==!productionWriter);
  if(big!=null){
   ok(saved&&proofs.size()==4);
   for(int i=0;i<4;i++){
    TransferProof proof=proofs.get(i);
    ok(proof.name.equals(big.names[i])&&proof.size==big.sizes[i]&&proof.sha256.equals(big.hashes[i]));
   }
   big.proved=true;return;
  }
  ok(saved&&proofs.size()==(batch==null?1:2));
  TransferProof proof=proofs.get(0);
  ok(proof.name.equals(FILE)&&proof.size==88&&proof.sha256.equals(SHA));
  if(batch!=null){
   TransferProof second=proofs.get(1);
   ok(second.name.equals(localEmpty())&&second.size==0&&second.sha256.equals(EMPTY_SHA));
  }
 }
 public void finished(ExpressInbox job,String s,boolean good){
  if(asked)ok(screen.release(job));
  ok(!ended&&saved==good&&folder.list().length==0);
  ok(job.publicationUnknown()==(breakAt==BreakAt.UNCERTAIN_PUBLISH));
  if(job.publicationUnknown())ok(!good&&s.equals(PendingBatch.PublicationUnknown.MESSAGE));
  if(breakAt!=null)ok(!good&&!job.receiptPending()&&!s.contains("电脑"));
  unconfirmed=job.receiptPending();
  ok(unconfirmed==s.contains("回执送达状态未知"));
  if(unconfirmed)ok(s.contains("已校验并保存")&&s.contains("无需重发"));
  step=s;ended=true;
 }
 private LanInboxCheck(LyraAccountAuth parent)throws Exception{
  this(parent,null);
 }
 private LanInboxCheck(LyraAccountAuth parent,DirectLoop path)throws Exception{
  this(parent,path,null);
 }
 private LanInboxCheck(LyraAccountAuth parent,DirectLoop path,Path sandbox)throws Exception{
  direct=path;
  loop=InetAddress.getByName("127.0.0.1");
  folder=(sandbox==null?Files.createTempDirectory("tabletconnect-local-check"):
      Files.createTempDirectory(sandbox,"receipt-")).toFile();
  udp=new DatagramSocket(0,loop);udp.setSoTimeout(8);
  LyraChannel.Listener listener=new LyraChannel.Listener(){
   public void state(String s){} public void opened(){} public void received(byte[] b){throw new AssertionError();}
   public int wifiCapabilities(){return direct==null?0:DirectUpgrade.clientCapabilities(true);}
   public int directCapabilities(){
    return live&&direct!=null&&direct.joins==1&&direct.closures==0?wifiCapabilities():0;
   }
   public int wlanChannel(InetAddress local){ok(local.equals(loop));return direct==null?0:44;}
  };
  link=new LyraChannel("00150323",new byte[0],listener,parent,"fixture","Test Pad");
  if(path!=null){
   path.owner=this;
   server=new InboundShare(link,parent,4,loop,loop,"pc","local.test",packet->{
        if(overlap==Overlap.JOIN_SEND_ERROR&&stages.contains(ExpressInbox.Stage.PC_JOIN_FAILED))
         throw new IOException("simulated unavailable release path");
        replies.add(packet);
       },
       (local,offer,sink)->direct.open(local,offer,sink));
  }else server=new InboundShare(link,parent,4,loop,loop,"pc","local.test",replies::add);
 }
 private byte[] nextReply(){
  if(replies.isEmpty())throw new AssertionError("no reply at "+step);
  return replies.remove();
 }
 private void handle(byte[] b){ok(server.handle(b,activeReceiver));}
 private String incomingService(){return activeReceiver instanceof SynergyProtocol.Invitation||activeReceiver instanceof PcProjection.Display?SynergyProtocol.SERVICE:SERVICE;}
 private int childId=FULL;
 private boolean preannounced;
 private enum Overlap {
  NONE, NEXT, EXPIRED, REVOKED, LOCKED,
  JOIN_AGAIN, JOIN_PHONE, JOIN_TABLET, JOIN_EXPIRED, JOIN_MANUAL, JOIN_OPT_OUT, JOIN_NO_OFFER,
  JOIN_FAIL, JOIN_SEND_ERROR, JOIN_RACE, JOIN_TIMEOUT, JOIN_CANCEL, JOIN_LOCK, FOREGROUND_EXIT, FOREGROUND_LOCK, LOW_SPACE, NO_VOLUME,
  DETACHED, DETACHED_EXPIRED, DETACHED_REVOKED, DETACHED_CANCEL;
  boolean initialJoin(){return name().startsWith("JOIN_");}
  boolean earlyRetry(){return this==JOIN_AGAIN||this==JOIN_PHONE||this==JOIN_TABLET;}
  boolean timeout(){return this==JOIN_TIMEOUT||this==JOIN_NO_OFFER;}
  boolean storageFailure(){return this==LOW_SPACE||this==NO_VOLUME;}
  boolean foreground(){return this==FOREGROUND_EXIT||this==FOREGROUND_LOCK;}
  boolean interruptedBeforeOffer(){return this==LOCKED||foreground();}
  boolean afterClose(){return name().startsWith("DETACHED");}
  boolean handedOff(){return this==NEXT||this==DETACHED||earlyRetry();}
 }
 private Overlap overlap=Overlap.NONE;
 private void authenticate(LyraAccountAuth pc)throws Exception{
  if(!preannounced)handle(logicalRequest(incomingService(),48,pc.accountFeature(),childId));
  ok(logicalMessage(nextReply()).type==5);
  handle(authFrame(pc.start(),128,childId));pc.accept(logicalMessage(nextReply()).authData);
  handle(authFrame(pc.nextHandshake(),128,childId));pc.accept(logicalMessage(nextReply()).authData);
  ok(pc.ready());
 }
 private byte[] preferDirect(LyraAccountAuth pc,byte[] user)throws Exception{
  // Synthetic preference only. The reply must not contain an upgrade frame.
  byte[] request=concat(number(1,1),text(2,SERVICE),bytes(3,user),number(4,16),number(5,10000),number(6,32));
  byte[] inner=concat(number(1,1),bytes(2,request),bytes(8,number(1,1)));
  byte[] logical=concat(number(1,1),number(2,128),number(3,FULL),number(4,1),bytes(5,pc.encrypt(inner)));
  byte[] env=bytes(2,bytes(1,logical));
  return ByteBuffer.allocate(env.length+4).put((byte)17).put((byte)4).putShort((short)(env.length+4)).put(env).array();
 }
 private void accepted(LyraAccountAuth pc)throws Exception{
  LogicalMessage ack=logicalMessage(nextReply(),pc);
  ok(ack.type==2&&!fields(ack.raw).containsKey(8));
 }
 private void setup(LyraAccountAuth pc,boolean inline,boolean fallback)throws Exception{
  authenticate(pc);
  new SecureRandom().nextBytes(mediaKey);
  byte[] body=concat(number(1,12),number(2,1),number(3,FULL),bytes(4,mediaKey));
  byte[] user=inline?concat(number(1,2),text(2,handheld()?"com.miui.mishare.connectivity":"pcmanager"),bytes(10,body)):new byte[0];
  handle(fallback?preferDirect(pc,user):encryptedRequest(pc,128,user,SERVICE,FULL));
  accepted(pc);
  byte[] portReq=channelFrame(2,body);
  if(!inline){
   ok(replies.isEmpty()&&!server.usingSocket());
   handle(responseAck(pc,128,FULL));
   handle(sdkReply(pc,128,portReq));
  }
  byte[] result=nextReply();ok(result[0]==41&&result[5]==1);
  byte[] control=receivedPayload(result,pc);ok(control[2]==3);
  Map<Integer,Object> f=fields(Arrays.copyOfRange(control,16,control.length));
  ok(f.get(1).equals(12L)&&f.get(5).equals(1L));
  if(inline){
   if(fallback){
    handle(preferDirect(pc,user));accepted(pc);
    ok(Arrays.equals(control,receivedPayload(nextReply(),pc))&&replies.isEmpty());
    ok(stages.equals(Arrays.asList(ExpressInbox.Stage.VERIFIED,ExpressInbox.Stage.LAN_ONLY_INLINE,
         ExpressInbox.Stage.ACCEPTED,ExpressInbox.Stage.PORT_REPLIED)));
   }
   // An ordinary SDK retry without a logical ACK must reuse the response.
   ok(server.usingSocket()&&!asked);
   handle(sdkReply(pc,128,portReq));
   ok(Arrays.equals(control,receivedPayload(nextReply(),pc))&&replies.isEmpty());
  }
  connectMedia(f);
 }
 private void connectMedia(Map<Integer,Object> f)throws Exception{
  int id=((Long)f.get(2)).intValue();
  udp.connect(loop,((Long)f.get(3)).intValue());
  sendPacket(81,sent,choice(0,integer(0,id+1),integer(1,1),integer(2,0xff00)));
  server.poll(activeReceiver);ok(server.usingSocket()&&!confirmed);
  sendPacket(81,sent++,choice(0,integer(0,id),integer(1,1),integer(2,0xff00)));
  Frame info=parse(recvPacket());ok(info.branch==4&&intField(info,0)==id);
 }
 // Only group membership is simulated. Secondary, UDP/KCP, authenticated
 // control handoff, media socket, TCP, hash checks and ACKs run normally.
 private static final class DirectLoop implements DirectUpgrade.Join,InboundShare.OpenPhysical {
  final Inet4Address loop=(Inet4Address)InetAddress.getByName("127.0.0.1");
  final DatagramSocket carrier=new DatagramSocket(0,loop);
  LanInboxCheck owner;
  int joins,closures,sent,next;
  DirectLoop()throws IOException{carrier.setSoTimeout(10);}
  final Inet4Address client=(Inet4Address)InetAddress.getByName("192.168.49.2");
  public void begin(DirectUpgrade.Offer o){ok(o.owner.isSiteLocalAddress()&&++joins==1);}
  boolean failedInPoll;
  public String failure(){return owner.overlap.earlyRetry()||owner.overlap==Overlap.JOIN_EXPIRED||
      owner.overlap==Overlap.JOIN_MANUAL||owner.overlap==Overlap.JOIN_OPT_OUT||
      owner.overlap==Overlap.JOIN_FAIL||owner.overlap==Overlap.JOIN_SEND_ERROR||failedInPoll?"simulated formation failure":null;}
  public Inet4Address poll()throws IOException{
   ok(joins==1&&closures==0);
   if(owner.overlap==Overlap.JOIN_RACE){failedInPoll=true;throw new IOException("join stopped");}
   return client;
  }
  public int groupChannel(){return 149;}
  public void close(){closures++;}
  public InboundShare.Physical open(Inet4Address local,DirectUpgrade.Offer o,LyraChannel.Sink sink)throws IOException{
   ok(local.equals(client)&&o.owner.isSiteLocalAddress()&&o.port==carrier.getLocalPort());
   DirectUpgrade.Offer fixture=new DirectUpgrade.Offer(o.ssid,o.passphrase,loop,o.port,o.server);
   return owner.link.new Secondary(loop,fixture,sink);
  }
  void expectNoReply()throws Exception{
   for(int i=0;i<6;i++){
    owner.server.poll(owner.activeReceiver);
    ok(closures==0&&owner.server.usingSocket());
    DatagramPacket p=new DatagramPacket(new byte[4096],4096);
    try{carrier.receive(p);}catch(SocketTimeoutException empty){continue;}
    ok(p.getLength()>=24&&p.getData()[4]==82);
   }
  }
  void sendControl(byte[] frame)throws IOException{
   byte[] b=segment(frame,0,sent++,next);
   carrier.send(new DatagramPacket(b,b.length));
  }
  byte[] readControl()throws Exception{
   return readControl(true);
  }
  byte[] readControl(boolean acknowledge)throws Exception{
   long deadline=System.nanoTime()+3_000_000_000L;
   while(System.nanoTime()<deadline){
    owner.server.poll(owner.activeReceiver);
    DatagramPacket p=new DatagramPacket(new byte[4096],4096);
    try{carrier.receive(p);}catch(SocketTimeoutException empty){continue;}
    ok(loop.equals(p.getAddress()));
    if(!carrier.isConnected())carrier.connect(loop,p.getPort());
    ByteBuffer b=ByteBuffer.wrap(p.getData()).order(ByteOrder.LITTLE_ENDIAN);
    if(b.get(4)==82)continue;
    ok(b.get(4)==81&&b.get(5)==0&&b.getInt(12)==next++&&b.getInt(20)==p.getLength()-24);
    byte[] ack=ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(b.getInt(0)).put((byte)82).put((byte)0).putShort((short)128)
        .putInt(b.getInt(8)).putInt(next-1).putInt(next).putInt(0).array();
    if(acknowledge)carrier.send(new DatagramPacket(ack,ack.length));
    return Arrays.copyOfRange(p.getData(),24,p.getLength());
   }
   throw new AssertionError("secondary timeout: "+owner.step);
  }
 }
 private boolean earlyLive,retryDisabled;
 private void nextBeforePoll(LyraAccountAuth pc)throws Exception{
  // Queue only a different child of the same service. No authority is
  // granted by a bare hello, and the caller's buffer is short lived.
  handle(logicalRequest(SynergyProtocol.SERVICE,48,pc.accountFeature(),FULL+7));
  handle(logicalRequest(SERVICE,48,pc.accountFeature(),FULL));
  byte[] oversized=logicalRequest(SERVICE,48,new byte[8192],FULL+5);
  handle(oversized);
  byte[] packet=logicalRequest(SERVICE,48,pc.accountFeature(),FULL+2);
  handle(packet);handle(packet);Arrays.fill(packet,(byte)0);
  handle(logicalRequest(SERVICE,48,pc.accountFeature(),FULL+3));
  ok(replies.isEmpty()&&!asked&&direct.closures==0&&background.busy());
 }
 private void migrate(LyraAccountAuth pc,boolean inline,boolean separate)throws Exception{
  authenticate(pc);
  new SecureRandom().nextBytes(mediaKey);
  byte[] body=concat(number(1,12),number(2,1),number(3,separate?0:childId),bytes(4,mediaKey),
     separate?concat(number(5,1),bytes(16,new byte[]{4,5})):new byte[0]);
  byte[] user=inline?concat(number(1,2),text(2,handheld()?"com.miui.mishare.connectivity":"pcmanager"),bytes(10,body)):new byte[0];
  byte[] req=concat(number(1,1),bytes(2,concat(number(1,1),text(2,incomingService()),bytes(3,user),
       number(4,16),number(5,10000),number(6,32))));
  // Synthetic Android role query: GO offered, no PC AP fallback.
  byte[] first=req;
  if(tablet){
   byte[] roles=concat(number(1,32),number(2,32),bytes(3,concat(number(1,1),number(2,5),number(8,1))));
   byte[] query=concat(number(1,2),bytes(3,concat(bytes(1,number(1,32)),bytes(5,roles))));
   first=concat(req,bytes(8,query));
  }
  handle(InboxCheck.reply(1,128,childId,true,pc.encrypt(first)));
  if(activeReceiver instanceof SynergyProtocol.Invitation){
   ok(replies.isEmpty());
   server.poll(activeReceiver);
  }
  LogicalMessage decision=logicalMessage(nextReply(),pc);
  ok(decision.type==2&&fields(decision.raw).containsKey(8)&&replies.isEmpty()&&!server.usingSocket());
  if(overlap==Overlap.JOIN_NO_OFFER)return;
  byte[] advertisement=DirectSmoke.offer("DIRECT-xyFixture","192.168.49.1",direct.carrier.getLocalPort(),32);
  if(tablet){
   Map<Integer,Object> q=DirectSmoke.sub(DirectSmoke.sub(fields(decision.raw),8),3);
   ok(DirectSmoke.sub(q,1).equals(Map.of(1,32L,2,44L)));
   Map<Integer,Object> chosen=DirectSmoke.sub(DirectSmoke.sub(q,5),3);
   ok(chosen.get(1).equals(1L)&&chosen.get(5).equals(32L)&&chosen.get(6).equals(1L));
   byte[] endpoint=concat(text(1,"192.168.49.1"),number(2,direct.carrier.getLocalPort()));
   byte[] wifi=concat(text(1,"DIRECT-xySynthetic"),text(2,"synthetic-key"),bytes(8,endpoint));
   advertisement=concat(number(1,1),bytes(2,bytes(1,concat(number(1,32),bytes(5,wifi)))));
  }
  byte[] attach=concat(inline?req:number(1,3),bytes(8,advertisement));
  handle(InboxCheck.reply(1,128,childId,true,pc.encrypt(attach)));
  if(inline)ok(logicalMessage(nextReply(),pc).type==2);
  ok(replies.isEmpty()&&!asked);
  if(earlyLive)nextBeforePoll(pc);
  if(overlap.initialJoin())return;
  byte[] sync=direct.readControl();
  ok(sync[0]==9&&sync[1]==4);
  direct.sendControl(wrap(concat(number(1,1),number(2,2))));
  LogicalMessage hello=logicalMessage(direct.readControl(),pc);
  ok(hello.type==7&&hello.remoteNetId==0);
  Map<Integer,Object> intro=DirectSmoke.sub(DirectSmoke.sub(fields(hello.raw),8),4);
  ok(DirectSmoke.sub(intro,5).equals(Map.of(1,32L,2,44L,3,149L)));
  byte[] ack=concat(number(1,7),bytes(8,concat(number(1,4),bytes(5,new byte[0]))));
  direct.sendControl(InboxCheck.reply(1,128,childId,true,pc.encrypt(ack)));
  byte[] request=channelFrame(2,body);
  if(!inline||separate)direct.sendControl(sdkReply(pc,128,request));
  byte[] accepted=receivedPayload(direct.readControl(),pc);
  ok(accepted[2]==3&&replies.isEmpty()&&!asked);
  if(inline&&!separate){
   byte[] bad=channelFrame(2,concat(number(1,12),number(2,1),number(3,childId+1),bytes(4,mediaKey)));
   direct.sendControl(sdkReply(pc,128,bad));
  }
  direct.sendControl(sdkReply(pc,128,request));
  // PC quick-connect sends its port inside the authenticated service
  // request. Ignore secondary copies; keep the first socket usable.
  boolean pcFile=activeReceiver==this&&!handheld();
  if(inline&&!separate&&(activeReceiver instanceof PcProjection.Display||activeReceiver instanceof SynergyProtocol.Invitation||pcFile)){
   direct.expectNoReply();
   byte[] variant=request.clone();
   variant[0]=0x11;
   direct.sendControl(sdkReply(pc,128,variant));
   direct.expectNoReply();
   // A clear frame must not dispatch an action or evict the verified lane.
   byte[] clear=channelFrame(7,new byte[0]);
   direct.sendControl(ByteBuffer.allocate(6+clear.length).put((byte)41).put((byte)4)
       .putShort((short)(6+clear.length)).put((byte)128).put((byte)0).put(clear).array());
   direct.expectNoReply();
   if(pcFile)ok(stages.contains(ExpressInbox.Stage.PORT_REPLIED)&&!asked&&direct.joins==1);
  }else ok(Arrays.equals(accepted,receivedPayload(direct.readControl(),pc)));
  connectMedia(fields(Arrays.copyOfRange(accepted,16,accepted.length)));
 }
 private void sendPacket(int cmd,int sn,byte[] data)throws IOException{
  byte[] buf=ByteBuffer.allocate(data.length+24).order(ByteOrder.LITTLE_ENDIAN)
    .putInt(0x12345678).put((byte)cmd).put((byte)0).putShort((short)128).putInt(0)
    .putInt(sn).putInt(next).putInt(data.length).put(data).array();
  udp.send(new DatagramPacket(buf,buf.length));
 }
 private byte[] recvPacket()throws Exception{
  long end=System.nanoTime()+3500000000L;
  while(!ended&&System.nanoTime()<end){
   server.poll(activeReceiver);
   byte[] buf=new byte[4096];DatagramPacket p=new DatagramPacket(buf,buf.length);
   try{udp.receive(p);}catch(SocketTimeoutException empty){continue;}
   ByteBuffer b=ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
   if(b.get(4)!=81)continue;
   ok(b.getInt(0)==0x12345678&&b.get(5)==0&&b.getInt(20)==p.getLength()-24);
   int sn=b.getInt(12);
   byte[] data=Arrays.copyOfRange(buf,24,p.getLength());
   if(sn<next){
    // A KCP retransmission reuses exactly the same encrypted payload.
    // Never deliver it twice, nor accept a changed body or an unknown SN.
    ok(Arrays.equals(received.get(sn),data));
    boolean expectedRetry=sn==awaitingRetry;
    if(expectedRetry){awaitingRetry=-1;retries++;}
    sendPacket(82,sn,new byte[0]);
    if(loseOneAck&&expectedRetry){loseOneAck=false;return data;}
    continue;
   }
   ok(sn==next&&awaitingRetry<0);next++;
   received.put(sn,data);
   if(loseOneAck){awaitingRetry=sn;continue;}
   if(!skipReceiptAck)sendPacket(82,sn,new byte[0]);
   return data;
  }
  throw new AssertionError("timeout at "+step);
 }
 private void send(byte[] e)throws Exception{
  byte[] b=LyraAccountAuth.crypt(Cipher.ENCRYPT_MODE,mediaKey,choice(1,node(5,0,e)));
  sendPacket(81,sent++,ByteBuffer.allocate(b.length+8).putShort((short)0x8258)
    .putShort((short)(8+b.length)).putInt(1).put(b).array());
 }
 private Frame receive(int kind)throws Exception{
  byte[] p=recvPacket();
  Frame outer=parse(LyraAccountAuth.crypt(Cipher.DECRYPT_MODE,mediaKey,Arrays.copyOfRange(p,8,p.length)));
  ok(outer.branch==1);Frame msg=parse(outer.fields.get(0));ok(msg.branch==kind);return msg;
 }
 private void chunk(OutputStream out,byte[] key,long at,byte[] b)throws Exception{
  chunk(out,key,1,at,b);
 }
 private void chunk(OutputStream out,byte[] key,int id,long at,byte[] b)throws Exception{
  byte[] meta=streamlet(id,at,b.length);
  byte[] wire=fixtureEncode(key,concat(b,meta,new byte[]{0,(byte)meta.length}));
  out.write(ByteBuffer.allocate(10).putShort((short)0).putInt((int)at).putInt(wire.length).array());
  out.write(wire);out.flush();
 }
 // Independent frame builder; do not use the writer under test.
 static byte[] fixtureEncode(byte[] key,byte[] plain)throws Exception{
  byte[] iv=new byte[12];new SecureRandom().nextBytes(iv);
  javax.crypto.Cipher cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
  cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,new javax.crypto.spec.SecretKeySpec(key,"AES"),
      new javax.crypto.spec.GCMParameterSpec(128,iv));
  byte[] encrypted=cipher.doFinal(plain);
  return concat(iv,Arrays.copyOfRange(encrypted,encrypted.length-16,encrypted.length),
      Arrays.copyOf(encrypted,encrypted.length-16));
 }
 private void finish()throws Exception{
  long until=System.nanoTime()+3000000000L;
  while((!ended||server.usingSocket())&&System.nanoTime()<until){server.poll(this);Thread.sleep(2);}
  ok(ended&&!server.usingSocket());
 }
 private void holdCommit()throws Exception{
  long until=System.nanoTime()+3_000_000_000L;
  try{
   while(savingStarted.getCount()!=0&&System.nanoTime()<until)server.poll(this);
   ok(savingStarted.getCount()==0&&!saved&&!ended&&server.usingSocket());
   // Pump the real receiver during a paused commit. Transport ACKs are OK,
   // but no application success receipt may appear until publication.
   for(int i=0;i<3;i++){
    server.poll(this);
    DatagramPacket p=new DatagramPacket(new byte[4096],4096);
    try{udp.receive(p);ok(p.getData()[4]==82);}catch(SocketTimeoutException empty){}
   }
   if(scenario==Finish.LOST_DURING_COMMIT||scenario==Finish.LOST_THEN_CANCEL){
    server.close();ok(!server.usingSocket()&&!ended&&!saved);
    long now=System.nanoTime()/1_000_000L;
    // Detachment must not make readback look like network activity.
    ok(server.idleMillis(now,now-65_000)==65_000);
    ok(!server.idleExpired(now,now-65_000));
    ok(server.idleExpired(now+61_000,now-65_000));
    if(overlap.afterClose()){
     // Real PC disconnected before publication. The receipt callback still
     // owns the background ticket. No second child may start yet.
     ok(!background.busy()&&direct.closures==1);
     handle(logicalRequest(SERVICE,48,new byte[]{42},FULL));
     handle(logicalRequest(SERVICE,48,new byte[8192],FULL+7));
     byte[] next=logicalRequest(SERVICE,48,new byte[]{42},FULL+2);
     handle(next);handle(next);Arrays.fill(next,(byte)0);
     if(!replies.isEmpty()){
      resumeSave.countDown();finish();
      throw new AssertionError("hello answered during detached save");
     }
     server.poll(this);
     ok(replies.isEmpty()&&!server.usingSocket()&&!ended&&!saved);
     if(overlap==Overlap.DETACHED_EXPIRED)server.poll(this,System.nanoTime()+5_000_000_000L);
     if(overlap==Overlap.DETACHED_REVOKED){live=false;server.poll(this);live=true;}
     if(overlap==Overlap.DETACHED)Thread.sleep(53);
    }
    if(cancelSave()){
     savingJob.close();
     ok(server.idleExpired(now,now-65_000));
    }
   }else if(cancelSave())savingJob.close();
  }finally{resumeSave.countDown();}
 }
 private void transfer(boolean correct)throws Exception{
  Frame hello=receive(1);ok(!confirmed&&!saved);
  String name="TC-OSS-CHECK-1234ABCD.txt";
  try(Socket tcp=new Socket(loop,intField(hello,3))){
   byte[] row=concat(text(1,name),number(2,DATA.length),text(3,"f"),text(4,correct?SHA:"0".repeat(64)));
   byte[] offer=concat(number(1,1),bytes(2,concat(number(1,42),bytes(5,row))),number(3,1));
   send(choice(2,integer(0,1),node(5,1,Arrays.copyOf(offer,7)),node(1,2,new byte[]{1})));
   server.poll(this);ok(!confirmed);
   send(business(1,Arrays.copyOfRange(offer,7,offer.length)));
   Frame accepted=receive(2);ok(confirmed&&!saved&&fields(accepted.fields.get(1)).get(1).equals(2L));
   if(overlap!=Overlap.NONE){
    // While the first batch is still being received, never stash a hello.
    handle(logicalRequest(SERVICE,48,new byte[]{42},FULL+9));
    ok(replies.isEmpty()&&server.usingSocket());
   }
   send(choice(3,integer(0,2),node(1,1,new byte[]{0}),longInteger(2,DATA.length),string(3,""),string(4,"C:\\Test\\"+name),string(5,"f")));
   ok(intField(receive(4),1)==0);
   chunk(tcp.getOutputStream(),hello.fields.get(4),0,0,DATA);
   chunk(tcp.getOutputStream(),hello.fields.get(4),0,DATA.length,new byte[0]);
   if(correct){
    ok(intField(receive(5),1)==0&&!saved);
    send(business(3,number(1,7)));
    if(pauseSave()){
     holdCommit();
     if(scenario!=Finish.PAUSE){
      finish();
      boolean committed=scenario==Finish.LOST_DURING_COMMIT;
      ok(saved==committed&&unconfirmed==committed&&savingJob.poll()==null);
      return;
     }
    }
    skipReceiptAck=scenario==Finish.LOST_AFTER_SEND||overlap!=Overlap.NONE;
    Map<Integer,Object> ack=fields(receive(2).fields.get(1));
    ok(ack.get(1).equals(8L)&&fields((byte[])ack.get(2)).get(1).equals(42L));
    if(overlap!=Overlap.NONE){
     ok(saved&&!ended&&server.usingSocket()&&background.busy());
     handle(logicalRequest(SynergyProtocol.SERVICE,48,new byte[]{42},FULL+1));
     handle(logicalRequest(SERVICE,48,new byte[8192],FULL+7));
     byte[] invalid=logicalRequest(SERVICE,48,new byte[]{42},FULL+8);
     invalid[3]^=1;handle(invalid);
     handle(logicalRequest(SERVICE,48,new byte[]{42},FULL));
     byte[] queued=logicalRequest(SERVICE,48,new byte[]{42},FULL+2);
     handle(queued);handle(queued);Arrays.fill(queued,(byte)0);
     handle(logicalRequest(SERVICE,48,new byte[]{42},FULL+3));
     ok(replies.isEmpty()&&!ended&&server.usingSocket()&&direct.closures==0);
     if(overlap==Overlap.REVOKED){
      live=false;server.poll(this);finish();live=true;
      ok(saved&&unconfirmed&&replies.isEmpty());return;
     }
     skipReceiptAck=false;sendPacket(82,next-1,new byte[0]);
     if(overlap==Overlap.EXPIRED)server.poll(this,System.nanoTime()+5_000_000_000L);
    }
    if(skipReceiptAck){ok(saved&&!ended);server.close();}
   }
   finish();ok(saved==correct&&unconfirmed==skipReceiptAck);
  }
 }
 // Open the TCP lane *after* the decision. The single-file test uses early TCP.
 private void multi(Batch mode)throws Exception{
  batch=mode;
  Frame hello=receive(1);
  byte[] one=concat(text(1,FILE),number(2,DATA.length),text(3,"first"),text(4,SHA));
  String original=sameName?FILE:EMPTY;
  byte[] two=concat(text(1,original),number(2,0),text(3,"empty"),text(4,EMPTY_SHA));
  byte[] offer=concat(number(1,1),bytes(2,concat(number(1,55),text(3,"batch"),bytes(5,one),bytes(5,two))),number(3,1));
  int split=offer.length-two.length;
  send(choice(2,integer(0,1),node(5,1,Arrays.copyOf(offer,split)),node(1,2,new byte[]{1})));
  server.poll(this);ok(!asked);
  send(business(1,Arrays.copyOfRange(offer,split,offer.length)));
  Map<Integer,Object> answer=fields(receive(2).fields.get(1));
  ok(asked&&!saved&&answer.get(1).equals(2L));
  Map<Integer,Object> reply=fields((byte[])answer.get(2));
  ok(reply.get(1).equals(55L));
  if(mode==Batch.NO_VOLUME||mode==Batch.LOW_SPACE){
   ok(confirmed&&reply.size()==2&&reply.get(3).equals(1L));
   finish();
   ok(!saved&&discarded==0&&!stages.contains(ExpressInbox.Stage.STORAGE_READY));
   ok(stages.contains(mode==Batch.NO_VOLUME?ExpressInbox.Stage.STORAGE_UNAVAILABLE:ExpressInbox.Stage.SPACE_LOW));
   ok(step.startsWith(mode==Batch.NO_VOLUME?"下载存储暂不可用":"下载空间不足"));
   return;
  }
  if(mode==Batch.DECLINE){
   ok(!confirmed&&reply.get(3).equals(1L));finish();ok(!saved);return;
  }
  ok(confirmed&&reply.get(3).equals(0L));
  try(Socket tcp=new Socket(loop,intField(hello,3))){
   // Zero-length second entry arrives first, on a non-sequential stream id.
   boolean localAlias=sameName&&mode==Batch.WRONG_NAME;
   send(choice(3,integer(0,2),integer(1,17),longInteger(2,0),
       string(4,localAlias?localEmpty():original),string(5,"empty")));
   if(localAlias){finish();ok(!saved);return;}
   ok(intField(receive(4),1)==17&&!saved);
   chunk(tcp.getOutputStream(),hello.fields.get(4),17,0,new byte[0]);
   ok(intField(receive(5),1)==17&&!saved);
   if(mode==Batch.CANCEL){
    send(business(3,number(1,5)));finish();ok(!saved);return;
   }
   send(choice(3,integer(0,3),integer(1,9),longInteger(2,-1),
     string(4,mode==Batch.WRONG_NAME?"other.txt":FILE),string(5,mode==Batch.WRONG_ID?"empty":"first")));
   if(mode==Batch.WRONG_NAME||mode==Batch.WRONG_ID){finish();ok(!saved);return;}
   ok(intField(receive(4),1)==9&&!saved);
   byte[] second=DATA.clone();if(mode==Batch.BAD_SECOND)second[7]^=1;
   chunk(tcp.getOutputStream(),hello.fields.get(4),9,0,second);
   chunk(tcp.getOutputStream(),hello.fields.get(4),9,second.length,new byte[0]);
   if(mode==Batch.BAD_SECOND){finish();ok(!saved);return;}
   ok(intField(receive(5),1)==9&&!saved);
   send(business(4,concat(number(1,7),bytes(2,concat(number(1,56),text(2,mode==Batch.BAD_JOB?"other":"batch"))))));
   if(mode==Batch.BAD_JOB||breakAt==BreakAt.UNCERTAIN_PUBLISH){finish();ok(!saved);return;}
   Map<Integer,Object> ack=fields(receive(2).fields.get(1));
   ok(saved&&ack.get(1).equals(8L)&&fields((byte[])ack.get(2)).get(1).equals(56L));
   finish();ok(saved);
  }
 }
 // Exercise the full authenticated receiver, not just a stream codec or a
 // store. Only ephemeral loopback sockets and generated fixture bytes.
 private void largeTransfer()throws Exception{
  Frame hello=receive(1);
  byte[] body=concat(number(1,65),text(3,"large"));
  for(int i=0;i<4;i++)body=concat(body,bytes(5,concat(text(1,big.names[i]),number(2,big.sizes[i]),
      text(3,"tag"+i),text(4,big.hashes[i]))));
  send(business(1,concat(number(1,1),bytes(2,body),number(3,1))));
  Map<Integer,Object> result=fields(receive(2).fields.get(1));
  ok(confirmed&&!saved&&result.get(1).equals(2L)&&fields((byte[])result.get(2)).get(3).equals(0L));
  try(Socket tcp=new Socket(loop,intField(hello,3))){
   int serial=2;
   for(int i:new int[]{3,2,0,1}){
    int id=19+3*i;
    send(choice(3,integer(0,serial++),integer(1,id),longInteger(2,big.sizes[i]),
         string(4,big.names[i]),string(5,"tag"+i)));
    ok(intField(receive(4),1)==id&&!saved);
    Random generator=new Random(124+i);
    long pos=0;
    while(pos<big.sizes[i]){
     byte[] b=big.block(i,pos,generator);
     chunk(tcp.getOutputStream(),hello.fields.get(4),id,pos,b);
     pos+=b.length;
     if(pos%(4L<<20)==0)server.poll(this);
     if(breakAt!=null&&breakAt!=BreakAt.LOCK_READBACK&&i==0&&pos==(4L<<20)){
      ok(partialWritten.await(3,TimeUnit.SECONDS)&&folder.list().length==3);
      ok(!saved&&big.written==big.sizes[2]+pos&&big.verified==0);
      if(breakAt==BreakAt.LOCK_WRITE)lockAndRestore();
      else if(breakAt==BreakAt.TCP_EOF)tcp.shutdownOutput();
      else send(business(serial,number(1,5)));
      finish();
      ok(!saved&&!unconfirmed&&!big.proved&&discarded==3&&folder.list().length==0);
      return;
     }
    }
    chunk(tcp.getOutputStream(),hello.fields.get(4),id,pos,new byte[0]);
    ok(intField(receive(5),1)==id&&!saved);
    long now=System.nanoTime()/1_000_000L;
    // Simulate the 60s service watchdog on a silent primary while the
    // verified secondary still carries bytes. Empty files don't extend it.
    long idle=server.idleMillis(now,now-65_000);
    if(i==3)ok(idle==65_000);else ok(idle<60_000);
    ok(server.idleMillis(now+61_000,now-65_000)>60_000);
    ok(server.idleMillis(now,now)==0);
   }
   send(business(serial,concat(number(1,7),bytes(2,concat(number(1,66),text(2,"large"))))));
   if(breakAt==BreakAt.LOCK_READBACK){
    finish();
    ok(!active()&&big.verified>=(4L<<20)&&big.verified<big.total&&big.written==big.total);
    ok(!saved&&!unconfirmed&&!big.proved&&discarded==4&&folder.list().length==0);
    return;
   }
   loseOneAck=true;
   Map<Integer,Object> ack=fields(receive(2).fields.get(1));
   ok(ack.get(1).equals(8L)&&fields((byte[])ack.get(2)).get(1).equals(66L));
   finish();
   ok(saved&&big.proved&&!unconfirmed&&retries==1);
   long now=System.nanoTime()/1_000_000L;
   ok(server.idleMillis(now,now-65_000)==65_000);
   ok(server.idleExpired(now,now-65_000));
  }
 }
 // Exercise both shipping file codecs on one device. The SDK envelope
 // and radio are fixtures. The payload is carried over real loopback TCP.
 private void sendProductionBatch()throws Exception{
  Frame hello=receive(1);
  List<FileTransfer.Source> sources=new ArrayList<>();
  for(int i=0;i<big.names.length;i++)sources.add(big.source(i));
  String job="large";
  PcReplies receipts=new PcReplies();
  try(LyraExpress sender=new LyraExpress(message->{})){
   sender.connect(loop,hello);
   for(byte[] envelope:invitation(sources,"pc",job,"local.test",true,true))send(envelope);
   receipts.sent(1);
   ok(receipts.accept(receive(2))==2&&confirmed&&!saved);
   int serial=2;
   List<TransferProof> sentProofs=new ArrayList<>();
   for(int i=0;i<sources.size();i++){
    FileTransfer.Source file=sources.get(i);
    int id=i+1;
    send(stream(serial++,id,file));
    Frame ready=receive(4);
    ok(intField(ready,1)==id&&intField(ready,2)==1);
    long[] progressed={0};
    TransferProof result=sender.sendFile(id,file,n->{
     ok(n>=progressed[0]&&n<=file.size);
     progressed[0]=n;
    });
    Frame receipt=receive(5);
    ok(intField(receipt,1)==id&&intField(receipt,2)==1&&!saved);
    ok(progressed[0]==file.size&&result.name.equals(file.name)&&result.size==file.size&&
       result.sha256.equals(big.hashes[i]));
    sentProofs.add(result);
   }
   TransferProof.requireBatch(sentProofs,big.names.length,big.total);
   send(business(serial,concat(number(1,7),bytes(2,concat(number(1,2),text(2,job))))));
   receipts.sent(7);
   loseOneAck=true;
   ok(receipts.accept(receive(2))==8);
   finish();
   ok(saved&&big.proved&&!unconfirmed&&retries==1&&discarded==0);
  }
 }
 private void malformedClaim()throws Exception{
  receive(1);
  byte[] first=concat(text(1,FILE),number(2,DATA.length),text(3,"first"),text(4,SHA));
  byte[] second=concat(text(1,EMPTY),text(3,"second"),text(4,EMPTY_SHA),text(4,""));
  byte[] rows=concat(number(1,55),bytes(5,first),bytes(5,second));
  byte[] offer=concat(number(1,1),bytes(2,rows),number(3,1));
  int split=offer.length-4;
  send(choice(2,integer(0,1),node(5,1,Arrays.copyOf(offer,split)),node(1,2,new byte[]{1})));
  server.poll(this);ok(!asked);
  send(business(1,Arrays.copyOfRange(offer,split,offer.length)));
  Map<Integer,Object> answer=fields(receive(2).fields.get(1));
  Map<Integer,Object> result=fields((byte[])answer.get(2));
  ok(answer.get(1).equals(2L)&&result.get(1).equals(55L)&&result.get(3).equals(1L));
  finish();
  ok(!asked&&!confirmed&&!saved&&!unconfirmed&&discarded==0&&folder.list().length==0);
  ok(!stages.contains(ExpressInbox.Stage.STORAGE_READY)&&!stages.contains(ExpressInbox.Stage.DOWNLOAD_PUBLISHED));
 }
 static void largeInterop(LyraAccountAuth parent,KeyPair pc,KeyPair pad,Path sandbox)throws Exception{
  InboxCheck.hashClaims();
  LanInboxCheck invalid=new LanInboxCheck(parent,null,sandbox);
  LyraAccountAuth sender=new LyraAccountAuth(InboxCheck.id(pc,pad));
  try{
   invalid.setup(sender,true,false);
   invalid.malformedClaim();
   ok(invalid.ended&&parent.ready()&&invalid.replies.isEmpty());
  }finally{
   sender.clear();invalid.server.close();invalid.link.close();invalid.udp.close();Files.delete(invalid.folder.toPath());
  }
  System.out.println("PASS: manifest rejected before approval and storage, split duplicate hash, refusal returned");
  largeCase(parent,pc,pad,sandbox,null,true,false);
  largeCase(parent,pc,pad,sandbox,null,false,true);
  for(BreakAt failure:new BreakAt[]{null,BreakAt.TCP_EOF,BreakAt.SENDER_CANCEL,BreakAt.LOCK_WRITE,BreakAt.LOCK_READBACK}){
   largeCase(parent,pc,pad,sandbox,failure,failure==BreakAt.TCP_EOF,failure==BreakAt.SENDER_CANCEL);
  }
 }
 private static void largeCase(LyraAccountAuth parent,KeyPair pc,KeyPair pad,Path sandbox,
                               BreakAt failure,boolean mobile,boolean tablet)throws Exception{
   DirectLoop path=new DirectLoop();
   try(DatagramSocket carrier=path.carrier){
    LanInboxCheck t=new LanInboxCheck(parent,path,sandbox);
    LyraAccountAuth remote=new LyraAccountAuth(InboxCheck.id(pc,pad));
    try{
     ok(t.loop.isLoopbackAddress()&&t.folder.getUsableSpace()>(256L<<20));
     t.mobile=mobile;
     t.tablet=tablet;
     t.productionWriter=failure==null&&!t.handheld();
     t.breakAt=failure;
     t.big=new BigBatch();
     t.migrate(remote,true,!tablet||failure!=null);
     if(t.productionWriter)t.sendProductionBatch();else t.largeTransfer();
     ok(t.replies.isEmpty()&&t.ended&&parent.ready()&&t.saved==(failure==null)&&t.screen.current()==null);
     ok(t.stages.contains(ExpressInbox.Stage.DOWNLOAD_PUBLISHED)==(failure==null));
     if(t.handheld())ok(t.stages.contains(ExpressInbox.Stage.MOBILE_DIRECT_REQUEST));
     if(failure==null)ok(t.big.proved&&t.discarded==0&&t.big.written==t.big.total&&t.big.verified==t.big.total);
     ok(path.joins==1&&path.closures==1&&!t.server.usingSocket()&&!t.background.busy());
     ok(t.folder.list().length==0);
    }finally{
     remote.clear();t.server.close();t.link.close();t.udp.close();Files.delete(t.folder.toPath());
    }
   }
   System.out.println("PASS: large interop "+(failure==null&&(mobile||tablet)?
     (mobile?"phone separate":"tablet inline")+", 128 MiB + 88 + 137 + empty, reordered, four manifest SHA-256 readbacks and ACK retry":
     failure==null?
     "128 MiB + 88 + 137 + empty, four independent sender and receiver SHA-256, readback and ACK retry":
     failure==BreakAt.LOCK_READBACK?"LOCK_READBACK at 4 MiB, four rows discarded, no success receipt":
     failure+" at 4 MiB, all three rows discarded"));
 }
 private static void checkInline()throws Exception{
  byte[] key=new byte[32];new SecureRandom().nextBytes(key);
  byte[] compact=concat(number(1,7),bytes(4,key));
  byte[] expanded=concat(number(1,7),number(2,1),number(3,FULL),bytes(4,key));
  byte[] packet=SdkFileLane.inlineRequest(bytes(10,compact),FULL);
  ok(Arrays.equals(packet,channelFrame(2,expanded)));
  ok(Arrays.equals(packet,SdkFileLane.directRequest(channelFrame(2,compact),FULL)));
  ok(Arrays.equals(packet,SdkFileLane.directRequest(packet,FULL)));
  byte[] ext=concat(number(5,1),bytes(16,new byte[]{0,1}),new byte[]{49,1,2,3,4,5,6,7,8,61,1,2,3,4});
  ok(Arrays.equals(packet,SdkFileLane.directRequest(channelFrame(2,concat(ext,expanded)),FULL)));
  ok(Arrays.equals(packet,SdkFileLane.profileRequest(bytes(10,concat(ext,expanded)),FULL)));
  ok(SdkFileLane.profileRequest(bytes(10,new byte[0]),FULL)==null);
  for(byte[] bad:new byte[][]{concat(ext,expanded,number(5,1)),concat(expanded,bytes(4,key)),
     concat(number(1,7),number(3,FULL+1),bytes(4,key),ext),
     concat(number(1,7),bytes(4,new byte[31]),ext),concat(expanded,new byte[]{73,0})}){
   try{SdkFileLane.profileRequest(bytes(10,bad),FULL);throw new AssertionError("invalid profile port accepted");}
   catch(IOException|IllegalArgumentException expected){}
  }
  System.out.println("PASS: profile-only port extension, rejected mismatched session, duplicate and malformed fields");
  byte[] spkiExt=bytes(5,new byte[91]);
  ok(Arrays.equals(packet,SdkFileLane.inlineRequest(bytes(10,concat(ext,expanded)),FULL)));
  ok(Arrays.equals(packet,SdkFileLane.inlineRequest(bytes(10,concat(expanded,spkiExt)),FULL)));
  ok(SdkFileLane.inlineRequest(bytes(10,new byte[0]),FULL)==null);
  try{SdkFileLane.inlineRequest(bytes(10,concat(expanded,bytes(5,new byte[500]))),FULL);throw new AssertionError("oversize LAN extension");}
  catch(IOException expected){}
  ok(ExpressInbox.sameBaseName("测试-视频.mp4","/Volumes/Share/嵌套目录/".repeat(20)+"测试-视频.mp4"));
  ok(ExpressInbox.sameBaseName("caf\u00e9.txt","/tmp/cafe\u0301.txt"));
  ok(!ExpressInbox.sameBaseName("a.txt","/tmp/b.txt"));
  byte[] fixedFields=concat(new byte[]{9,1,2,3,4,5,6,7,8,21,1,2,3,4},
      bytes(5,concat(text(1,"fixed.bin"),number(2,4),text(3,"fx1"))));
  ok(ExpressInbox.manifest(fixedFields).size()==1);
  for(byte[] bad:new byte[][]{number(5,1),number(1,7),number(3,FULL+1),bytes(4,key),new byte[]{73,0}}){
   try{SdkFileLane.directRequest(channelFrame(2,concat(expanded,ext,bad)),FULL);throw new AssertionError("bad extension");}
   catch(IOException|IllegalArgumentException expected){}
  }
  for(long token:new long[]{0L,0x100000001L,Long.MIN_VALUE,-1L}){
   try(SdkFileLane.DirectBinding pin=new SdkFileLane.DirectBinding();SdkFileLane codec=new SdkFileLane()){
    byte[] raw=concat(number(3,token),number(2,1),bytes(4,key),number(1,7));
    ok(SdkFileLane.inlineRequest(bytes(10,raw),FULL,pin)==null);
    try{codec.acceptBoundRequest(channelFrame(2,compact),FULL,4567,pin);throw new AssertionError("missing token");}
    catch(IOException expected){}
    byte[] reply=codec.acceptBoundRequest(channelFrame(2,raw),FULL,4567,pin);
    ok(reply[2]==3);
   }
  }
  try(SdkFileLane.DirectBinding pin=new SdkFileLane.DirectBinding()){
   ok(SdkFileLane.inlineRequest(bytes(10,expanded),FULL+1,pin)==null);
   ok(pin.portId(FULL+1)==FULL);
   ok(Arrays.equals(packet,pin.confirm(packet,FULL+1)));
   for(int i:new int[]{17,21,packet.length-1}){
    byte[] bad=packet.clone();bad[i]^=1;
    try{pin.confirm(bad,FULL+1);throw new AssertionError("divergent port");}
    catch(IOException expected){}
   }
   try{pin.confirm(packet,FULL+2);throw new AssertionError("wrong child");}
   catch(IOException expected){}
   pin.close();
   try{pin.confirm(packet,FULL+1);throw new AssertionError("stale binding");}
   catch(IOException expected){}
  }
  for(long opaque:new long[]{Long.MIN_VALUE,-1L,7L}){
   byte[] small=concat(number(1,opaque),bytes(4,key));
   byte[] normalized=SdkFileLane.directRequest(channelFrame(2,small),FULL);
   try(SdkFileLane lane=new SdkFileLane()){
    byte[] response=lane.acceptRequest(normalized,FULL,4567);
    ok(Long.valueOf(opaque).equals(fields(Arrays.copyOfRange(response,16,response.length)).get(1)));
   }
  }
  for(byte[] invalid:new byte[][]{
    concat(number(1,0),bytes(4,key)),concat(compact,bytes(4,key)),
    concat(number(1,7),number(2,2),bytes(4,key)),
    concat(number(1,7),number(3,FULL+1),bytes(4,key)),
    concat(number(1,7),bytes(4,new byte[16]))}){
   try{SdkFileLane.directRequest(channelFrame(2,invalid),FULL);throw new AssertionError("invalid direct port");}
   catch(IOException expected){}
  }
  ok(SdkFileLane.inlineRequest(text(2,"pcmanager"),FULL)==null);
  for(byte[] user:new byte[][]{
   bytes(10,concat(number(1,7),number(2,2),bytes(4,key))),
   bytes(10,concat(number(1,7),number(3,FULL+1),bytes(4,key))),
   bytes(10,concat(number(1,7),bytes(4,new byte[16]))),
   bytes(10,concat(compact,bytes(4,key))),concat(bytes(10,compact),bytes(10,compact))}){
   try{SdkFileLane.inlineRequest(user,FULL);throw new AssertionError("invalid inline accepted");}
   catch(IOException expected){}
  }
  try(SdkFileLane sdk=new SdkFileLane()){
   byte[] answer=sdk.acceptRequest(packet,FULL,4567);
   key[1]^=1;
   for(byte[] bad:new byte[][]{
    concat(number(1,7),number(2,1),number(3,FULL),bytes(4,key)),
    concat(number(1,8),Arrays.copyOfRange(expanded,2,expanded.length))}){
    try{sdk.acceptRequest(channelFrame(2,bad),FULL,4567);throw new AssertionError("replacement");}
    catch(IOException expected){}
   }
   ok(Arrays.equals(answer,sdk.acceptRequest(packet,FULL,4567)));
  }
 }
 private enum ProfileCase { PC, TABLET, DUPLICATE, LATE, TIMEOUT, REVOKED }
 private void centerSdk(LyraAccountAuth c,ProfileCase scenario)throws Exception{
  boolean pc=scenario==ProfileCase.PC;
  boolean stale=scenario==ProfileCase.LATE||scenario==ProfileCase.TIMEOUT||scenario==ProfileCase.REVOKED;
  CenterChannelCheck host=new CenterChannelCheck();
  host.handset=!pc;host.phone=!pc&&scenario!=ProfileCase.TABLET;
  host.panel=scenario==ProfileCase.DUPLICATE;
  CenterChannel profile=new CenterChannel(host);
  activeReceiver=profile;
  server.centerOnly();
  int slot=129;
  server.handle(logicalRequest(CenterChannel.SERVICE,16,c.accountFeature(),FULL),profile);
  ok(logicalMessage(nextReply()).type==5);
  server.handle(authFrame(c.start(),slot,FULL),profile);
  c.accept(logicalMessage(nextReply()).authData);
  server.handle(authFrame(c.nextHandshake(),slot,FULL),profile);
  c.accept(logicalMessage(nextReply()).authData);
  ok(c.ready());
  try(SdkFileLane sender=new SdkFileLane()){
   byte[] request=sender.request(FULL);
   byte[] compact=Arrays.copyOfRange(request,16,request.length);
   byte[] user=concat(number(1,2),text(2,"local.test"),bytes(10,concat(compact,number(5,1))));
   byte[] service=concat(number(1,1),text(2,CenterChannel.SERVICE),bytes(3,user),number(4,16),number(5,10000));
   byte[] logical=concat(number(1,1),number(2,slot),number(3,FULL),number(4,1),
     bytes(5,c.encrypt(concat(number(1,1),bytes(2,service)))));
   byte[] env=bytes(2,bytes(1,logical));
   server.handle(ByteBuffer.allocate(env.length+4).put((byte)17).put((byte)4).putShort((short)(env.length+4)).put(env).array(),profile);
   accepted(c);
   byte[] response=receivedPayload(nextReply(),c);
   int port=sender.port(response);
   server.handle(responseAck(c,slot,FULL),profile);
   Map<Integer,Object> attrs=fields(compact);
   byte[] retry=channelFrame(2,concat(number(1,(Long)attrs.get(1)),bytes(4,(byte[])attrs.get(4))));
   if(stale){
    byte[] wrong=channelFrame(2,concat(number(1,(Long)attrs.get(1)),number(3,FULL+1),bytes(4,(byte[])attrs.get(4))));
    server.handle(sdkReply(c,slot,wrong),profile);
    ok(replies.isEmpty()&&server.usingSocket()&&!profile.hasInbound()&&host.count==0);
    long start=System.nanoTime();
    server.poll(profile,start+2_100_000_000L);
    if(!server.usingSocket())throw new AssertionError("late phone request cut off the original inline port");
    ok(replies.isEmpty()&&!profile.hasInbound()&&host.count==0);
    if(scenario==ProfileCase.REVOKED){
     host.live=false;
     server.poll(profile,start+2_200_000_000L);
     ok(!server.usingSocket()&&!profile.hasInbound()&&host.count==0&&replies.isEmpty());
     System.out.println("PASS: phone inline revocation releases pending socket immediately");
     return;
    }
    server.handle(sdkReply(c,slot,wrong),profile);
    ok(replies.isEmpty()&&server.usingSocket()&&!profile.hasInbound());
    if(scenario==ProfileCase.TIMEOUT){
     server.poll(profile,start+14_000_000_000L);
     ok(server.usingSocket()&&replies.isEmpty());
     server.poll(profile,start+15_100_000_000L);
     ok(!server.usingSocket()&&!profile.hasInbound()&&host.count==0);
     ok(logicalMessage(nextReply(),c).type==4&&replies.isEmpty());
     server.poll(profile,System.nanoTime()+32000000000L);
     ok(replies.isEmpty());
     System.out.println("PASS: phone inline timeout at original deadline, one authenticated release");
     return;
    }
   }
   if(!stale){
    server.handle(sdkReply(c,slot,retry),profile);
    if(scenario==ProfileCase.TABLET||scenario==ProfileCase.DUPLICATE)
     ok(Arrays.equals(response,receivedPayload(nextReply(),c)));
    if(scenario==ProfileCase.DUPLICATE)server.handle(sdkReply(c,slot,retry),profile);
    ok(replies.isEmpty()&&server.usingSocket());
    retry[retry.length-1]^=1;
    server.handle(sdkReply(c,slot,retry),profile);
    ok(replies.isEmpty()&&server.usingSocket());
    System.out.println("PASS: repeated profile port uses original LAN socket, conflicting key rejected");
    if(scenario==ProfileCase.TABLET)return;
   }
   udp.connect(loop,port);
   sendPacket(81,sent++,sender.associate());
   sender.confirm(recvPacket());
   if(pc){
    host.allowed=true;
    // The manager can send six messages immediately after association;
    // use synthetic power/status commands, not a recording of the user.
    byte[] go=concat(new byte[]{3,0,1},"Account/Laptop".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    byte[] power=CenterChannel.request(0,0),status=CenterChannel.request(3,0);
    ok(go.length==17);
    for(byte[] command:new byte[][]{power,go,status,power,status,power})
     sendPacket(81,sent++,sender.encode(command));
    for(int method:new int[]{0,1,3,0,3,0}){
     int value=CenterChannel.response(method,sender.decode(recvPacket()));
     ok(value==(method==0?73:method==1?0:100));
    }
    ok(host.playing&&host.count==1);
    System.out.println("PASS: six-frame post-association burst, battery + locate + status, one simulated start");
    sendPacket(81,sent++,sender.encode(new byte[]{3,0,2}));
    ok(CenterChannel.response(2,sender.decode(recvPacket()))==0&&!host.playing&&host.count==2);
    System.out.println("PASS: compact PC locate on verified UDP/KCP SDK, start and header-only stop");
    for(int i=0;i<3;i++)server.poll(profile);
    long idle=System.nanoTime();
    server.poll(profile,idle+3000000000L);
    ok(server.usingSocket()&&replies.isEmpty());
    server.poll(profile,idle+6000000000L);
    if(server.usingSocket())throw new AssertionError("PC STOP still occupies the profile socket 6s after ACK");
    ok(logicalMessage(nextReply(),c).type==4);
    // A later card refresh can reuse the peer's logical ID. It must do
    // a fresh handshake and must not replay the previous START command.
    byte[] refresh=logicalRequest(CenterChannel.SERVICE,16,c.accountFeature(),FULL);
    ok(InboundShare.routeCenter(refresh,new InboundShare[]{server},profile));
    ok(logicalMessage(nextReply()).type==5&&!host.playing&&host.count==2);
    System.out.println("PASS: retired completed PC locate, reused child ID requires a new handshake");
    return;
   }
   if(stale){
    host.allowed=true;
    sendPacket(81,sent++,sender.encode(CenterChannel.request(3,0)));
    ok(CenterChannel.response(3,sender.decode(recvPacket()))==101&&host.count==0);
    System.out.println("PASS: phone inline original socket survives duplicate mismatch, no replacement request needed");
   }
   byte[] query=CenterChannel.request(CenterChannel.POWER,0);
   if(!stale)ok(Arrays.equals(sender.decode(recvPacket()),query));
   sendPacket(81,sent++,sender.encode(query));
   ok(Arrays.equals(sender.decode(recvPacket()),new byte[]{5,1,(byte)128,73,2,0,0,0,0,0,0}));
   if(stale)System.out.println("PASS: phone inline background status and power answered before explicit reverse read");
   java.util.concurrent.CompletableFuture<byte[]> reply=profile.submit(CenterChannel.POWER);
   ok(Arrays.equals(sender.decode(recvPacket()),query));
   byte[] battery={5,1,(byte)128,69,0,0,0,0,0,0,0};
   sendPacket(81,sent++,sender.encode(battery));
   long limit=System.nanoTime()+2000000000L;
   while(!reply.isDone()&&System.nanoTime()<limit)server.poll(profile);
   ok(reply.isDone()&&Arrays.equals(reply.join(),battery)&&host.seen==69);
   for(int i=0;i<3;i++)server.poll(profile);
   server.poll(profile,System.nanoTime()+2500000000L);
   if(stale){
    // Unlike a battery-only query, STATUS reserves the eight-second
    // button-tap grace period on a phone-initiated child.
    ok(profile.hasInbound()&&server.usingSocket()&&replies.isEmpty());
    server.poll(profile,System.nanoTime()+8500000000L);
   }
   ok(!profile.hasInbound()&&!server.usingSocket()&&host.count==0&&!asked&&!saved);
   ok(logicalMessage(nextReply(),c).type==4);
   host.live=false;
   server.poll(profile);
   System.out.println("PASS: phone profile warmed, received reciprocal power, sent logical disconnect, released slot");
  }
 }
 private byte[] padReply()throws Exception{
  byte[] sdk=recvPacket();
  Frame f=parse(LyraAccountAuth.crypt(Cipher.DECRYPT_MODE,mediaKey,Arrays.copyOfRange(sdk,8,sdk.length)));
  ok(f.branch==1&&f.fields.size()==1&&Integer.valueOf(5).equals(f.types.get(0)));
  return f.fields.get(0);
 }
 private void checkKeyStop(LyraAccountAuth pc,GlobalHidSmoke.Pad keys,int scenario)throws Exception{
  byte[] reg=LyraDesktopProtocol.frame(44,bytes(6,concat(number(1,1),bytes(6,new byte[]{1,2}))));
  byte[] offer=LyraDesktopProtocol.frame(44,bytes(1,new byte[0]));
  byte[] enter=LyraDesktopProtocol.frame(44,bytes(3,concat(number(1,2),new byte[]{21,0,0,0,63})));
  send(reg);
  ok(Arrays.equals(padReply(),LyraDesktopProtocol.frame(44,bytes(7,number(1,1)))));
  send(offer);
  ok(Arrays.equals(padReply(),new byte[]{44,2,0,0,0,18,0})&&keys.requested==1);
  boolean inside=scenario==7;
  if(inside){
   send(enter);
   long limit=System.nanoTime()+2_000_000_000L;
   while(keys.entries==0&&System.nanoTime()<limit)server.poll(activeReceiver);
   ok(keys.entries==1);
  }
  keys.live=false;
  server.poll(null);
  ok(direct.closures==0);
  if(inside){
   byte[] back=padReply();
   ok(back[0]==44&&back[5]==26&&keys.releases==1);
  }
  loseOneAck=scenario==6;
  skipReceiptAck=scenario==8;
  direct.expectNoReply();
  ok(Arrays.equals(padReply(),new byte[]{44,2,0,0,0,42,0}));
  if(skipReceiptAck){
   direct.expectNoReply();
   server.poll(null,System.nanoTime()+900_000_000L);
  }
  LogicalMessage release=logicalMessage(direct.readControl(!skipReceiptAck),pc);
  ok(release.type==4&&DirectSmoke.sub(fields(release.raw),5).get(1).equals(15001L));
  if(skipReceiptAck)server.poll(null,System.nanoTime()+1_600_000_000L);
  else server.poll(null);
  server.poll(null);
  ok(!server.usingSocket()&&direct.closures==1&&keys.entries==(inside?1:0)&&keys.requested==1&&keys.keys==0);
  System.out.println("PASS: PC keyboard local stop, ShareExit before release: "+
      (inside?"pointer return":skipReceiptAck?"bounded missing ACK":"retry with pointer on PC"));
 }
 private void checkDisplay(LyraAccountAuth pc,int scenario)throws Exception{
  boolean background=scenario>=4,split=scenario==1||scenario==5||scenario==7,remoteStop=scenario!=0&&scenario!=4;
  PcDisplaySmoke screen=new PcDisplaySmoke();
  screen.join=direct;screen.local=loop;screen.peer=loop;
  class AutoPad extends GlobalHidSmoke.Pad {
   SynergyProtocol.Request ticket;
   public SynergyProtocol.Request request(){return ticket;}
   public PcProjection.Display backgroundDisplay(){return scenario==7?null:screen;}
   public boolean inputAllowed(){return scenario>=5;}
   public boolean exitRequested(){return !live;}
   public DirectUpgrade.Join direct(){return direct;}
   public boolean active(){return live&&screen.active;}
  }
  AutoPad automatic=new AutoPad();
  activeReceiver=background?new SynergyProtocol.Invitation(){
   public boolean active(){return automatic.active();}
   public void status(String text){}
   public SynergyProtocol.Gate foreground(){return automatic.ticket==null?null:automatic;}
   public void pending(SynergyProtocol.Request req){ok(automatic.ticket==null&&req.pending());automatic.ticket=req;}
  }:screen;
  migrate(pc,true,split);
  if(background)ok(automatic.ticket!=null&&!automatic.ticket.pending()&&automatic.ticket.live()&&screen.plays==0);
  if(scenario>=6){
   checkKeyStop(pc,automatic,scenario);
   ok(!automatic.ticket.live()&&screen.stops==0&&screen.plays==0);
   return;
  }
  send(PcDisplaySmoke.frame(1,bytes(1,number(2,split?1:0))));
  byte[] sdk=recvPacket();
  Frame wrapper=parse(LyraAccountAuth.crypt(Cipher.DECRYPT_MODE,mediaKey,Arrays.copyOfRange(sdk,8,sdk.length)));
  ok(wrapper.branch==1&&Integer.valueOf(5).equals(wrapper.types.get(0)));
  byte[] reply=wrapper.fields.get(0);
  ok(screen.extended==split&&screen.plays==0&&Arrays.equals(reply,PcDisplaySmoke.frame(2,
      concat(number(1,1920),number(2,1200),number(3,84),number(4,1200)))));
  send(PcDisplaySmoke.frame(3,concat(number(1,1920),number(2,1080))));
  send(PcDisplaySmoke.frame(3,number(3,7236)));
  long until=System.nanoTime()+2000000000L;
  while(screen.plays==0&&System.nanoTime()<until)server.poll(activeReceiver);
  ok(screen.plays==1&&!asked&&!saved);
  // A later layout change proves the dispatcher processed both notices
  // and retained the same live stream, not just a delayed close.
  send(concat(PcDisplaySmoke.frame(4,number(1,6)),PcDisplaySmoke.frame(4,number(1,7)),
      PcDisplaySmoke.frame(4,concat(number(1,4),number(3,1280),number(4,720)))));
  until=System.nanoTime()+2_000_000_000L;
  while(screen.changes==0&&screen.active&&System.nanoTime()<until)server.poll(activeReceiver);
  ok(screen.active&&screen.changes==1&&screen.plays==1&&screen.stops==0&&direct.closures==0);
  screen.videoOpen=scenario==2||!remoteStop;
  if(remoteStop)send(PcProjection.exit());
  else screen.active=false;
  long stopAt=System.nanoTime()+2_000_000_000L;
  while(screen.stops==0&&System.nanoTime()<stopAt)server.poll(activeReceiver);
  ok(screen.stops==1&&direct.closures==0);
  // The sink reports its own final state, including after a PC-side stop.
  // Do not let the logical release arrive first, even on a lost SDK ACK.
  if(remoteStop)send(concat(PcProjection.exit(),PcDisplaySmoke.frame(3,number(3,7236))));
  direct.expectNoReply();
  loseOneAck=split;
  skipReceiptAck=!remoteStop||scenario==3;
  byte[] last=recvPacket();
  Frame state=parse(LyraAccountAuth.crypt(Cipher.DECRYPT_MODE,mediaKey,Arrays.copyOfRange(last,8,last.length)));
  ok(state.branch==1&&state.fields.size()==1&&Integer.valueOf(5).equals(state.types.get(0)));
  ok(Arrays.equals(state.fields.get(0),new byte[]{37,4,0,0,0,34,2,8,2}));
  ok(retries==(split?1:0)&&screen.plays==1&&screen.stops==1);
  if(scenario==2){
   direct.expectNoReply(); // SDK acknowledged, RTSP still waiting for M8
   screen.videoOpen=false;
  }
  if(!remoteStop)server.poll(activeReceiver,System.nanoTime()+1_060_000_000L);
  if(scenario==3)server.close();
  LogicalMessage end=logicalMessage(direct.readControl(remoteStop),pc);
  ok(end.type==4&&DirectSmoke.sub(fields(end.raw),5).get(1).equals(15001L));
  if(remoteStop)server.poll(activeReceiver);
  else {
   server.poll(activeReceiver,System.nanoTime()+1_100_000_000L);
   ok(server.usingSocket()&&direct.closures==0);
   server.poll(activeReceiver,System.nanoTime()+1_800_000_000L);
  }
  server.poll(activeReceiver);
  ok(!server.usingSocket()&&screen.stops==1&&direct.closures==1&&replies.isEmpty());
  ok(screen.confirmed==((remoteStop&&scenario!=3)?1:0));
  if(background){
   ok(!automatic.ticket.live()&&!automatic.live&&automatic.requested==0&&automatic.entries==0);
   System.out.println("PASS: background PC projection, no HID, one release: "+(split?"extend":"mirror"));
   return;
  }
  System.out.println("PASS: PC display real KCP/SDK, one sink EXIT then release: "+new String[]{
      "local stop, both deadlines","extended, remote stop, lost ACK","mirror, remote stop","parent closed during exit"}[scenario]);
 }
 // Keep the receiving channel, logical dispatcher, radio lease pool, storage
 // directory and parent identity alive. Only the sender's sockets, child
 // credentials and per-batch test observations may change between requests.
 static void sameNames(LyraAccountAuth parent,KeyPair pc,KeyPair pad,Path sandbox)throws Exception{
  for(Batch mode:new Batch[]{Batch.GOOD,Batch.WRONG_NAME,Batch.WRONG_ID,Batch.BAD_SECOND}){
   LanInboxCheck t=new LanInboxCheck(parent,null,sandbox);
   LyraAccountAuth sender=new LyraAccountAuth(InboxCheck.id(pc,pad));
   try{
    t.sameName=true;
    t.setup(sender,true,false);
    t.multi(mode);
    ok(t.ended&&t.saved==(mode==Batch.GOOD)&&t.confirmed&&parent.ready());
    ok(t.discarded==(mode==Batch.BAD_SECOND?2:mode==Batch.WRONG_ID?1:0));
   }finally{
    sender.clear();t.server.close();t.link.close();t.udp.close();Files.delete(t.folder.toPath());
   }
  }
  System.out.println("PASS: same-name reversed streams, empty file, independent SHA-256, local alias rejected, ID and digest rollback");
 }
 private static void screenCallbacks(){
  for(int flags=0;flags<8;flags++){
   boolean awake=(flags&1)!=0,credential=(flags&2)!=0,showing=(flags&4)!=0;
   ok(ExpressInbox.ScreenWindow.unlocked(awake,credential,showing)==(flags==1));
  }
  System.out.println("PASS: 8 interactive, device lock, and swipe keyguard combinations");
  ExpressInbox.ScreenWindow<Object> w=new ExpressInbox.ScreenWindow<>();
  ExpressInbox.ScreenWindow.Visit oldVisit=w.visit(),otherVisit=w.visit();
  oldVisit.stop();
  ok(!oldVisit.live()&&otherVisit.live());
  w.revoke();
  ok(!oldVisit.live()&&!otherVisit.live()&&w.visit().live());
  Object old=new Object(),fresh=new Object();
  ExpressInbox.ScreenWindow.Epoch before=w.epoch();
  ok(w.accepts(before,null)&&w.revoke()==null);
  ok(!w.accepts(before,null)&&!w.admit(before,old,"stale"));
  ExpressInbox.ScreenWindow.Epoch first=w.epoch();
  ok(w.admit(first,old,"a")&&w.accepts(first,"a")&&!w.accepts(first,null));
  ok(w.revoke()==old&&!w.accepts(first,"a")&&w.marker()==null);
  ExpressInbox.ScreenWindow.Epoch next=w.epoch();
  ok(!w.admit(next,fresh,"b")&&!w.release(fresh)&&w.current()==old);
  ok(w.release(old)&&!w.accepts(first,"a")&&w.admit(next,fresh,"b"));
  ok(!w.release(old)&&w.release(fresh)&&w.accepts(next,"b"));
  ok(w.admit(next,old,"c")&&!w.accepts(next,"b")&&w.release(old));
  ok(w.revoke()==null&&!w.accepts(next,"c"));
  System.out.println("PASS: screen window rejects stale admission, preflight, rollback overlap and late completion");
 }
 static void repeated(LyraAccountAuth parent,KeyPair pc,KeyPair pad,Path sandbox)throws Exception{
  screenCallbacks();
  repeated(parent,pc,pad,sandbox,Overlap.NONE);
  for(Overlap o:Overlap.values())if(o.initialJoin())repeated(parent,pc,pad,sandbox,o);
  repeated(parent,pc,pad,sandbox,Overlap.LOCKED);
  repeated(parent,pc,pad,sandbox,Overlap.LOW_SPACE);
  repeated(parent,pc,pad,sandbox,Overlap.NO_VOLUME);
  repeated(parent,pc,pad,sandbox,Overlap.FOREGROUND_EXIT);
  repeated(parent,pc,pad,sandbox,Overlap.FOREGROUND_LOCK);
  repeated(parent,pc,pad,sandbox,Overlap.NEXT);
  repeated(parent,pc,pad,sandbox,Overlap.DETACHED);
 }
 private static void repeated(LyraAccountAuth parent,KeyPair pc,KeyPair pad,Path sandbox,Overlap overlap)throws Exception{
  DirectLoop first=new DirectLoop();
  try(DatagramSocket original=first.carrier){
   LanInboxCheck t=new LanInboxCheck(parent,first,sandbox);
   try{
    for(int round=0;round<2;round++){
     t.overlap=round==0?overlap:Overlap.NONE;
     t.mobile=overlap==Overlap.JOIN_PHONE;t.tablet=overlap==Overlap.JOIN_TABLET;
     t.earlyLive=round==0&&overlap==Overlap.NONE;
     if(overlap.foreground()||overlap==Overlap.JOIN_MANUAL)t.foreground=t.screen.visit();
     t.scenario=!t.overlap.afterClose()?Finish.NORMAL:
        t.overlap==Overlap.DETACHED_CANCEL?Finish.LOST_THEN_CANCEL:Finish.LOST_DURING_COMMIT;
     if(round>0){
      t.childId=FULL+2;t.preannounced=overlap.handedOff();
      t.direct.carrier.close();t.udp.close();
      t.direct=new DirectLoop();t.direct.owner=t;
      t.udp=new DatagramSocket(0,t.loop);t.udp.setSoTimeout(8);
      t.sent=t.next=0;t.received.clear();
      t.asked=t.saved=t.confirmed=t.ended=false;
     }
     LyraAccountAuth child=new LyraAccountAuth(InboxCheck.id(pc,pad));
     try{
      t.migrate(child,true,round==1);
      if(t.overlap.initialJoin()){
       int started=overlap==Overlap.JOIN_NO_OFFER?0:1;
       ok(t.direct.joins==started&&t.direct.closures==0);
       ok(Collections.frequency(t.stages,ExpressInbox.Stage.DIRECT_WAIT_INVITE)==1);
       ok(Collections.frequency(t.stages,ExpressInbox.Stage.DIRECT_JOINING)==started);
       ok(!t.stages.contains(ExpressInbox.Stage.DIRECT_LINK_VERIFIED));
       if(overlap.earlyRetry()||overlap==Overlap.JOIN_EXPIRED||overlap==Overlap.JOIN_LOCK||
          overlap==Overlap.JOIN_CANCEL||overlap==Overlap.JOIN_SEND_ERROR||
          overlap==Overlap.JOIN_MANUAL||overlap==Overlap.JOIN_OPT_OUT)t.nextBeforePoll(child);
       if(overlap==Overlap.JOIN_OPT_OUT)t.retryDisabled=true;
       boolean local=overlap!=Overlap.JOIN_CANCEL&&overlap!=Overlap.JOIN_LOCK;
       if(overlap==Overlap.JOIN_LOCK){t.lockAndRestore();t.server.poll(t);t.epoch=t.screen.epoch();}
       else if(overlap==Overlap.JOIN_CANCEL){
        byte[] release=concat(number(1,4),bytes(5,number(1,15001)));
        t.handle(InboxCheck.reply(1,128,t.childId,true,child.encrypt(release)));
       }else t.server.poll(t,System.nanoTime()+(overlap.timeout()?46_000_000_000L:overlap==Overlap.JOIN_EXPIRED?3_000_000_000L:0));
       ok(Collections.frequency(t.stages,ExpressInbox.Stage.DIRECT_ENDED_BEFORE_OFFER)==
          (overlap==Overlap.JOIN_CANCEL?1:0));
       boolean sent=local&&overlap!=Overlap.JOIN_SEND_ERROR;
       if(sent){
        LogicalMessage end=logicalMessage(t.nextReply(),child);
        ok(end.type==4&&DirectSmoke.sub(fields(end.raw),5).get(1).equals(15001L));
       }
       t.server.poll(t);
       ok(t.joinErrors==(local?1:0));
       ok(Collections.frequency(t.stages,ExpressInbox.Stage.DIRECT_RETIRED)==1);
       ok(Collections.frequency(t.stages,ExpressInbox.Stage.FILE_RETRY_HELLO)==(overlap.earlyRetry()?1:0));
       String prefix=t.handheld()?"MOBILE_JOIN_":"PC_JOIN_";
       ok(Collections.frequency(t.stages,ExpressInbox.Stage.valueOf(prefix+"RELEASE_SENT"))==(sent?1:0));
       ok(Collections.frequency(t.stages,ExpressInbox.Stage.PC_JOIN_RELEASE_FAILED)==(overlap==Overlap.JOIN_SEND_ERROR?1:0));
       ok(Collections.frequency(t.stages,ExpressInbox.Stage.valueOf(prefix+"TIMEOUT"))==(overlap.timeout()?1:0));
       ok(Collections.frequency(t.stages,ExpressInbox.Stage.valueOf(prefix+"FAILED"))==(local&&!overlap.timeout()?1:0));
       if(t.replies.size()!=(overlap.earlyRetry()?1:0))
        throw new AssertionError("wrong early hello count after "+overlap+": "+t.replies.size());
       ok(!t.server.usingSocket()&&!t.background.busy()&&parent.ready());
       ok(!t.asked&&!t.saved&&!t.confirmed&&t.direct.closures==started&&t.folder.list().length==0);
       continue;
      }
      if(t.overlap.storageFailure()){
       t.multi(t.overlap==Overlap.LOW_SPACE?Batch.LOW_SPACE:Batch.NO_VOLUME);
       ok(t.ended&&t.screen.current()==null&&t.replies.isEmpty()&&!t.background.busy()&&parent.ready());
       ok(t.direct.closures==1&&t.folder.list().length==0);
       t.batch=null;
       continue;
      }
      if(t.overlap.interruptedBeforeOffer()){
       t.receive(1);
       ok(!t.asked&&!t.confirmed&&t.server.usingSocket());
       if(t.overlap==Overlap.FOREGROUND_EXIT){
        t.live=false;
        t.foreground.stop();
        t.live=true;
        ok(t.screen.valid(t.epoch));
       }else t.lockAndRestore();
       if(t.foreground!=null)ok(!t.foreground.live()&&t.screen.visit().live());
       t.server.poll(t);
       if(t.server.usingSocket())throw new AssertionError("old pre-offer child survived "+t.overlap);
       t.finish();
       ok(!t.asked&&!t.saved&&!t.confirmed&&parent.ready()&&!t.background.busy());
       ok(t.direct.closures==1&&t.replies.isEmpty()&&t.folder.list().length==0);
       t.epoch=t.screen.epoch();
       continue;
      }
      t.transfer(true);
      int waitIndex=t.stages.lastIndexOf(ExpressInbox.Stage.DIRECT_WAIT_INVITE);
      int joining=t.stages.lastIndexOf(ExpressInbox.Stage.DIRECT_JOINING);
      int readyIndex=t.stages.lastIndexOf(ExpressInbox.Stage.DIRECT_LINK_VERIFIED);
      ok(waitIndex>=0&&waitIndex<joining&&joining<readyIndex&&readyIndex<t.stages.lastIndexOf(ExpressInbox.Stage.WAITING_FOR_OFFER));
      if(t.overlap.afterClose()){
       long end=System.nanoTime()+1_000_000_000L;
       do{t.server.poll(t);if(!t.overlap.handedOff()||!t.replies.isEmpty())break;Thread.sleep(2);}
       while(System.nanoTime()<end);
      }
      boolean cancelled=t.overlap==Overlap.DETACHED_CANCEL;
      ok(t.saved!=cancelled&&t.ended&&t.confirmed&&t.asked&&t.discarded==(cancelled?1:0));
      t.discarded=0;
      ok(t.unconfirmed==(t.overlap==Overlap.REVOKED||t.overlap.afterClose()&&!cancelled));
      if(t.replies.size()!=(t.overlap.handedOff()?1:0))
       throw new AssertionError("wrong next hello count after "+t.overlap+": "+t.replies.size());
      ok(parent.ready()&&!t.server.usingSocket()&&!t.background.busy());
      ok(t.direct.joins==1&&t.direct.closures==1&&t.folder.list().length==0);
      for(ExpressInbox.Stage stage:new ExpressInbox.Stage[]{ExpressInbox.Stage.VERIFIED,
          ExpressInbox.Stage.ACCEPTED,ExpressInbox.Stage.DOWNLOAD_PUBLISHED})
       ok(Collections.frequency(t.stages,stage)==round+1-
          (stage==ExpressInbox.Stage.DOWNLOAD_PUBLISHED&&(overlap==Overlap.DETACHED_CANCEL||overlap.initialJoin()||overlap.interruptedBeforeOffer()||overlap.storageFailure())?1:0));
     }finally{child.clear();}
    }
   }finally{
    t.server.close();t.link.close();t.udp.close();t.direct.carrier.close();
    Files.delete(t.folder.toPath());
   }
  }
  if(overlap.initialJoin())
   System.out.println("PASS: "+overlap+", scoped teardown then 88-byte SHA-256 retry on same parent");
  else if(overlap==Overlap.LOCKED)
   System.out.println("PASS: screen window closed before offer, new verified 88-byte transfer on same parent");
  else if(overlap.foreground())
   System.out.println("PASS: screen window "+overlap+" before offer, old child gone, fresh 88-byte readback");
  else if(overlap.storageFailure())
   System.out.println("PASS: refusal "+overlap+", release transfer ticket and direct, 88-byte SHA-256 retry on same parent");
  else if(overlap==Overlap.DETACHED_CANCEL)
   System.out.println("PASS: cancelled detached write, no handoff, fresh 88-byte transfer");
  else System.out.println("PASS: one parent + dispatcher, two 88-byte loopback transfers, two SHA-256 readbacks, receipt handoff "+overlap);
 }
 static void displayInterop(LyraAccountAuth parent,KeyPair pc,KeyPair pad,Path sandbox)throws Exception{
  for(int scenario=0;scenario<9;scenario++){
   DirectLoop wire=new DirectLoop();
   LanInboxCheck display=new LanInboxCheck(parent,wire,sandbox);
   LyraAccountAuth computer=new LyraAccountAuth(InboxCheck.id(pc,pad));
   try{display.checkDisplay(computer,scenario);}
   finally{
    computer.clear();display.server.close();display.link.close();display.udp.close();
    wire.carrier.close();Files.delete(display.folder.toPath());
   }
  }
 }
 private static void profileCases(LyraAccountAuth parent,KeyPair pc,KeyPair pad,Path sandbox,ProfileCase... cases)throws Exception{
  for(ProfileCase scenario:cases){
   LanInboxCheck center=new LanInboxCheck(parent,null,sandbox);
   LyraAccountAuth peer=new LyraAccountAuth(InboxCheck.id(pc,pad));
   try{center.centerSdk(peer,scenario);}
   finally{
    peer.clear();center.server.close();center.link.close();center.udp.close();Files.delete(center.folder.toPath());
   }
  }
  LanInboxCheck mac=new LanInboxCheck(parent);
  LyraAccountAuth macAuth=new LyraAccountAuth(InboxCheck.id(pc,pad));
  try{
   String macService="com.xiaomi.hyperConnect:miLyraShareTransfer";
   mac.handle(logicalRequest(macService,16,macAuth.accountFeature(),FULL));
   ok(logicalMessage(mac.nextReply()).type==5);
   mac.handle(authFrame(macAuth.start(),128,FULL));
   macAuth.accept(logicalMessage(mac.nextReply()).authData);
   mac.handle(authFrame(macAuth.nextHandshake(),128,FULL));
   macAuth.accept(logicalMessage(mac.nextReply()).authData);
   ok(macAuth.ready());
   new SecureRandom().nextBytes(mac.mediaKey);
   byte[] spki=bytes(5,new byte[91]);
   byte[] inlineRaw=concat(number(1,469),number(2,1),number(3,FULL),bytes(4,mac.mediaKey),spki);
   byte[] user=concat(number(1,2),text(2,"com.xiaomi.hyperConnect"),bytes(10,inlineRaw));
   mac.handle(encryptedRequest(macAuth,128,user,macService,FULL));
   mac.accepted(macAuth);
   byte[] firstReply=receivedPayload(mac.nextReply(),macAuth);
   mac.handle(responseAck(macAuth,128,FULL));
   byte[] compactRetry=channelFrame(2,concat(number(1,469),bytes(4,mac.mediaKey),spki));
   mac.handle(sdkReply(macAuth,128,compactRetry));
   ok(Arrays.equals(firstReply,receivedPayload(mac.nextReply(),macAuth))&&mac.replies.isEmpty());
   byte[] badKey=mac.mediaKey.clone();badKey[0]^=1;
   byte[] conflict=channelFrame(2,concat(number(1,469),bytes(4,badKey),spki));
   mac.handle(sdkReply(macAuth,128,conflict));
   ok(mac.replies.isEmpty()&&mac.server.usingSocket());
   mac.handle(sdkReply(macAuth,128,conflict));
   ok(!mac.server.usingSocket());
   System.out.println("PASS: macOS hyperConnect LAN inline SPKI extension, post-ACK compact port resend and conflict drop");
  }finally{
   macAuth.clear();mac.server.close();mac.link.close();mac.udp.close();Files.delete(mac.folder.toPath());
  }
  ok(parent.ready());
 }
 static void phoneProfiles(LyraAccountAuth parent,KeyPair pc,KeyPair pad,Path sandbox)throws Exception{
  profileCases(parent,pc,pad,sandbox,ProfileCase.LATE,ProfileCase.DUPLICATE,ProfileCase.TIMEOUT,ProfileCase.REVOKED);
  System.out.println("PASS: phone inline exact ACK retry once, reciprocal battery and socket cleanup");
 }
 static void run(LyraAccountAuth parent,KeyPair pc,KeyPair pad)throws Exception{
  screenCallbacks();
  largeInterop(parent,pc,pad,null);
  for(Overlap o:Overlap.values())repeated(parent,pc,pad,null,o);
  sameNames(parent,pc,pad,null);
  displayInterop(parent,pc,pad,null);
  System.out.println("PASS: PC QuickConnect single answer, repeated port ignored, clear input discarded, split identity still confirmed");
  phoneProfiles(parent,pc,pad,null);
  profileCases(parent,pc,pad,null,ProfileCase.PC,ProfileCase.TABLET);
  System.out.println("PASS: authenticated profile QuickConnect with extension on UDP/KCP, reciprocal battery, socket revoked");
  try(SdkFileLane sdk=new SdkFileLane()){
   for(int i=0;i<3;i++){
    byte[] body=concat(number(1,1),number(2,1),number(3,i==0?FULL+1:FULL),bytes(4,new byte[i==1?16:32]));
    try{sdk.acceptRequest(channelFrame(2,body),FULL,i==2?22:4096);throw new AssertionError("unsafe port request");}
    catch(IOException expected){}
   }
  }
  checkInline();
  DirectUpgrade.Background slot=new DirectUpgrade.Background();
  ok(slot.reserve(()->false,()->{throw new AssertionError("revoked");})==null&&!slot.busy());
  DirectUpgrade.Join first=slot.reserve(()->true,()->{throw new AssertionError("no offer");});
  ok(first!=null&&slot.busy()&&slot.reserve(()->true,()->null)==null);
  slot.cancel();
  ok(!slot.busy()&&first.failure()!=null);
  DirectUpgrade.Join second=slot.reserve(()->true,()->{throw new AssertionError("no offer");});
  first.close();ok(slot.busy());second.close();ok(!slot.busy());
  CommitWindowCheck.run();
  for(int variant=0;variant<13;variant++){
   DirectLoop path=new DirectLoop();
   try(DatagramSocket carrier=path.carrier){
    LanInboxCheck test=new LanInboxCheck(parent,path);
    test.mobile=variant==1||variant==10;
    test.tablet=variant>=8&&!test.mobile;
    if(variant>=10)test.breakAt=BreakAt.values()[variant-10];
    if(test.tablet)ok(InboundShare.supports(test,SERVICE)&&
       !InboundShare.supports(test,"pcmanager:miLyraShareTransfer")&&
       !InboundShare.supports(test,"com.xiaomi.hyperConnect:miLyraShareTransfer")&&
       !InboundShare.supports(test,SynergyProtocol.SERVICE));
    else if(!test.mobile)ok(InboundShare.supports(test,"com.xiaomi.hyperConnect:miLyraShareTransfer"));
    test.scenario=variant<2||variant==6||test.tablet||test.breakAt!=null?Finish.NORMAL:
        variant==7?Finish.LOST_THEN_CANCEL:Finish.values()[variant-1];
    LyraAccountAuth c=new LyraAccountAuth(InboxCheck.id(pc,pad));
    try{
     if(variant==6||variant==10||variant==11)test.big=new BigBatch();
     test.migrate(c,variant!=0,variant>=2&&variant!=8);
     if(test.big!=null)test.largeTransfer();
     else if(test.breakAt==BreakAt.UNCERTAIN_PUBLISH){test.multi(Batch.GOOD);ok(test.discarded==2);}
     else test.transfer(true);
     if(test.handheld())ok(test.stages.contains(ExpressInbox.Stage.MOBILE_DIRECT_REQUEST)&&
         test.stages.contains(ExpressInbox.Stage.DOWNLOAD_PUBLISHED)==(test.breakAt==null));
     ok(test.replies.isEmpty()&&test.saved==(!test.cancelSave()&&test.breakAt==null)&&test.ended&&parent.ready());
     long now=System.nanoTime()/1_000_000L;
     ok(test.server.idleExpired(now,now-65_000));
     ok(path.joins==1&&path.closures==1&&!test.server.usingSocket()&&!test.background.busy());
    }finally{
     c.clear();test.server.close();test.link.close();test.udp.close();Files.delete(test.folder.toPath());
    }
   }
  }
  System.out.println("PASS: synthetic phone TCP EOF and tablet sender cancel after 4 MiB, rollback three rows, release direct, parent alive; uncertain batch publication no success");
  System.out.println("PASS: simulated group + real secondary UDP/KCP, dual channels, inline/retry and separate port, TCP 88 bytes SHA-256, ACK and release");
  System.out.println("PASS: no early receipt, paused commit, actual transport teardown during commit, lost receipt ACK, user cancel, one terminal callback");
  System.out.println("PASS: silent parent, detached commit, guarded readback, stalled verification expiry, cancellation after radio teardown");
  System.out.println("PASS: simulated direct group, real loopback KCP + TCP 128 MiB + 88 B + 137 B + empty, reordered, four SHA-256 readbacks, identical receipt retry and teardown");
  ExpressInbox.Control chunks=new ExpressInbox.Control();
  ok(chunks.accept(parse(choice(2,integer(0,6),node(5,1,new byte[]{8}),node(1,2,new byte[]{1}))))==null);
  try{chunks.accept(parse(business(7,new byte[]{1})));throw new AssertionError("mixed serial");}catch(IOException expected){}
  System.out.println("PASS: synthetic tablet GO, inline and separate port, no PC or input service, verified publication + release");
  for(int mode=-4;mode<3+Batch.values().length;mode++){
   LanInboxCheck test=new LanInboxCheck(parent);
   test.mobile=mode==0;
   test.tablet=mode==-2;
   if(test.mobile)ok(InboundShare.supports(test,SERVICE)&&
       !InboundShare.supports(test,"pcmanager:miLyraShareTransfer")&&
       !InboundShare.supports(test,SynergyProtocol.SERVICE));
   LyraAccountAuth c=new LyraAccountAuth(InboxCheck.id(pc,pad));
   try{
    if(mode==0){
     LyraAccountAuth abandoned=new LyraAccountAuth(InboxCheck.id(pc,pad));
     test.authenticate(abandoned);
     test.server.poll(test);
     ok(test.missed==0);
     test.server.poll(test,System.nanoTime()+11000000000L);
     test.server.poll(test,System.nanoTime()+12000000000L);
     ok(test.missed==1&&!test.asked);
     ok(test.step.contains("没有继续发送")&&!test.confirmed&&!test.saved&&parent.ready());
     abandoned.clear();
    }
    if(mode<=-2){
     test.authenticate(c);
     byte[] user=bytes(10,concat(number(1,12),bytes(4,test.mediaKey)));
     test.handle(test.preferDirect(c,mode==-2?new byte[0]:user));
     test.accepted(c);
     ok(test.server.usingSocket()==(mode!=-2));
     if(test.tablet)ok(test.stages.contains(ExpressInbox.Stage.MOBILE_DIRECT_DISABLED)&&!test.background.busy());
     if(mode!=-2)test.nextReply();
     if(mode==-4){
      user[user.length-1]^=1;
      test.handle(test.preferDirect(c,user));
      ok(test.replies.isEmpty()&&test.stalled==0);
     }else{
      test.server.poll(test,System.nanoTime()+31000000000L);
      test.server.poll(test,System.nanoTime()+32000000000L);
      ok(test.stalled==(mode==-2?1:2)&&test.missed==0);
     }
     ok(!test.asked&&!test.saved&&!test.server.usingSocket()&&parent.ready());
     continue;
    }
    test.setup(c,mode>=3||mode==-1,mode==-1);
    ok(test.missed==(mode==0?1:0));
    if(mode<2)test.transfer(mode<=0);
    else if(mode>=3)test.multi(Batch.values()[mode-3]);
    else{test.live=false;test.server.poll(test);ok(!test.server.usingSocket()&&!test.confirmed);}
    if(test.mobile)ok(test.stages.contains(ExpressInbox.Stage.MOBILE_LAN_REQUEST)&&
        test.stages.contains(ExpressInbox.Stage.DOWNLOAD_PUBLISHED));
   }finally{
    c.clear();test.server.close();test.link.close();test.udp.close();Files.delete(test.folder.toPath());
   }
  }
  System.out.println("PASS: encrypted inline SDK port, no separate ACK, idempotent response, conflicting fields rejected");
  System.out.println("PASS: phone-only service binding, LAN and simulated direct group through verified publication");
  System.out.println("PASS: medium=32 preference on existing LAN, no upgrade, duplicate logical request, key replacement rejected, stage-specific timeout, SHA-256 commit");
  System.out.println("PASS: MiExpress immutable batch, early/late TCP, reversed streams, empty file, hash failure, reject, storage refusal, cancel, rename, reused ID, wrong job, cleanup");
  System.out.println("PASS: authenticated incoming SDK/KCP + TCP loopback, abandoned request recovery, bad association, split offer, 88-byte SHA-256 commit, hash mismatch, foreground withdrawal");
 }
}
