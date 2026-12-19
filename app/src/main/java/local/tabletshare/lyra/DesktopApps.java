// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.nio.charset.StandardCharsets;
import java.util.*;
import static local.tabletshare.lyra.LyraProtocol.*;

/** Bounded application metadata from the authenticated phone, never an executable local intent. */
public final class DesktopApps {
 private DesktopApps(){}
 public static final class App {
  public final String id,name;public final byte[] icon;
  public App(String id,String name,byte[] icon){if(!validId(id))throw new IllegalArgumentException("无效的手机应用标识");this.id=id;this.name=name==null||name.trim().isEmpty()?id:name.substring(0,Math.min(120,name.length()));this.icon=icon!=null&&icon.length<=65536?icon.clone():new byte[0];}
 }
 public static boolean validId(String id){return id!=null&&id.length()<=255&&id.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+(?:/[A-Za-z0-9_.$]+)?");}
 public static String string(Map<Integer,Object> f,int tag){Object v=f.get(tag);return v instanceof byte[]?new String((byte[])v,StandardCharsets.UTF_8):"";}
 public static int integer(Map<Integer,Object> f,int tag,int fallback){Object v=f.get(tag);return v instanceof Long?((Long)v).intValue():fallback;}
 private static byte[] data(Map<Integer,Object> f,int tag){Object v=f.get(tag);return v instanceof byte[]?(byte[])v:new byte[0];}
 /** Protobuf repeat-preserving scanner; limits allocation before copying any field. */
 public static List<byte[]> repeated(byte[] raw,int wanted,int maxCount){
  if(raw.length>1048576)throw new IllegalArgumentException("应用信息过大");List<byte[]> result=new ArrayList<>();int[] at={0};int count=0;
  while(at[0]<raw.length){if(++count>10000)throw new IllegalArgumentException("应用字段过多");long key=read(raw,at);int tag=(int)(key>>>3),wire=(int)(key&7);if(tag<=0)throw new IllegalArgumentException("无效字段");
   if(wire==0)read(raw,at);else if(wire==2){long len=read(raw,at);if(len<0||len>raw.length-at[0])throw new IllegalArgumentException("应用信息被截断");if(tag==wanted){if(result.size()>=maxCount)throw new IllegalArgumentException("应用数量过多");result.add(Arrays.copyOfRange(raw,at[0],at[0]+(int)len));}at[0]+=(int)len;}
   else if(wire==1||wire==5){int n=wire==1?8:4;if(raw.length-at[0]<n)throw new IllegalArgumentException("应用字段被截断");at[0]+=n;}else throw new IllegalArgumentException("不支持的应用字段");
  }return result;
 }
 private static long read(byte[] b,int[] at){long n=0;for(int shift=0;shift<64;shift+=7){if(at[0]>=b.length)throw new IllegalArgumentException("字段被截断");int v=b[at[0]++]&255;if(shift==63&&(v&254)!=0)throw new IllegalArgumentException("字段溢出");n|=(long)(v&127)<<shift;if((v&128)==0)return n;}throw new IllegalArgumentException("字段溢出");}
 public static List<App> searchResult(byte[] raw){List<App> out=new ArrayList<>();Set<String> ids=new HashSet<>();for(byte[] row:repeated(raw,2,512)){Map<Integer,Object> f=fields(row);String id=string(f,1);if(validId(id)&&ids.add(id))out.add(new App(id,string(f,2),data(f,3)));}return out;}
 public static List<App> recent(byte[] raw){Map<Integer,Object> f=fields(raw);List<App> out=new ArrayList<>();if(integer(f,2,0)!=2)return out;byte[] clip=data(f,1);List<byte[]> files=repeated(clip,2,32),names=repeated(clip,3,32);
  for(int i=0;i<files.size();i++){Map<Integer,Object> row=fields(files.get(i));String id=string(row,2);if(validId(id))out.add(new App(id,i<names.size()?string(fields(names.get(i)),2):id,data(row,4)));}return out;
 }
}
