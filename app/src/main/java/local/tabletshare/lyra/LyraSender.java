// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;
import local.tabletshare.FileTransfer;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.concurrent.FutureTask;


/** Experimental LAN sender. Success is never reported before a file task completes. */
public final class LyraSender implements AutoCloseable {
 private static final int CONV=0x12345678;
 private volatile boolean closed;private volatile DatagramSocket socket;
 private final Consumer<String> status;private final String localPackage, localName;private final byte[] channelUserInfo;
 private int sendNext,receiveNext;private boolean synced,authWait;
 private LyraAuth auth;private int remoteNetId;
 private volatile LyraChannel computer;
 private volatile String pcStep="验证电脑";
 public String computerStep(){return pcStep;}
 public enum Delivery { SENDING, DECLINED, AWAITING_RECEIPT, CONFIRMED }
 private volatile Delivery delivery=Delivery.SENDING;
 public Delivery delivery(){return delivery;}
 private volatile LyraExpress express;private volatile Exception dataError;private Thread dataThread;
 private final java.util.concurrent.ConcurrentLinkedQueue<byte[]> outgoing=new java.util.concurrent.ConcurrentLinkedQueue<>();
 private InetAddress peerAddress;private List<byte[]> fileInvitation;
 private int peerChannel;
 private List<FileTransfer.Source> sourceFiles;private int fileIndex,businessSequence=1;private String taskId;
 private boolean invitationAccepted,streamStarted,completionRequested,completed;private volatile long fileBytesSent;
 private volatile FutureTask<TransferProof> writer;
 private long fileStart;
 // The peer can see EOF before the Android document provider finishes close().
 // Keep handling control traffic and revocation while the local proof settles.
 private boolean receiptPending;
 private long receiptDeadline;
 private final List<TransferProof> proofs=new ArrayList<>();
 public List<TransferProof> proofs()throws IOException{
  if(!completed)throw new IOException("没有收到完整回执");
  TransferProof.requireBatch(proofs,sourceFiles.size(),totalBytes);
  return Collections.unmodifiableList(new ArrayList<>(proofs));
 }
 private volatile long totalBytes,lastProgressAt;private volatile FileTransfer.Progress progress=(n,total)->{};
 public void progress(FileTransfer.Progress listener){progress=listener==null?(n,total)->{}:listener;}
 private volatile java.util.function.IntConsumer streamConfirmed=n->{};
 public void onStreamConfirmed(java.util.function.IntConsumer listener){
  streamConfirmed=Objects.requireNonNull(listener);
 }
 private String phase="连接设备";
 private final TreeMap<Integer,byte[]> incoming=new TreeMap<>();
 private final LinkedHashMap<Integer,Pending> pending=new LinkedHashMap<>();
 private final ByteArrayOutputStream fragments=new ByteArrayOutputStream(),frames=new ByteArrayOutputStream();

