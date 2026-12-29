// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import local.tabletshare.PcFileBatch;
import static local.tabletshare.lyra.LyraProtocol.*;
import static local.tabletshare.lyra.LyraExpress.*;

/** UniversalClipboard indexed batch fetch. No text, thumbnails or history requests.
 * Wire reference: HyperClix messages/clipboard.rs, messages/files.rs (MIT). */
public final class ClipboardFile {
 // Mobile peers use the same Xiaomi clipboard service over a verified LAN.
 // Resolve the service from the pinned peer type, not a remote service name.
 public static String serviceFor(int type){
  switch(type){
   case 1:case 2:case 14:return "com.milink.service:universalClipboard";
   case 4:case 21:return "pcmanager:universalClipboard";
   default:throw new IllegalArgumentException("Unsupported clipboard peer type");
  }
 }
 static boolean supported(String service){
  return serviceFor(2).equals(service)||serviceFor(4).equals(service);
 }
 private final int seq;
 public static final long LIMIT=512L*1024*1024;
 private int phase,task,index=-1,remaining,selectedCount;
 private boolean declared,optionalEnd;
 private List<Info> manifest;
 private final Set<Integer> acceptedTasks=new HashSet<>();
 private final Set<Integer> collisionTasks=new HashSet<>();
 public static final class AmbiguousOffer extends IOException {
  private AmbiguousOffer(){super("对端未能区分同名文件，请在对端分开复制");}
 }
 private long written,previousLength;
 public static final class Info {
  public final String originalName,name;
  public final boolean collision;
  public final long size;
  Info(String originalName,String name,long size,boolean collision){
   this.originalName=originalName;this.name=name;this.size=size;this.collision=collision;
  }
 }
 private Info meta;
 public ClipboardFile(int seq){
  if(seq<0||seq>127)throw new IllegalArgumentException();this.seq=seq;
 }
 private static void check(boolean v)throws IOException{if(!v)throw new IOException("文件剪贴板内容已变化或格式不兼容");}
 public byte[] requestInfo()throws IOException{
  check(phase==0);phase=1;return concat(number(1,1),bytes(3,number(1,seq)));
 }
 // File responses have exactly one envelope and one metadata block per
 // index. Reject duplicate scalar fields instead of silently keeping the last.
 private static Map<Integer,Object> strict(byte[] body,int repeated,List<byte[]> rows)throws IOException{
  int[] pos={0};
  Set<Long> seen=new HashSet<>();
  while(pos[0]<body.length){
   long k=readVarint(body,pos),tag=k>>>3;
   check(tag>0&&tag<=(1L<<29)-1);
   if(tag==repeated)check((k&7)==2);
   else check(seen.add(tag));
   if((k&7)==0)readVarint(body,pos);
   else if((k&7)==1||(k&7)==5){
    int w=(k&7)==1?8:4;check(w<=body.length-pos[0]);pos[0]+=w;
   }else{
    check((k&7)==2);
    long n=readVarint(body,pos);check(n>=0&&n<=body.length-pos[0]);pos[0]+=(int)n;
   }
  }
  return fields(body,repeated,rows);
 }
 private static byte[] raw(Map<Integer,Object> f,int field)throws IOException{
  Object obj=f.get(field);check(obj instanceof byte[]);return (byte[])obj;
 }
 public Info readInfo(byte[] body)throws IOException{return readManifest(body,1).get(0);}
 public List<Info> readManifest(byte[] body,int count)throws IOException{
  check(phase==1&&body!=null&&body.length<=16384&&count>=1&&count<=7);
  try{
   Map<Integer,Object> env=strict(body,0,null);
   check(Long.valueOf(3).equals(env.get(1)));
   List<byte[]> rows=new ArrayList<>();
   Map<Integer,Object> res=strict(raw(env,5),3,rows);
   check(Long.valueOf(seq).equals(res.getOrDefault(1,0L))&&Long.valueOf(0).equals(res.getOrDefault(2,0L)));
   check(rows.size()==count);
   String[] names=new String[count];
   long[] sizes=new long[count];
   for(byte[] data:rows){
    Map<Integer,Object> row=strict(data,0,null);
    Object key=row.getOrDefault(1,0L);check(key instanceof Long&&(Long)key>=0&&(Long)key<count);
    int i=((Long)key).intValue();check(names[i]==null);
    Map<Integer,Object> file=strict(raw(row,2),0,null);
    String name=ExpressInbox.utf(file.get(1));
    check(((byte[])file.get(1)).length<=255&&name.equals(name.trim())&&!name.contains("/")&&
          !name.contains("\\")&&!name.contains(":")&&!name.startsWith(".")&&!name.endsWith("."));
    Object size=file.getOrDefault(2,0L);
    // Metadata is not a request for the file. Charge only selected items.
    check(size instanceof Long&&(Long)size>=0);
    names[i]=name;sizes[i]=(Long)size;
   }
   // OS 4 FileStreamRequest selects by (sequenceId,itemId), never by
   // display name. Allocate once, in item order, before the user selects.
   List<String> local=PcFileBatch.uniqueNames(Arrays.asList(names));
   Info[] sorted=new Info[count];
   for(int i=0;i<count;i++){
    boolean collision=false;
    for(int j=0;j<count;j++)if(i!=j&&PcFileBatch.sameName(names[i],names[j])){collision=true;break;}
    sorted[i]=new Info(names[i],local.get(i),sizes[i],collision);
   }
   manifest=Collections.unmodifiableList(Arrays.asList(sorted));
   phase=2;
   return manifest;
  }catch(IllegalArgumentException e){throw new IOException("对端文件信息格式无效",e);}
 }
 // Bits are the original UniversalClipboard row indices, NOT picker ordinals.
 // UI and receiver share the same overflow-safe size bound. Zero-byte files
 // are valid; -1 means the selection is empty, outside the list or too large.
 public static long selectionBytes(List<Info> items,int mask){
  if(items==null||items.isEmpty()||items.size()>7||mask<=0||mask>=(1<<items.size()))return -1;
  long total=0;
  for(int i=0;i<items.size();i++)if((mask&(1<<i))!=0){
   long n=items.get(i).size;
   if(n<0||n>LIMIT-total)return -1;
   total+=n;
  }
  return total;
 }
 public long select(int mask)throws IOException{
  check(phase==2&&selectedCount==0);
  long n=selectionBytes(manifest,mask);check(n>=0);
  selectedCount=Integer.bitCount(mask);
  remaining=mask;
  index=Integer.numberOfTrailingZeros(mask);
  return n;
 }
 public int selectedCount(){return selectedCount;}
 public byte[] fetch()throws IOException{
  check(phase==2&&remaining!=0&&index>=0&&index<manifest.size());
  meta=manifest.get(index);written=0;phase=3;
  return concat(number(1,4),bytes(6,concat(number(1,seq),number(2,index))));
 }
 public int index(){return index;}
 public long written(){return written;}
 private byte[] event(int code){return choice(2,integer(0,task),integer(1,code),node(0x101,2,new byte[]{-1,-1}));}
 public byte[] acceptOffer(byte[] data)throws IOException{
  check(phase==3);
  Frame f=parse(data);check(f.branch==2&&intField(f,1)==1);
  int nextTask=intField(f,0);
  byte[] val=f.fields.get(2);
  check(Integer.valueOf(257).equals(f.types.get(2))&&val!=null);
  Frame info=parse(node(0x101,65535,val));check(info.branch==0);
  byte[] length=info.fields.get(0);check(length!=null&&length.length==8&&Integer.valueOf(4).equals(info.types.get(0)));
  long n=ByteBuffer.wrap(length).getLong();
  check(n==-1||n==meta.size);
  byte[] label=info.fields.get(2);
  if(label!=null&&label.length!=0){
   // macOS may send a full path in decomposed form. A manifest containing
   // both spellings still needs an exact match for the selected item.
   String base=ExpressInbox.baseName(ExpressInbox.utfBounded(label,4096));
   check(meta.collision?meta.originalName.equals(base):ExpressInbox.sameBaseName(meta.originalName,base));
  }
  else if(meta.collision)throw new AmbiguousOffer();
  // A local alias is never a wire label. Ambiguous names require a
  // distinct task, even when the sender reports the same length twice.
  // Leave the previous task intact until all offer checks have passed.
  if(collisionTasks.contains(nextTask)||(meta.collision&&acceptedTasks.contains(nextTask)))throw new AmbiguousOffer();
  acceptedTasks.add(nextTask);
  if(meta.collision)collisionTasks.add(nextTask);
  task=nextTask;
  declared=n>=0;optionalEnd=false;
  phase=n==0?5:4;return event(2);
 }
 // Some senders append one redundant zero-length chunk after a declared
 // stream. Only consume it between files and only for the exact prior task.
 public boolean consumeOptionalEnd(byte[] data)throws IOException{
  if(!optionalEnd||(phase!=3&&phase!=6))return false;
  Frame f=parse(data);if(f.branch!=3)return false;
  byte[] pos=f.fields.get(1),packet=f.fields.get(3);
  check(intField(f,0)==task&&pos!=null&&pos.length==8&&ByteBuffer.wrap(pos).getLong()==previousLength&&
        Integer.valueOf(4).equals(f.types.get(1))&&Integer.valueOf(5).equals(f.types.get(3))&&
        intField(f,2)==0&&packet!=null&&packet.length==0);
  optionalEnd=false;
  return true;
 }
 public void append(byte[] data,OutputStream output)throws IOException{
  check(phase==4);Frame f=parse(data);check(f.branch==3&&intField(f,0)==task);
  byte[] pos=f.fields.get(1),packet=f.fields.get(3);
  check(pos!=null&&pos.length==8&&ByteBuffer.wrap(pos).getLong()==written&&
        Integer.valueOf(4).equals(f.types.get(1))&&Integer.valueOf(5).equals(f.types.get(3)));
  check(packet!=null&&intField(f,2)==packet.length&&packet.length<=meta.size-written);
  if(packet.length==0){check(written==meta.size);phase=5;}
  else{
   output.write(packet);written+=packet.length;
   // SDK FILE: known length completes on the final byte. Unknown length
   // still needs the explicit EOF, even when the metadata size is known.
   if(declared&&written==meta.size)phase=5;
  }
 }
 public boolean complete(){return phase==5;}
 public byte[] receipt()throws IOException{
  check(complete()&&written==meta.size&&(remaining&(1<<index))!=0);
  optionalEnd=declared;previousLength=written;
  remaining&=~(1<<index);
  index=remaining==0?-1:Integer.numberOfTrailingZeros(remaining);
  phase=remaining==0?6:2;
  return event(3);
 }
}
