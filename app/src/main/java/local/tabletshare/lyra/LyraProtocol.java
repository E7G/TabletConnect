// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.Map;
import java.util.HashMap;
import java.util.Arrays;

/** Experimental sync-device-info request, based on local original protobuf serializers. */
public final class LyraProtocol {
 private static void varint(ByteArrayOutputStream out,long value){while((value&~127L)!=0){out.write(((int)value&127)|128);value>>>=7;}out.write((int)value);}
 static byte[] number(int field,long value){ByteArrayOutputStream out=new ByteArrayOutputStream();varint(out,field<<3);varint(out,value);return out.toByteArray();}
 static byte[] bytes(int field,byte[] value){ByteArrayOutputStream out=new ByteArrayOutputStream();varint(out,(field<<3)|2);varint(out,value.length);out.write(value,0,value.length);return out.toByteArray();}
 static byte[] text(int field,String value){return bytes(field,value.getBytes(StandardCharsets.UTF_8));}
 static byte[] concat(byte[]... parts){ByteArrayOutputStream out=new ByteArrayOutputStream();for(byte[] part:parts)out.write(part,0,part.length);return out.toByteArray();}
 // Shared Lyra KCP segmentation. The caller fills timestamp/UNA on each
 // transmission. Reject an oversized frame before sending any prefix.
 static int segmentCount(int length,int pending)throws java.io.IOException{
  if(length<1||length>65535)throw new java.io.IOException("局域网控制帧大小无效");
  int count=(length+1099)/1100;
  if(pending<0||pending>128-count)throw new java.io.IOException("局域网控制发送窗口已满");
  return count;
 }
 static byte[] segment(byte[] frame,int index,int sequence,int received){
  int start=index*1100,len=Math.min(1100,frame.length-start);
  int left=(frame.length-1)/1100-index;
  return ByteBuffer.allocate(24+len).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    .putInt(0x12345678).put((byte)81).put((byte)left).putShort((short)128)
    .putInt(0).putInt(sequence).putInt(received).putInt(len).put(frame,start,len).array();
 }
 public static byte[] request(){
  String deviceId=UUID.randomUUID().toString().replace("-","").substring(0,8).toUpperCase(java.util.Locale.ROOT);
  return request(deviceId,"TabletConnect");
 }
 static byte[] request(String deviceId,String deviceName){return request(deviceId,deviceName,0x170002);}
 static byte[] request(String deviceId,String deviceName,int localNetId){
  return request(deviceId,deviceName,localNetId,false);
 }
 static byte[] request(String deviceId,String deviceName,int localNetId,boolean lanSync){
  return request(deviceId,deviceName,localNetId,lanSync,0,false);
 }
 static byte[] request(String deviceId,String deviceName,int localNetId,boolean lanSync,int wifi,boolean direct){
  if(direct && (!lanSync || wifi==0))throw new IllegalArgumentException();
  byte[] caps=lanSync&&wifi!=0?bytes(10,ByteBuffer.allocate(5).order(java.nio.ByteOrder.LITTLE_ENDIAN).put((byte)13).putInt(wifi).array()):new byte[0];
  byte[] device=concat(text(2,deviceId),lanSync?number(3,1):new byte[0],number(5,2),text(6,deviceName),lanSync?number(9,wifi==0?384:416):new byte[0],caps);
  byte[] sync=concat(number(1,System.currentTimeMillis()),bytes(2,device),number(3,direct?32:lanSync?128:256),number(5,direct?32:128));
  byte[] physical=concat(number(1,localNetId-1),number(2,1),bytes(3,sync));
  byte[] envelope=bytes(2,bytes(2,physical));
  return ByteBuffer.allocate(envelope.length+4).put((byte)9).put((byte)4).putShort((short)(envelope.length+4)).put(envelope).array();
 }
 static long readVarint(byte[] data,int[] at){
  long value=0;
  for(int shift=0;shift<64;shift+=7){
   if(at[0]>=data.length)throw new IllegalArgumentException("Truncated protobuf varint");
   int next=data[at[0]++]&255;value|=(long)(next&127)<<shift;
   if((next&128)==0)return value;
  }
  throw new IllegalArgumentException("Oversize protobuf varint");
 }
 static Map<Integer,Object> fields(byte[] data){return fields(data,0,null);}
 static Map<Integer,Object> fields(byte[] data,int collect,java.util.List<byte[]> rows){
  return fields(data,collect,rows,0);
 }
 // Optional, singular bytes must not be hidden by an ignored fixed field
 // or a later empty value. Do not change ordinary repeated-field parsing.
 static Map<Integer,Object> fieldsWithSingleBytes(byte[] data,int tag){
  if(tag<=0)throw new IllegalArgumentException("Invalid singular tag");
  return fields(data,0,null,tag);
 }
 private static Map<Integer,Object> fields(byte[] data,int collect,java.util.List<byte[]> rows,int singular){
  if(data.length>1048576)throw new IllegalArgumentException("Oversize protobuf message");
  Map<Integer,Object> out=new HashMap<>();int[] at={0};
  while(at[0]<data.length){
   long key=readVarint(data,at);int tag=(int)(key>>>3),wire=(int)(key&7);
   if(tag==0)throw new IllegalArgumentException("Invalid protobuf tag");
   if(singular!=0&&((key>>>3)>0x1fffffffL||(tag==singular&&(wire!=2||out.containsKey(tag)))))
    throw new IllegalArgumentException("Invalid singular protobuf field");
   if(wire==0)out.put(tag,readVarint(data,at));
   else if(wire==2){long len=readVarint(data,at);if(len<0 || len>data.length-at[0])throw new IllegalArgumentException("Truncated protobuf bytes");byte[] value=java.util.Arrays.copyOfRange(data,at[0],at[0]+(int)len);
    if(rows!=null&&tag==collect){
     if(rows.size()>=128)throw new IllegalArgumentException("Too many repeated fields");
     rows.add(value);
    }
    out.put(tag,value);at[0]+=(int)len;}
   else if(wire==1 || wire==5){int len=wire==1?8:4;if(data.length-at[0]<len)throw new IllegalArgumentException("Truncated protobuf fixed field");at[0]+=len;}
   else throw new IllegalArgumentException("Unsupported protobuf wire type");
  }
  return out;
 }
 static byte[] wrap(byte[] physical){
  byte[] envelope=bytes(2,bytes(2,physical));
  return ByteBuffer.allocate(envelope.length+4).put((byte)9).put((byte)4).putShort((short)(envelope.length+4)).put(envelope).array();
 }
 public static byte[] logicalRequest(){
  return logicalRequest("com.miui.mishare.connectivity:miLyraShareTransfer");
 }
 static byte[] logicalRequest(String service){
  return logicalRequest(service,48);
 }
 static byte[] logicalRequest(String service,int trustLevel){
  return logicalRequest(service,trustLevel,new byte[0]);
 }
 /** Original UidFeature: random8 and SHA256(random8 || SHA256(uid)). This is only a precheck, never authentication. */
 public static byte[] accountFeature(String userId)throws java.security.GeneralSecurityException{
  if(userId==null||userId.isEmpty())throw new java.security.GeneralSecurityException("小米账号未登录");
  byte[] random=new byte[8];new java.security.SecureRandom().nextBytes(random);
  java.security.MessageDigest sha=java.security.MessageDigest.getInstance("SHA-256");
  byte[] hash=sha.digest(userId.getBytes(StandardCharsets.UTF_8));
  try{return concat(bytes(1,random),bytes(2,sha.digest(concat(random,hash))));}finally{java.util.Arrays.fill(hash,(byte)0);}
 }
 static byte[] logicalRequest(String service,int trustLevel,byte[] accountFeature){return logicalRequest(service,trustLevel,accountFeature,0x170002);}
 static byte[] logicalRequest(String service,int trustLevel,byte[] accountFeature,int localNetId){
  byte[] sync=concat(number(1,10000),number(2,trustLevel),text(4,service),bytes(5,accountFeature));
  byte[] inner=concat(number(1,5),bytes(6,sync));
  byte[] logical=concat(number(1,1),number(3,localNetId),bytes(5,inner));
  byte[] envelope=bytes(2,bytes(1,logical));
  return ByteBuffer.allocate(envelope.length+4).put((byte)17).put((byte)4).putShort((short)(envelope.length+4)).put(envelope).array();
 }
 private static Map<Integer,Object> physicalFields(byte[] frame){
  if(frame.length<4 || (frame[0]&255)!=9 || (frame[1]&255)!=4 || (((frame[2]&255)<<8)|(frame[3]&255))!=frame.length)return new HashMap<>();
  Map<Integer,Object> envelope=fields(java.util.Arrays.copyOfRange(frame,4,frame.length));
  if(!(envelope.get(2) instanceof byte[]))return new HashMap<>();
  Map<Integer,Object> v0=fields((byte[])envelope.get(2));
  return v0.get(2) instanceof byte[]?fields((byte[])v0.get(2)):new HashMap<>();
 }
 public static boolean isSyncResponse(byte[] frame){return Long.valueOf(2).equals(physicalFields(frame).get(2));}
 public static final class LogicalMessage {
  public int type,trustLevel,deviceKey,code,localNetId,remoteNetId,keyIndex;public byte[] raw,authData;
 }
 public static LogicalMessage logicalMessage(byte[] frame){
  try{return logicalMessage(frame,null);}catch(java.security.GeneralSecurityException e){throw new IllegalArgumentException(e);}
 }
 static LogicalMessage logicalMessage(byte[] frame,LyraAuth crypto) throws java.security.GeneralSecurityException {
  if(frame.length<4 || (frame[0]&255)!=17 || (frame[1]&255)!=4 || (((frame[2]&255)<<8)|(frame[3]&255))!=frame.length)return null;
  Object v=fields(java.util.Arrays.copyOfRange(frame,4,frame.length)).get(2);if(!(v instanceof byte[]))return null;
  v=fields((byte[])v).get(1);if(!(v instanceof byte[]))return null;
  Map<Integer,Object> outer=fields((byte[])v);v=outer.get(5);if(!(v instanceof byte[]))return null;
  if(Long.valueOf(1).equals(outer.get(4))){if(crypto==null)throw new java.security.GeneralSecurityException("Encrypted response before authentication");v=crypto.decrypt((byte[])v);}
  Map<Integer,Object> inner=fields((byte[])v);LogicalMessage msg=new LogicalMessage();msg.type=((Long)inner.getOrDefault(1,0L)).intValue();msg.raw=(byte[])v;
  msg.localNetId=((Long)outer.getOrDefault(1,0L)).intValue();msg.remoteNetId=((Long)outer.getOrDefault(2,0L)).intValue();
  if(msg.type==6&&inner.get(7) instanceof byte[]){Map<Integer,Object> auth=fields((byte[])inner.get(7));msg.keyIndex=((Long)auth.getOrDefault(1,0L)).intValue();if(auth.get(2) instanceof byte[])msg.authData=(byte[])auth.get(2);}
  if(msg.type==5 && inner.get(6) instanceof byte[]){Map<Integer,Object> sync=fields((byte[])inner.get(6));msg.trustLevel=((Long)sync.getOrDefault(2,0L)).intValue();msg.deviceKey=((Long)sync.getOrDefault(3,0L)).intValue();}
  if(msg.type==4 && inner.get(5) instanceof byte[])msg.code=((Long)fields((byte[])inner.get(5)).getOrDefault(1,0L)).intValue();
  return msg;
 }
 static byte[] authFrame(byte[] message,int remoteNetId){return authFrame(message,remoteNetId,0x170002);}
 static byte[] authFrame(byte[] message,int remoteNetId,int localNetId){
  byte[] auth=concat(number(1,1),bytes(2,message));
  byte[] inner=concat(number(1,6),bytes(7,auth));
  byte[] logical=concat(number(1,1),number(2,remoteNetId),number(3,localNetId),bytes(5,inner));
  byte[] envelope=bytes(2,bytes(1,logical));
  return ByteBuffer.allocate(envelope.length+4).put((byte)17).put((byte)4).putShort((short)(envelope.length+4)).put(envelope).array();
 }
 static byte[] encryptedRequest(LyraAuth crypto,int remoteNetId,byte[] privateData) throws java.security.GeneralSecurityException {
  return encryptedRequest(crypto,remoteNetId,privateData,"com.miui.mishare.connectivity:miLyraShareTransfer");
 }
 static byte[] encryptedRequest(LyraAuth crypto,int remoteNetId,byte[] privateData,String service) throws java.security.GeneralSecurityException {return encryptedRequest(crypto,remoteNetId,privateData,service,0x170002);}
 static byte[] encryptedRequest(LyraAuth crypto,int remoteNetId,byte[] privateData,String service,int localNetId) throws java.security.GeneralSecurityException {
  return encryptedService(crypto,remoteNetId,privateData,service,localNetId,number(6,128));
 }
 // The Android profile client supplies quick_peer_port in the encrypted
 // UserInfo, without a transport upgrade. Never advertise an address.
 static byte[] profileRequest(LyraAccountAuth crypto,int remoteNetId,byte[] user,int localNetId,SdkFileLane lane)
     throws java.security.GeneralSecurityException {
  if(fields(user).containsKey(10))throw new IllegalArgumentException();
  byte[] frame=lane.request(localNetId);
  byte[] raw=Arrays.copyOfRange(frame,16,frame.length);
  byte[] port=bytes(10,raw),info=concat(user,port);
  try{return encryptedService(crypto,remoteNetId,info,CenterChannel.SERVICE,localNetId,new byte[0]);}
  finally{for(byte[] buf:new byte[][]{frame,raw,port,info})Arrays.fill(buf,(byte)0);}
 }
 private static byte[] encryptedService(LyraAuth crypto,int remoteNetId,byte[] privateData,String service,int localNetId,byte[] medium) throws java.security.GeneralSecurityException {
  byte[] request=concat(number(1,1),text(2,service),bytes(3,privateData),number(4,crypto instanceof LyraAccountAuth?16:48),number(5,10000),medium);
  byte[] inner=concat(number(1,1),bytes(2,request));
  byte[] logical;
  try{logical=concat(number(1,1),number(2,remoteNetId),number(3,localNetId),number(4,1),bytes(5,crypto.encrypt(inner)));}
  finally{Arrays.fill(inner,(byte)0);Arrays.fill(request,(byte)0);}
  byte[] envelope=bytes(2,bytes(1,logical));
  return ByteBuffer.allocate(envelope.length+4).put((byte)17).put((byte)4).putShort((short)(envelope.length+4)).put(envelope).array();
 }
 public static byte[] channelUserInfo(String packageName,String signingDigest){
  // Desktop-compatible wire profile. App identity is our own package and certificate.
  byte[] capabilities=new byte[]{1,0,(byte)255,(byte)255,0,0,0,21,0,3,0,0,0,0,0,4,0,0,(byte)255,0,0,6,0,1,0,0,0,1,1};
  return concat(number(1,2),text(2,packageName),text(3,signingDigest),bytes(5,capabilities));
 }
 static byte[] responseAck(LyraAuth crypto,int remoteNetId) throws java.security.GeneralSecurityException {return responseAck(crypto,remoteNetId,0x170002);}
 static byte[] responseAck(LyraAuth crypto,int remoteNetId,int localNetId) throws java.security.GeneralSecurityException {
  byte[] inner=concat(number(1,3),bytes(4,number(1,0)));
  byte[] logical=concat(number(1,1),number(2,remoteNetId),number(3,localNetId),number(4,1),bytes(5,crypto.encrypt(inner)));
  byte[] envelope=bytes(2,bytes(1,logical));
  return ByteBuffer.allocate(envelope.length+4).put((byte)17).put((byte)4).putShort((short)(envelope.length+4)).put(envelope).array();
 }
 static byte[] channelFrame(int type,byte[] payload){
  return ByteBuffer.allocate(16+payload.length).put((byte)16).put((byte)0).put((byte)type).put((byte)16).putShort((short)(16+payload.length)).put(new byte[10]).put(payload).array();
 }
 static byte[] userPayload(LyraAuth crypto,int remoteNetId,byte[] payload) throws java.security.GeneralSecurityException {
  byte[] encrypted=crypto.encrypt(payload);
  return ByteBuffer.allocate(encrypted.length+5).put((byte)33).put((byte)4).putShort((short)(encrypted.length+5)).put((byte)remoteNetId).put(encrypted).array();
 }
 static byte[] sdkReply(LyraAuth auth,int remote,byte[] body)throws java.security.GeneralSecurityException {
  byte[] encrypted=auth.encrypt(body);
  return ByteBuffer.allocate(6+encrypted.length).put((byte)41).put((byte)4)
      .putShort((short)(6+encrypted.length)).put((byte)remote).put((byte)1).put(encrypted).array();
 }
 static byte[] proxyRequest(){return proxyRequest(0x170002);}
 static byte[] proxyRequest(int localNetId){return channelFrame(5,concat(number(1,1),number(2,localNetId),number(3,128)));}
 static byte[] proxyData(int channel,byte[] data){
  byte[] packet=ByteBuffer.allocate(8+data.length).put((byte)0x82).put((byte)0x38).putShort((short)(8+data.length)).putShort((short)0).putShort((short)1).put(data).array();
  return channelFrame(1,concat(ByteBuffer.allocate(4).putInt(channel).array(),packet));
 }
 // MiLink OS4 FragmentUtils: the ordered proxy stream has an 8-byte RTM
 // header per part, distinct from both KCP segmentation and Express events.
 // Only handle already authenticated proxy payloads, never raw SDK media.
 static final class ProxyParts {
  private static final int MAX_PARTS=128, MAX_BYTES=1024*1024;
  private byte[][] pieces;
  private int next,total,flags;
  private long started;
  synchronized void clear(){
   if(pieces!=null)for(int i=0;i<next;i++)Arrays.fill(pieces[i],(byte)0);
   pieces=null;next=total=flags=0;started=0;
  }
  private IOException invalid(){
   clear();
   return new IOException("代理通道分片无效或已过期");
  }
  synchronized byte[] accept(byte[] p,boolean verified,long now)throws IOException{
   if(p.length<28||p[20]!=(byte)0x82)throw invalid();
   ByteBuffer h=ByteBuffer.wrap(p);
   if((h.getShort(22)&65535)!=p.length-20)throw invalid();
   int at=h.getShort(24)&65535,count=h.getShort(26)&65535;
   if(pieces==null&&at==0&&count==1)return Arrays.copyOfRange(p,28,p.length);
   int mode=p[21]&255,size=p.length-28;
   // No transaction id in this header: accept only a contiguous run from
   // the same verified child. A missing piece cannot be filled by a new event.
   if(!verified||p[0]!=16||p[2]!=1||p[3]!=16||(h.getShort(4)&65535)!=p.length||
      h.getInt(16)!=1||(mode!=0x38&&mode!=0x78)||count<2||count>MAX_PARTS||
      at!=next||at>=count||size==0||size>MAX_BYTES-total)throw invalid();
   if(pieces==null){
    pieces=new byte[count][];started=now;flags=mode;
   }else if(count!=pieces.length||mode!=flags||now<started||now-started>=10000)throw invalid();
   pieces[next++]=Arrays.copyOfRange(p,28,p.length);total+=size;
   if(next<count)return null;
   byte[] result=new byte[total];
   int offset=0;
   for(byte[] piece:pieces){System.arraycopy(piece,0,result,offset,piece.length);offset+=piece.length;}
   clear();
   return result;
  }
 }
 static byte[] receivedPayload(byte[] frame,LyraAuth crypto) throws java.security.GeneralSecurityException {
  int type=(frame[0]&255)>>>3;
  if(type!=4&&type!=5)return null;
  int offset=type==5?6:5;byte[] body=java.util.Arrays.copyOfRange(frame,offset,frame.length);
  return type==5&&frame[5]==0?body:crypto.decrypt(body);
 }
 /** A diagnostic parser, not a complete frame stream implementation. */
 static byte[] closeFrame(long timestamp){
  return wrap(concat(number(2,6),bytes(8,number(1,timestamp))));
 }
 static byte[] closeReply(byte[] frame){
  Map<Integer,Object> f=physicalFields(frame);
  if(!Long.valueOf(6).equals(f.get(2)) || !(f.get(8) instanceof byte[]))return null;
  Object ts=fields((byte[])f.get(8)).get(1);
  if(!(ts instanceof Long))return null;
  return wrap(concat(number(2,7),bytes(9,number(1,(Long)ts))));
 }
 public static byte[] heartbeatResponse(byte[] frame){
  Map<Integer,Object> phys=physicalFields(frame);
  if(!Long.valueOf(4).equals(phys.get(2)) || !(phys.get(6) instanceof byte[]))return null;
  return wrap(concat(number(2,5),bytes(7,(byte[])phys.get(6))));
 }
}
