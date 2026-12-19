// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.*;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.*;
import javax.crypto.Cipher;
import static local.tabletshare.lyra.LyraProtocol.*;
import static local.tabletshare.lyra.LyraExpress.*;

/** UniversalClipboard client and MiExpress server data lanes. Wire reference: HyperClix messages/sdk.rs,
 * media.rs and files.rs (MIT). Only the authenticated control session may
 * supply the endpoint port. Association alone never grants access to data. */
final class SdkFileLane implements AutoCloseable {
 private final byte[] key=new byte[32];
 // Windows locate commands don't carry an application timestamp. Bind replay
 // tracking to the current authenticated SDK key, not the editable KCP header.
 private Set<UUID> profileTags;
 void guardProfile(){
  if(associated||closed||profileTags!=null)throw new IllegalStateException();
  profileTags=new HashSet<>();
 }
 boolean guardedProfile(){return profileTags!=null&&!closed;}
 private final int requestId;
 private int sdkId,parts,index,serverPort;
 private long serverRequest;
 private boolean associated,closed,server;
 private final ByteArrayOutputStream buffer=new ByteArrayOutputStream();

 SdkFileLane(){
  SecureRandom rng=new SecureRandom();
  rng.nextBytes(key);
  requestId=1+rng.nextInt(0x3fffffff);
 }
 private static void require(boolean ok)throws IOException{
  if(!ok)throw new IOException("文件数据通道报文无效");
 }
 byte[] request(int localId){
  return channelFrame(2,concat(number(1,requestId),number(2,1),number(3,localId),bytes(4,key)));
 }
 // HyperClix messages/sdk.rs: UserInfo.quick_peer_port (tag 10) is a
 // raw PeerPortRequest, not a mesh packet. Only call on authenticated,
 // encrypted service data. It specifies no IP address or destination port.
 static byte[] inlineRequest(byte[] user,long full)throws IOException{
  return inlineRequest(user,full,null);
 }
 // The authenticated service request and the migrated SDK channel may have
 // separate identifiers. Never infer a mapping from a single port packet.
 static final class DirectBinding implements AutoCloseable {
  private byte[] digest;
  private long logical,sdk;
  private byte[] fingerprint(byte[] frame)throws IOException{
   try{return java.security.MessageDigest.getInstance("SHA-256").digest(frame);}
   catch(java.security.NoSuchAlgorithmException ex){throw new IOException(ex);}
  }
  private void remember(long child,long lane,byte[] packet)throws IOException{
   require(digest==null&&child>0&&lane!=child);
   digest=fingerprint(packet);logical=child;sdk=lane;
  }
  long portId(long child)throws IOException{
   if(digest==null)return child;
   require(child==logical);
   return sdk;
  }
  byte[] confirm(byte[] packet,long child)throws IOException{
   if(digest==null)return directRequest(packet,child);
   // The SDK identifier is optional uint64, not the authenticated logical
   // child's uint32. Even an explicit zero must be echoed, never inferred.
   require(packet.length>=16&&packet.length<=112&&packet[0]==16&&packet[2]==2&&packet[3]==16&&
     (ByteBuffer.wrap(packet).getShort(4)&65535)==packet.length);
   byte[] canonical=verifiedPort(Arrays.copyOfRange(packet,16,packet.length),portId(child),true);
   if(digest!=null&&!java.security.MessageDigest.isEqual(digest,fingerprint(canonical))){
    Arrays.fill(canonical,(byte)0);
    throw new PortError("两路端口请求不一致");
   }
   return canonical;
  }
  public void close(){
   if(digest!=null)Arrays.fill(digest,(byte)0);
   digest=null;logical=sdk=0;
  }
 }
 static byte[] inlineRequest(byte[] user,long full,DirectBinding binding)throws IOException{
  return inlineRequest(user,full,binding,false);
 }
 // Only used on an authenticated shared_channel. Ignore bounded extension
 // fields, but never bind to another lane or accept a different session ID.
 static byte[] profileRequest(byte[] user,long full)throws IOException{
  return inlineRequest(user,full,null,true);
 }
 private static byte[] inlineRequest(byte[] user,long full,DirectBinding binding,boolean profile)throws IOException{
  if(user==null||user.length==0)return null;
  require(full>0&&full<=0xffffffffL&&user.length<=65535);
  List<byte[]> rows=new ArrayList<>();
  Map<Integer,Object> info=fields(user,10,rows);
  if(!info.containsKey(10))return null;
  require(rows.size()==1&&rows.get(0)==info.get(10));
  byte[] raw=rows.get(0);
  if(profile&&raw.length==0)return null; // no port; wait for the encrypted channel request
  if(binding!=null&&raw.length<=96){
   Map<Integer,Object> attrs=fields(raw);
   Object lane=attrs.get(3);
   if(attrs.get(4) instanceof byte[])Arrays.fill((byte[])attrs.get(4),(byte)0);
   if(lane instanceof Long&&((long)lane)!=full){
    byte[] canonical=verifiedPort(raw,(long)lane,true);
    try{binding.remember(full,(long)lane,canonical);}
    finally{Arrays.fill(canonical,(byte)0);}
    return null; // no socket, no reply until encrypted confirmation on the secondary
   }
  }
  return verifiedPort(raw,full,false,binding!=null||profile);
 }
 // A migrated, authenticated child may repeat the compact PeerPortRequest
 // instead of the expanded variant. It must not change session or version.
 static byte[] directRequest(byte[] packet,long full)throws IOException{
  require(packet.length>=16&&packet.length<=112&&packet[0]==16&&packet[2]==2&&packet[3]==16&&
      (ByteBuffer.wrap(packet).getShort(4)&65535)==packet.length);
  return verifiedPort(Arrays.copyOfRange(packet,16,packet.length),full,false,true);
 }
 static final class PortError extends IOException {
  static final String SESSION_MISMATCH="会话不匹配";
  final String reason;
  PortError(String reason){super(reason);this.reason=reason;}
 }
 // Windows can add fields beyond the four in PeerPortRequest. They carry
 // no authority. Consume only their wire length, never route or copy them.
 private static int skipExtension(byte[] body,int[] pos,int wire)throws IOException{
  long size;
  switch(wire){
   case 0:
    int start=pos[0];
    readVarint(body,pos);
    if(pos[0]-start==10&&(body[pos[0]-1]&255)>1)throw new PortError("扩展整数溢出");
    return pos[0];
   case 1:size=8;break;
   case 2:size=readVarint(body,pos);break;
   case 5:size=4;break;
   default:throw new PortError("扩展字段类型");
  }
  if(size<0||size>body.length-pos[0])throw new PortError("扩展字段长度");
  return pos[0]+(int)size;
 }
 private static byte[] verifiedPort(byte[] body,long full,boolean bound)throws IOException{
  return verifiedPort(body,full,bound,true);
 }
 private static byte[] verifiedPort(byte[] body,long full,boolean bound,boolean extensions)throws IOException{
  try{
   if(!bound&&(full<=0||full>0xffffffffL))throw new PortError("会话范围");
   if(body.length>96)throw new PortError("端口请求长度");
   Map<Integer,Object> f=fields(body);
   if(!(f.get(4) instanceof byte[]))throw new PortError("端口参数缺失");
   byte[] offered=(byte[])f.get(4);
   try{
    if(offered.length!=32)throw new PortError("端口参数长度");
    // PeerPortRequest.id is an opaque protobuf uint64, including bit 63.
    if(!(f.get(1) instanceof Long)||(long)f.get(1)==0)throw new PortError("请求编号");
    if(f.containsKey(2)&&!Long.valueOf(1).equals(f.get(2)))throw new PortError("协议版本");
    if((bound||f.containsKey(3))&&!Long.valueOf(full).equals(f.get(3)))throw new PortError(PortError.SESSION_MISMATCH);
    // When absent, the full ID is supplied by this authenticated child.
    // Reject duplicate fields and any explicit conflicting version or ID.
    long id=(Long)f.get(1);
    // Protobuf field order is unspecified. Require one canonical encoding
    // per tag; reject duplicates, wrong wire types and trailing fields.
    Set<Integer> seen=new HashSet<>();
    for(int i=0;i<body.length;){
     int[] pos={i};
     long code=readVarint(body,pos);
     if(code<8||code>0xffffffffL||pos[0]-i>5)throw new PortError("端口标签范围");
     int tag=(int)(code>>>3);
     if(!seen.add(tag))throw new PortError("端口重复字段");
     if(tag>4){
      if(!extensions)throw new PortError("端口扩展字段");
      i=skipExtension(body,pos,(int)(code&7));
      continue;
     }
     byte[] part=tag==4?bytes(4,offered):number(tag,tag==1?id:tag==2?1:full);
     try{
      if(i+part.length>body.length||!Arrays.equals(body,i,i+part.length,part,0,part.length))
       throw new PortError("端口基础字段编码");
      i+=part.length;
     }finally{Arrays.fill(part,(byte)0);}
    }
    return channelFrame(2,concat(number(1,id),number(2,1),number(3,full),bytes(4,offered)));
   }finally{Arrays.fill(offered,(byte)0);}
  }finally{Arrays.fill(body,(byte)0);}
 }
 // Server entry is only called after decrypting the verified child session's
 // PeerPortRequest. The returned port is a fresh socket on that LAN interface.
 byte[] acceptRequest(byte[] packet,long full,int port)throws IOException{
  require(full>0);
  return acceptChecked(packet,full,port);
 }
 byte[] acceptBoundRequest(byte[] packet,long child,int port,DirectBinding binding)throws IOException{
  require(child>0&&binding!=null&&binding.digest!=null);
  byte[] confirmed=binding.confirm(packet,child);
  try{return acceptChecked(confirmed,binding.portId(child),port);}
  finally{Arrays.fill(confirmed,(byte)0);}
 }
 private byte[] acceptChecked(byte[] packet,long full,int port)throws IOException{
  require(!closed&&(server||sdkId==0)&&port>=1024&&port<=65535);
  require(packet.length>=16&&packet[0]==16&&packet[2]==2&&packet[3]==16&&
      (ByteBuffer.wrap(packet).getShort(4)&65535)==packet.length);
  Map<Integer,Object> f=fields(Arrays.copyOfRange(packet,16,packet.length));
  require(f.get(1) instanceof Long&&(long)f.get(1)!=0&&Long.valueOf(1).equals(f.get(2))
      &&Long.valueOf(full).equals(f.get(3))&&f.get(4) instanceof byte[]);
  byte[] offered=(byte[])f.get(4);
  try{
   require(offered.length==key.length);
   if(server){
    // A separate SDK control may repeat a port request embedded earlier.
    // Never replace an active association or allocate another socket.
    require(serverRequest==(long)f.get(1)&&serverPort==port&&
      java.security.MessageDigest.isEqual(key,offered));
   }else{
    System.arraycopy(offered,0,key,0,key.length);
    sdkId=new SecureRandom().nextInt(0x3fffffff)+1;
    server=true;serverPort=port;serverRequest=(long)f.get(1);
   }
  }finally{Arrays.fill(offered,(byte)0);}
  return channelFrame(3,concat(number(1,(long)f.get(1)),number(2,sdkId),number(3,port),number(5,1)));
 }
 boolean validAssociation(byte[] packet){
  if(!server||closed||associated||packet.length>256)return false;
  try{Frame f=parse(packet);return f.branch==0&&intField(f,0)==sdkId;}
  catch(IOException invalid){return false;}
 }
 byte[] acceptAssociation(byte[] packet)throws IOException{
  require(validAssociation(packet));associated=true;
  return choice(4,integer(0,sdkId),integer(1,0xff00));
 }
 int port(byte[] response)throws IOException{
  require(!closed&&sdkId==0&&response.length>=16&&response[0]==16&&response[2]==3);
  require((ByteBuffer.wrap(response).getShort(4)&65535)==response.length);
  Map<Integer,Object> f=fields(Arrays.copyOfRange(response,16,response.length));
  require(Long.valueOf(requestId).equals(f.get(1))&&f.get(2) instanceof Long&&f.get(3) instanceof Long);
  long id=(Long)f.get(2),port=(Long)f.get(3);
  require(id>0&&id<=0xffffffffL&&port>=1024&&port<=65535);
  sdkId=(int)id;
  return (int)port;
 }
 byte[] associate()throws IOException{
  require(!server&&!closed&&sdkId!=0&&!associated);
  return choice(0,integer(0,sdkId),integer(1,1),integer(2,0xff00));
 }
 // Mirror peers may send the matching association (kind 0) instead of
 // ServerInfo (kind 4), or wrap the control in encrypted media fragments.
 // The authenticated control link has already pinned the peer, port and ID.
 boolean confirmRelay(byte[] packet)throws Exception{
  require(!server&&!closed&&sdkId!=0&&!associated);
  if(packet.length>=4&&ByteBuffer.wrap(packet).getInt()==0x0101ffff){
   require(index==0 && packet.length<=1024);
   confirmId(packet,true);
  }else{
   byte[] plain=decryptFragments(packet,1024);
   if(plain==null)return false;
   try{confirmId(plain,true);}finally{Arrays.fill(plain,(byte)0);}
  }
  return true;
 }
 void confirm(byte[] packet)throws IOException{
  confirmId(packet,false);
 }
 private void confirmId(byte[] packet,boolean relay)throws IOException{
  require(!server&&!closed&&sdkId!=0&&!associated);
  Frame f=parse(packet);
  require((f.branch==4||relay&&f.branch==0)&&intField(f,0)==sdkId);
  associated=true;
 }
 byte[] encode(byte[] data)throws Exception{
  require(associated&&!closed);
  boolean fileEvent=!server&&data.length>=4&&ByteBuffer.wrap(data).getInt()==0x0101ffff;
  if(fileEvent)require(parse(data).branch==2);
  byte[] plain=fileEvent?data:choice(1,node(5,0,data));
  byte[] encrypted=LyraAccountAuth.crypt(Cipher.ENCRYPT_MODE,key,plain);
  int size=8+encrypted.length;
  require(size<=65535);
  return ByteBuffer.allocate(size).putShort((short)0x8258).putShort((short)size).putInt(1).put(encrypted).array();
 }
 private byte[] decryptFragments(byte[] packet,int limit)throws Exception{
  require(!closed&&packet.length>=32);
  ByteBuffer b=ByteBuffer.wrap(packet);
  require(b.get()==(byte)0x82);
  int header=b.get()&15;
  require((header==4||header==8)&&(b.getShort()&65535)==packet.length);
  int at=header==8?b.getShort()&65535:0;
  int count=header==8?b.getShort()&65535:1;
  require(at==index&&count>0&&count<=128&&(at==0||parts==count));
  byte[] block=LyraAccountAuth.crypt(Cipher.DECRYPT_MODE,key,Arrays.copyOfRange(packet,header,packet.length));
  try{
   if(profileTags!=null){
    ByteBuffer mac=ByteBuffer.wrap(packet,packet.length-16,16);
    require(profileTags.size()<1024&&profileTags.add(new UUID(mac.getLong(),mac.getLong())));
   }
   require(block.length>0&&buffer.size()+block.length<=limit);
   parts=count;buffer.write(block);
  }finally{Arrays.fill(block,(byte)0);}
  if(++index<count)return null;
  index=parts=0;
  byte[] plain=buffer.toByteArray();buffer.reset();return plain;
 }
 byte[] decode(byte[] packet)throws Exception{return decode(packet,false);}
 byte[] decode(byte[] packet,boolean relay)throws Exception{
  require(associated&&!closed);
  byte[] plain=decryptFragments(packet,2*1024*1024);
  if(plain==null)return null;
  Frame f=parse(plain);
  if(f.branch==1){
   require(Integer.valueOf(5).equals(f.types.get(0)));
   return f.fields.get(0);
  }
  require(!server&&!relay&&(f.branch==2||f.branch==3));
  return plain;
 }
 @Override public void close(){closed=true;Arrays.fill(key,(byte)0);buffer.reset();profileTags=null;}
}