 private static final class Pending {byte[] data;long last;int attempts;Pending(byte[] data){this.data=data;}}
 public interface Identity extends LyraAccountAuth.Identity {String discoveryId();}
 LyraSender(String pkg,String name,String signer,Consumer<String> status){
  localPackage=pkg;localName=name;this.status=status;
  channelUserInfo=LyraProtocol.channelUserInfo(pkg,signer);
 }
 private static long now(){return System.nanoTime()/1_000_000L;}
 private java.util.function.BooleanSupplier permitted=()->true;
 public void requireSession(java.util.function.BooleanSupplier live){permitted=Objects.requireNonNull(live);}
 private void check() throws IOException {if(closed||!permitted.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("已停止局域网发送");}
 private synchronized void note(String text){status.accept("局域网："+text);}
 public void send(LanDiscovery.Target target,List<FileTransfer.Source> sources) throws Exception {
  if(target.type!=1)throw new IOException("电脑需要已验证的同账号会话");
  sendInternal(target,sources,null);
 }
 public void sendVerified(LanDiscovery.Target target,List<FileTransfer.Source> sources,Identity identity)throws Exception{
  if(target.type==4 || target.type==14 || target.type==21){sendComputer(target,sources,identity);return;}
  if(target.type!=1 && target.type!=2)throw new IOException("不支持的设备");
  sendInternal(target,sources,Objects.requireNonNull(identity));
 }
 public void sendComputer(LanDiscovery.Target target,List<FileTransfer.Source> sources,Identity identity)throws Exception{
  if(target.type!=4 && target.type!=14 && target.type!=21)throw new IOException("电脑类型错误");
  sendInternal(target,sources,Objects.requireNonNull(identity));
 }
 private void sendInternal(LanDiscovery.Target target,List<FileTransfer.Source> sources,Identity identity)throws Exception{
  if(sources.isEmpty()||sources.size()>256)throw new IOException("请选择 1 至 256 个文件");
  String task=Long.toString(System.currentTimeMillis());
   try {
    long total=0;
    for(FileTransfer.Source source:sources){
     check();if(source.size<0)throw new IOException("无法取得文件大小："+source.name);
     total=Math.addExact(total,source.size);if(total>16L*1024*1024*1024)throw new IOException("文件总量超过 16 GB");
    }
    totalBytes=total;note("待发送 "+sources.size()+" 个文件，共 "+total+" 字节；正在连接 "+target.name);
    peerAddress=target.address;
    sourceFiles=new ArrayList<>(sources);taskId=task;
    boolean pc=target.type==4||target.type==14||target.type==21;
    pcStep="准备文件清单";
    fileInvitation=LyraExpress.invitation(sourceFiles,identity==null?"互联服务":localName,task,
       localPackage,identity!=null,pc);
    pcStep="验证设备";
    if(identity!=null){runComputer(target,identity);return;}
    DatagramSocket active=new DatagramSocket();socket=active;check();active.connect(target.address,target.port);active.setSoTimeout(80);
    note("建立 Lyra 连接，端口 "+target.port+"，本地端口 "+active.getLocalPort());
    sendFrame(LyraProtocol.request(UUID.randomUUID().toString().substring(0,8).toUpperCase(Locale.ROOT),localName));long deadline=now()+90000,lastBytes=0;int lastFile=0;
    while(now()<deadline){
     check();if(dataError!=null)throw dataError;finishStream();long time=now();
     if(fileBytesSent!=lastBytes||fileIndex!=lastFile){lastBytes=fileBytesSent;lastFile=fileIndex;deadline=time+90000;}
     byte[] next;while((next=outgoing.poll())!=null)sendFrame(LyraProtocol.userPayload(auth,remoteNetId,LyraProtocol.proxyData(peerChannel,next)));
     for(Map.Entry<Integer,Pending> entry:pending.entrySet()){
      Pending packet=entry.getValue();if(time-packet.last>=350){if(packet.attempts>=12)throw new IOException("连接报文未获确认，文件尚未发送");transmit(packet);}
     }
     byte[] bytes=new byte[65507];DatagramPacket packet=new DatagramPacket(bytes,bytes.length);
     try{active.receive(packet);}catch(SocketTimeoutException e){continue;}
     input(bytes,packet.getLength());
     if(completed){proofs();delivery=Delivery.CONFIRMED;note("手机已确认全部文件接收完成，共 "+fileBytesSent+" 字节");return;}
    }
    throw new IOException("等待超时："+phase+"；已发送正文 "+fileBytesSent+" 字节，尚未收到完整接收确认");
   } finally { close(); }
 }
 private static String hex(byte[] bytes){StringBuilder out=new StringBuilder(bytes.length*2);for(byte b:bytes)out.append(String.format(Locale.ROOT,"%02x",b&255));return out.toString();}
 private void sendFrame(byte[] payload) throws IOException {
  int count=LyraProtocol.segmentCount(payload.length,pending.size());
  for(int i=0;i<count;i++){
   Pending packet=new Pending(LyraProtocol.segment(payload,i,sendNext,receiveNext));
   pending.put(sendNext++,packet);transmit(packet);
  }
 }
 private void transmit(Pending packet) throws IOException {check();ByteBuffer.wrap(packet.data).order(ByteOrder.LITTLE_ENDIAN).putInt(8,(int)now()).putInt(16,receiveNext);socket.send(new DatagramPacket(packet.data,packet.data.length));packet.last=now();packet.attempts++;}
 private void input(byte[] bytes,int length) throws IOException {
  ByteBuffer b=ByteBuffer.wrap(bytes,0,length).order(ByteOrder.LITTLE_ENDIAN);
  while(b.remaining()>=24){
   int conv=b.getInt(),cmd=b.get()&255,fragment=b.get()&255;b.getShort();int timestamp=b.getInt(),sequence=b.getInt(),una=b.getInt();long len=b.getInt()&0xffffffffL;
   if(conv!=CONV||len>b.remaining())throw new IOException("无效 KCP 报文长度或会话号");
   for(Iterator<Integer> it=pending.keySet().iterator();it.hasNext();)if(it.next()<una)it.remove();
   byte[] data=new byte[(int)len];b.get(data);
   if(cmd==82){pending.remove(sequence);continue;}
   if(cmd!=81)continue;
   if(sequence>=receiveNext){if(sequence-receiveNext>128)throw new IOException("接收窗口越界");if(!incoming.containsKey(sequence)){
    byte[] stored=new byte[data.length+1];stored[0]=(byte)fragment;System.arraycopy(data,0,stored,1,data.length);incoming.put(sequence,stored);
   }}
   while(incoming.containsKey(receiveNext)){
    byte[] dataPart=incoming.remove(receiveNext++);if(fragments.size()+dataPart.length-1>65536)throw new IOException("控制消息超出限制");fragments.write(dataPart,1,dataPart.length-1);
    if(dataPart[0]==0){byte[] complete=fragments.toByteArray();fragments.reset();consumeFrames(complete);}
   }
   byte[] ack=ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).putInt(CONV).put((byte)82).put((byte)0).putShort((short)128).putInt(timestamp).putInt(sequence).putInt(receiveNext).putInt(0).array();
   check();socket.send(new DatagramPacket(ack,ack.length));
  }
  if(b.hasRemaining())throw new IOException("截断的 KCP 控制包");
 }
 private void consumeFrames(byte[] bytes) throws IOException {
  if(frames.size()+bytes.length>65536)throw new IOException("控制帧缓存超出限制");frames.write(bytes,0,bytes.length);byte[] all=frames.toByteArray();int at=0;
  while(all.length-at>=4){int size=((all[at+2]&255)<<8)|(all[at+3]&255);if(size<4||size>8192)throw new IOException("无效 Lyra 控制帧大小");if(size>all.length-at)break;handle(Arrays.copyOfRange(all,at,at+size));at+=size;}
  frames.reset();frames.write(all,at,all.length-at);
 }
 private void handle(byte[] frame) throws IOException {
  try{byte[] payload=LyraProtocol.receivedPayload(frame,auth);if(payload!=null){
   note("收到业务通道数据：类型 "+(payload.length>2?(payload[2]&255):-1)+"，"+payload.length+" 字节");
   if(payload.length>=16&&payload[2]==6&&peerChannel==0){
    Map<Integer,Object> info=LyraProtocol.fields(Arrays.copyOfRange(payload,16,payload.length));
    int error=((Long)info.getOrDefault(3,0L)).intValue();peerChannel=((Long)info.getOrDefault(2,0L)).intValue();
    if(error!=0||peerChannel<1)throw new IOException("手机数据通道创建失败："+error);
    note("数据通道已建立，等待 Express 文件层握手");
   }
   if(payload.length>=28&&payload[2]==1){
    ByteBuffer rtm=ByteBuffer.wrap(payload,20,payload.length-20);
    if((rtm.get()&255)!=0x82)throw new IOException("文件控制报文标识无效");rtm.get();
    if((rtm.getShort()&65535)!=payload.length-20||rtm.getShort()!=0||rtm.getShort()!=1)throw new IOException("暂不支持此文件控制报文分片");
    LyraExpress.Frame event=LyraExpress.parse(Arrays.copyOfRange(payload,28,payload.length));
    onExpress(event);
   }
   return;
  }}catch(java.security.GeneralSecurityException e){throw new IOException("业务通道数据解密失败",e);}
  if(LyraProtocol.isSyncResponse(frame)&&!synced){synced=true;note("手机已完成设备信息同步，正在协商文件服务");sendFrame(LyraProtocol.logicalRequest());return;}
  byte[] heartbeat=LyraProtocol.heartbeatResponse(frame);if(heartbeat!=null){sendFrame(heartbeat);return;}
  LyraProtocol.LogicalMessage message;try{message=LyraProtocol.logicalMessage(frame,auth);}catch(java.security.GeneralSecurityException e){throw new IOException("鉴权响应解密失败",e);}if(message==null)return;
  if(message.type==5){authWait=true;remoteNetId=message.localNetId;note("收到文件服务协商，正在发起正常 ECDH 鉴权");if(auth==null){auth=new LyraAuth();try{sendFrame(LyraProtocol.authFrame(auth.start(),remoteNetId));}catch(java.security.GeneralSecurityException e){throw new IOException("无法初始化鉴权密钥",e);}}}
  else if(message.type==6){note("收到原厂鉴权响应："+(message.authData==null?"无数据":auth.describe(message.authData)));if(auth!=null&&!auth.ready()&&message.authData!=null){try{auth.accept(message.authData);authWait=false;note("已完成 ECDH 密钥协商，正在发送加密文件服务请求");sendFrame(LyraProtocol.encryptedRequest(auth,remoteNetId,channelUserInfo));}catch(java.security.GeneralSecurityException e){throw new IOException("鉴权密钥协商失败："+e.getMessage(),e);}}}
  else if(message.type==2){
   note("收到文件服务连接响应");
   Map<Integer,Object> response=LyraProtocol.fields((byte[])LyraProtocol.fields(message.raw).get(3));
   int code=((Long)response.getOrDefault(1,0L)).intValue();if(code!=0)throw new IOException("手机拒绝文件服务连接（"+code+"）");
   try{sendFrame(LyraProtocol.responseAck(auth,remoteNetId));note("手机已接受文件服务，正在建立数据通道");sendFrame(LyraProtocol.userPayload(auth,remoteNetId,LyraProtocol.proxyRequest()));}catch(java.security.GeneralSecurityException e){throw new IOException("连接确认加密失败",e);}
  }
  else if(message.type==4)throw new IOException("手机关闭文件服务连接（"+message.code+"）；阶段："+phase+"，已发送正文 "+fileBytesSent+" 字节");
 }

