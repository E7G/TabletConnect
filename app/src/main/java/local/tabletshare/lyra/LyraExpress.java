// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.function.Consumer;
import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import local.tabletshare.FileTransfer;

/** Express messages carried by an authenticated Continuity channel. */
final class LyraExpress implements AutoCloseable {
 private final List<Socket> sockets=new ArrayList<>();
 private volatile boolean closed;
 private final Consumer<String> log;
 private byte[] key;
 LyraExpress(Consumer<String> log){this.log=log;}
 static byte[] node(int type,int tag,byte[] body){return ByteBuffer.allocate(8+body.length).putInt(type<<16|tag).putInt(body.length).put(body).array();}
 static byte[] integer(int tag,int value){return node(3,tag,ByteBuffer.allocate(4).putInt(value).array());}
 static byte[] choice(int branch,byte[]... children){return node(0x101,65535,LyraProtocol.concat(ByteBuffer.allocate(2).putShort((short)branch).array(),node(0x100,branch,LyraProtocol.concat(children))));}
 // MiExpress startup descriptor: Base64 of a single-link choice followed by a NUL.
 static byte[] profile(byte[] identity){
  byte[] raw=choice(1,node(5,0,new byte[0]),node(1,1,new byte[]{0}));
  return LyraProtocol.concat(identity,LyraProtocol.text(4,Base64.getEncoder().encodeToString(raw)+"\0"),LyraProtocol.number(6,1));
 }
 static byte[] business(int id,byte[] data){return choice(2,integer(0,id),node(5,1,data),node(1,2,new byte[]{0}));}
 // A batch is one authenticated request even if its protobuf is larger
 // than the 60,000 byte SDK event limit. Keep a single serial and ACK.
 static List<byte[]> invitation(List<FileTransfer.Source> files,String name,String task,
      String app,boolean verified,boolean pc)throws IOException{
  if(files.isEmpty()||files.size()>256)throw new IOException("文件数量无效");
  ByteArrayOutputStream infos=new ByteArrayOutputStream();
  for(int i=0;i<files.size();i++){
   FileTransfer.Source source=files.get(i);
   byte[] info=LyraProtocol.concat(LyraProtocol.text(1,source.name),LyraProtocol.number(2,source.size),
       LyraProtocol.text(3,Integer.toString(i+1)),LyraProtocol.text(5,source.mimeType));
   infos.write(LyraProtocol.bytes(5,info));
   if(infos.size()>110000)throw new IOException("文件清单过长，请分批发送");
  }
  byte[] request=LyraProtocol.concat(LyraProtocol.number(1,1),LyraProtocol.text(2,name),
      LyraProtocol.text(3,task),infos.toByteArray(),LyraProtocol.text(7,"android.intent.action.SEND"),LyraProtocol.text(10,app));
  byte[] data=LyraProtocol.concat(LyraProtocol.number(1,1),LyraProtocol.bytes(2,request),
      verified?LyraProtocol.number(3,1):new byte[0]);
  if(data.length<=59000)return Collections.singletonList(business(1,data));
  // At most two events fit comfortably in the current KCP window.
  if(!verified||data.length>110000)throw new IOException("文件清单过长，请分批发送");
  return Arrays.asList(choice(2,integer(0,1),node(5,1,Arrays.copyOf(data,59000)),node(1,2,new byte[]{1})),
      business(1,Arrays.copyOfRange(data,59000,data.length)));
 }
 static boolean completesBusiness(byte[] event)throws IOException{
  Frame frame=parse(event);
  return frame.branch==2&&Arrays.equals(frame.fields.get(2),new byte[]{0});
 }
 static byte[] longInteger(int tag,long value){return node(4,tag,ByteBuffer.allocate(8).putLong(value).array());}
 static byte[] string(int tag,String value){return node(5,tag,value.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
 static byte[] stream(int id,FileTransfer.Source file){return stream(0,id,file);}
 static byte[] stream(int serial,int id,FileTransfer.Source file){return choice(3,integer(0,serial),integer(1,id),longInteger(2,file.size),string(3,""),string(4,file.name),string(5,Integer.toString(id)));}
 static byte[] streamlet(int id,long offset,int size){return choice(256,string(0,""),integer(1,id),longInteger(2,offset),integer(3,size));}
 // The TCP transport wants length || IV || tag || ciphertext. JCA returns
 // ciphertext || tag. Move only the tag, not the 256 KiB payload.
 private static final class Writer implements AutoCloseable {
  static final int BLOCK=256*1024, HEADER=10, IV=12, TAG=16, START=HEADER+IV+TAG;
  private final byte[] plain=new byte[BLOCK+128];
  private final byte[] packet=new byte[START+plain.length+TAG];
  private final ByteBuffer header=ByteBuffer.wrap(packet);
  private final SecureRandom random=new SecureRandom();
  private final byte[] nonce=new byte[IV];
  private final SecretKeySpec secret;
  private final Cipher aes;
  Writer(byte[] key)throws Exception{
   secret=new SecretKeySpec(key,"AES");
   aes=Cipher.getInstance("AES/GCM/NoPadding");
  }
  int read(InputStream input)throws IOException{
   int size=input.read(plain,0,BLOCK);
   if(size==0)throw new IOException("文件读取停滞");
   return size<0?0:size;
  }
  int encode(int id,long offset,int size)throws Exception{
   byte[] meta=streamlet(id,offset,size);
   if(meta.length+2>plain.length-size)throw new IOException("文件流元数据过长");
   System.arraycopy(meta,0,plain,size,meta.length);
   plain[size+meta.length]=(byte)(meta.length>>>8);
   plain[size+meta.length+1]=(byte)meta.length;
   int n=size+meta.length+2;
   random.nextBytes(nonce);
   aes.init(Cipher.ENCRYPT_MODE,secret,new GCMParameterSpec(128,nonce));
   int written=aes.doFinal(plain,0,n,packet,START);
   if(written!=n+TAG)throw new IOException("文件块编码长度异常");
   header.putInt(6,IV+written);
   System.arraycopy(nonce,0,packet,HEADER,IV);
   System.arraycopy(packet,START+n,packet,HEADER+IV,TAG);
   return START+n;
  }
  public void close(){Arrays.fill(plain,(byte)0);Arrays.fill(packet,(byte)0);}
 }
 TransferProof sendFile(int id,FileTransfer.Source file,java.util.function.LongConsumer progress) throws Exception {
  return sendFile(id,file,progress,false);
 }
 private int nextLane;
 TransferProof sendFile(int id,FileTransfer.Source file,java.util.function.LongConsumer progress,boolean parallel) throws Exception {
  return sendFile(id,file,progress,parallel,()->true);
 }
 TransferProof sendFile(int id,FileTransfer.Source file,java.util.function.LongConsumer progress,boolean parallel,
               java.util.function.BooleanSupplier permitted) throws Exception {
  checkLive(permitted);
  Socket[] lanes;
  synchronized(sockets){if(closed||sockets.isEmpty())throw new IOException("文件连接已关闭");lanes=sockets.toArray(new Socket[0]);}
  TransferProof.Counter counter=new TransferProof.Counter(file.size);
  long offset=0;
  try(InputStream input=file.openStream();Writer writer=new Writer(key)){
   if(input==null)throw new IOException("无法打开文件");
   while(true){
    checkLive(permitted);
    int size=writer.read(input);
    if(size>file.size-offset||size==0&&offset!=file.size)throw new IOException("文件大小已改变");
    int length=writer.encode(id,offset,size);
    checkLive(permitted);
    OutputStream out=lanes[parallel?nextLane:0].getOutputStream();
    if(parallel)nextLane=(nextLane+1)%lanes.length;
    out.write(writer.packet,0,length);out.flush();
    checkLive(permitted);
    counter.update(writer.plain,size);
    offset+=size;progress.accept(offset);if(size==0)break;
   }
  }
  log.accept("文件正文已写入连接："+offset+" 字节，等待对端确认");
  return counter.finish(file.name);
 }
 private void checkLive(java.util.function.BooleanSupplier permitted)throws IOException{
  if(closed || Thread.currentThread().isInterrupted() || !permitted.getAsBoolean())
   throw new InterruptedIOException("传输已停止");
 }
 // The PC may return just a protobuf tag. Only the exact two-byte
 // form is valid without a body, and only on the single-use authenticated
 // channel where the matching request has been sent. Never infer a tag.
 static final class Declined extends IOException {
  Declined(){super("对端未接受文件邀请");}
 }
 static final class PcReplies {
  static final int OTHER=-1, MORE=0;
  private final ExpressInbox.Control control=new ExpressInbox.Control();
  private int pending=0;
  private boolean accepted=false,done=false;
  void sent(int request)throws IOException{
   if(pending!=0 || done || request!=(accepted?7:1))throw new IOException("文件请求顺序异常");
   pending=request+1;
  }
  // RTM delivers a complete Express event, not necessarily a complete
  // protobuf. A first segment can itself look like a compact success.
  int accept(Frame event)throws IOException {
   if(event.branch==2 && pending==0)throw new IOException("没有匹配的电脑请求");
   Frame complete=control.accept(event);
   if(complete==null)return MORE;
   if(complete.branch!=2)return OTHER;
   byte[] data=complete.fields.get(1);
   if(data.length<2)throw new IOException("电脑回应不完整");
   try {
    Map<Integer,Object> env=LyraProtocol.fields(data);
    if(!Long.valueOf(pending).equals(env.get(1)))throw new IOException("电脑取消、拒绝或回应不匹配");
    if(!(data.length==2 && data[0]==8 && data[1]==pending)){
     if(!(env.get(2) instanceof byte[]))throw new IOException("电脑回执缺少请求体");
     Map<Integer,Object> body=LyraProtocol.fields((byte[])env.get(2));
     requireRequestId(body,pending==2?1:2);
     if(pending==2){
      Object reason=body.getOrDefault(3,0L);
      if(!(reason instanceof Long))throw new IOException("文件邀请回应格式错误");
      if((Long)reason!=0)throw new Declined();
     }
    }
    int kind=pending;pending=0;
    if(kind==2)accepted=true;else done=true;
    return kind;
   }catch(IllegalArgumentException e){throw new IOException("电脑回应格式不正确",e);}
  }
 }
 static void requireRequestId(Map<Integer,Object> body,int expected) throws IOException {if(!Long.valueOf(expected).equals(body.get(1)))throw new IOException("文件回应的请求编号不匹配");}
 static final class Frame {int branch;Map<Integer,byte[]> fields;Map<Integer,Integer> types;}
 static Frame parse(byte[] data) throws IOException {
  if(data.length<18)throw new IOException("Express 消息不完整");ByteBuffer b=ByteBuffer.wrap(data);
  if(b.getInt()!=0x0101ffff||b.getInt()!=data.length-8)throw new IOException("Express 根消息无效");
  Frame f=new Frame();f.branch=b.getShort()&65535;
  if(b.getInt()!=(0x01000000|f.branch)||b.getInt()!=b.remaining())throw new IOException("Express 消息分支无效");
  f.fields=new HashMap<>();f.types=new HashMap<>();while(b.hasRemaining()){
   if(b.remaining()<8)throw new IOException("Express 字段不完整");int header=b.getInt(),tag=header&65535,n=b.getInt();f.types.put(tag,header>>>16);
   if(n<0||n>b.remaining())throw new IOException("Express 字段长度无效");byte[] v=new byte[n];b.get(v);if(f.fields.put(tag,v)!=null)throw new IOException("Express 重复字段");
  }return f;
 }
 static int intField(Frame f,int tag) throws IOException {byte[] v=f.fields.get(tag);if(v==null||v.length!=4||!Integer.valueOf(3).equals(f.types.get(tag)))throw new IOException("Express 缺少整数参数 "+tag);return ByteBuffer.wrap(v).getInt();}
 void connect(InetAddress host,Frame handshake) throws Exception {
  int port=intField(handshake,3);byte[] count=handshake.fields.get(5);key=handshake.fields.get(4);
  if(handshake.branch!=1||!Integer.valueOf(5).equals(handshake.types.get(4))||!Integer.valueOf(1).equals(handshake.types.get(5))||port<1||port>65535||count==null||count.length!=1||(count[0]&255)<1||(count[0]&255)>8||key==null||key.length!=16)throw new IOException("Express 数据端口参数无效");
  for(int i=0;i<(count[0]&255);i++){
   Socket s=new Socket();synchronized(sockets){if(closed){s.close();throw new InterruptedIOException("传输已停止");}sockets.add(s);}
   s.connect(new InetSocketAddress(host,port),5000);s.setSoTimeout(15000);s.setTcpNoDelay(true);
  }
  log.accept("Express 文件层已连接："+(count[0]&255)+" 条数据连接，端口 "+port);
 }
 @Override public void close(){closed=true;synchronized(sockets){for(Socket s:sockets)try{s.close();}catch(IOException ignored){}sockets.clear();}}
}