 private final LyraExpress.PcReplies replies=new LyraExpress.PcReplies();
 private boolean probe,checked;
 public void checkComputer(LanDiscovery.Target target,Identity identity)throws Exception {
  if(target.type!=4 && target.type!=14 && target.type!=21)throw new IOException("电脑类型错误");
  probe=true;try{runComputer(target,identity);}finally{close();}
 }
 private void runComputer(LanDiscovery.Target target,Identity identity)throws Exception{
  LyraChannel.Listener listener=new LyraChannel.Listener(){
   long deadline,lastBytes;
   int lastIndex;
   public void state(String message){
    if(message.contains("握手完成"))pcStep="申请电脑互传服务";
    if(message.contains("已接受服务"))pcStep="打开电脑互传通道";
   }
   public void opened(){
    pcStep="等待 Express 握手";deadline=now()+20000;note(pcStep);
   }
   public void received(byte[] payload)throws Exception{
    check();
    LyraExpress.Frame f=LyraExpress.parse(payload);
    if(f.branch!=1 && dataThread==null)throw new IOException("文件握手未完成");
    if(probe){
     if(f.branch!=1 || LyraExpress.intField(f,3)<1 || LyraExpress.intField(f,3)>65535 || f.fields.get(4)==null || f.fields.get(4).length!=16)throw new IOException("Express 握手无效");
     checked=true;computer.close();return;
    }
    int kind;
    try{kind=replies.accept(f);}
    catch(LyraExpress.Declined declined){delivery=Delivery.DECLINED;throw declined;}
    if(kind==LyraExpress.PcReplies.MORE)return; // partial replies cannot renew the deadline
    if(kind==LyraExpress.PcReplies.OTHER)onExpress(f);
    else if(kind==2&&!invitationAccepted){
     pcStep="等待电脑接收文件流";invitationAccepted=true;requestNextFile();
    }else if(kind==8&&completionRequested&&fileIndex==sourceFiles.size()&&!streamStarted){
     completed=true;
    }else throw new IOException("电脑回执阶段无效");
    deadline=now()+90000;
    if(completed){
     if(fileIndex!=sourceFiles.size()||fileBytesSent!=totalBytes)throw new IOException("文件回执不完整");
     proofs();delivery=Delivery.CONFIRMED;computer.close();
    }
   }
   public void pollTransfer()throws Exception{
    check();
    if(dataError!=null)throw dataError;
    finishStream();
    if(fileBytesSent!=lastBytes || fileIndex!=lastIndex){
     lastBytes=fileBytesSent;lastIndex=fileIndex;deadline=now()+90000;
    }
    if(now()>deadline)throw new SocketTimeoutException("电脑互传等待超时");
    byte[] msg;while((msg=outgoing.poll())!=null){
     boolean business=LyraExpress.completesBusiness(msg);
     computer.send(msg);
     if(business)replies.sent(completionRequested?7:1);
    }
   }
  };
  String business=(target.type==1||target.type==2)?"com.miui.mishare.connectivity:miLyraShareTransfer":(target.type==14?"com.xiaomi.hyperConnect:miLyraShareTransfer":"pcmanager:miLyraShareTransfer");
  computer=new LyraChannel(business,LyraExpress.profile(channelUserInfo),listener,
    new LyraAccountAuth(identity),identity.discoveryId(),localName);
  check();
  computer.run(target.address,target.port);
  if(probe ? !checked : !completed)throw new IOException("没有收到电脑完成回执");
 }
 private void onExpress(LyraExpress.Frame event)throws IOException{
    if(event.branch==1&&dataThread==null){
     pcStep="建立文件数据连接";
     express=new LyraExpress(this::note);
     dataThread=new Thread(()->{try{express.connect(peerAddress,event);check();pcStep="等待电脑确认邀请";outgoing.addAll(fileInvitation);note("正在发送文件邀请，等待对端确认");}catch(Exception e){if(!closed){dataError=e;note("文件数据通道未建立");}}},"Lyra-Express");dataThread.start();
    }else if(event.branch==2 && express!=null && computer==null){
     byte[] message=event.fields.get(1);
     if(message!=null)handleBusiness(message);
    }
    else if(event.branch==4){
     int id=LyraExpress.intField(event,1),code=LyraExpress.intField(event,2);
     if(!invitationAccepted||id!=fileIndex+1||streamStarted||fileIndex>=sourceFiles.size())throw new IOException("文件开始回应与当前任务不匹配");
     if(code!=1&&code!=2)throw new IOException("手机不支持的文件接收模式："+code);
     pcStep="传输文件正文";streamStarted=true;phase="发送文件正文";FileTransfer.Source source=sourceFiles.get(fileIndex);long before=fileBytesSent;
     fileStart=before;
     FutureTask<TransferProof> task=new FutureTask<>(()->{
      try{
       return express.sendFile(id,source,n->{
        fileBytesSent=before+n;
        long time=now();
        if(time-lastProgressAt>=250||fileBytesSent==totalBytes){
         lastProgressAt=time;
         try{progress.onProgress(fileBytesSent,totalBytes);}catch(RuntimeException ignored){}
        }
       },code==2,()->!closed&&permitted.getAsBoolean());
      }catch(Exception e){if(!closed)dataError=e;throw e;}
     });
     writer=task;
     check();
     new Thread(task,"Lyra-File").start();
    }else if(event.branch==5){
     int id=LyraExpress.intField(event,1),code=LyraExpress.intField(event,2);
     if(!streamStarted||receiptPending||writer==null||id!=fileIndex+1||fileIndex>=sourceFiles.size())throw new IOException("文件完成回应与当前任务不匹配");
     if(code!=1)throw new IOException("对端接收文件流失败："+code);
     receiptPending=true;
     receiptDeadline=now()+15000;
     pcStep="核对文件流回执";
     finishStream();
    }
 }
 private void finishStream()throws IOException{
  if(!receiptPending)return;
  if(now()>=receiptDeadline)throw new SocketTimeoutException("等待文件提供器关闭超时");
  if(!writer.isDone())return;
  FileTransfer.Source source=sourceFiles.get(fileIndex);
  TransferProof result=TransferProof.confirm(writer,source.name,source.size,fileBytesSent-fileStart);
  check();
  if(dataError!=null)throw new IOException("文件传输中断",dataError);
  proofs.add(result);writer=null;receiptPending=false;
  try{streamConfirmed.accept(proofs.size());}catch(RuntimeException ignored){}
  note("对端已确认文件流 "+(fileIndex+1));
  fileIndex++;streamStarted=false;
  // The callback may itself revoke the grant. Never queue the next file
  // or a commit request on a retired session.
  check();requestNextFile();
 }
 private void handleBusiness(byte[] message) throws IOException {
  note("收到文件业务回应");Map<Integer,Object> envelope=LyraProtocol.fields(message);
  int tag=((Long)envelope.getOrDefault(1,0L)).intValue();Object raw=envelope.get(2);
  if(!(raw instanceof byte[]))throw new IOException("文件业务回应缺少内容");Map<Integer,Object> body=LyraProtocol.fields((byte[])raw);
  if(tag==2&&!invitationAccepted){
   LyraExpress.requireRequestId(body,1);
   long reason=(Long)body.getOrDefault(3,0L);
   if(reason!=0){delivery=Delivery.DECLINED;throw new LyraExpress.Declined();}
   pcStep="等待电脑接收文件流";invitationAccepted=true;note("手机已同意接收文件");requestNextFile();
  }else if(tag==8&&completionRequested){LyraExpress.requireRequestId(body,2);completed=true;phase="手机确认接收完成";}
  else if(tag==3||tag==5)throw new IOException("手机取消或报告传输错误");
 }
 private void requestNextFile(){
  if(fileIndex<sourceFiles.size()){phase="等待文件流开始确认";outgoing.add(LyraExpress.stream(computer!=null?++businessSequence:0,fileIndex+1,sourceFiles.get(fileIndex)));}
  else{
   pcStep="等待电脑完成回执";completionRequested=true;phase="等待任务完成确认";
   // Stream receipts alone don't mean the remote provider committed.
   // A lost final ACK, however, is not proof that publication failed.
   delivery=Delivery.AWAITING_RECEIPT;
   byte[] body=LyraProtocol.concat(LyraProtocol.number(1,2),LyraProtocol.text(2,taskId));
   outgoing.add(LyraExpress.business(++businessSequence,LyraProtocol.concat(LyraProtocol.number(1,7),LyraProtocol.bytes(2,body))));
  }
 }
 @Override public void close(){closed=true;FutureTask<TransferProof> writing=writer;if(writing!=null)writing.cancel(true);LyraChannel pc=computer;if(pc!=null)pc.close();DatagramSocket active=socket;if(active!=null)active.close();LyraExpress data=express;if(data!=null)data.close();}
}
