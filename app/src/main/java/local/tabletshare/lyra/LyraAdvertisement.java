// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

/** mDNS AppData format verified against local Lyra protocol generation/parsing code. */
public final class LyraAdvertisement {
 public final int flags, deviceType;
 public final String deviceId, deviceName;
 public final int kcpPort;
 public final List<Integer> fieldTypes;
 private LyraAdvertisement(int flags,int deviceType,String deviceId,String deviceName,int port,List<Integer> types){
  this.flags=flags;this.deviceType=deviceType;this.deviceId=deviceId;this.deviceName=deviceName;
  this.kcpPort=port;this.fieldTypes=Collections.unmodifiableList(types);
 }
 public static LyraAdvertisement fromTxt(byte[] txt){
  if(txt==null || txt.length>4096)throw new IllegalArgumentException("Invalid AppData size");
  return parse(Base64.getDecoder().decode(txt));
 }
 public static LyraAdvertisement parse(byte[] data){
  if(data==null || data.length<7 || data.length>3072)throw new IllegalArgumentException("Invalid advertisement size");
  int flags=((data[0]&255)<<8)|(data[1]&255);
  int type=data[2]&255;
  StringBuilder id=new StringBuilder();
  for(int i=3;i<7;i++)id.append(String.format(java.util.Locale.ROOT,"%02X",data[i]&255));
  // Native ParseAccount consumes 2, 2 and 3 bytes for flag bits 0, 1 and 2.
  // These values are discovery metadata, not proof of account membership.
  int at=7+((flags&1)!=0?2:0)+((flags&2)!=0?2:0)+((flags&4)!=0?3:0);
  if(at>data.length)throw new IllegalArgumentException("Truncated account fields");
  String name="";int port=0;
  List<Integer> types=new ArrayList<>();
  while(at<data.length){
   if(data.length-at<2)throw new IllegalArgumentException("Truncated TLV header");
   int tag=data[at++]&255,len=data[at++]&255;
   if(len>data.length-at)throw new IllegalArgumentException("Truncated TLV value");
   types.add(tag);
   if(tag==2)name=(flags&8)==0?new String(data,at,len,StandardCharsets.UTF_8):"[encoded device name]";
   if(tag==10){
    if(len<1)throw new IllegalArgumentException("Empty connection info");
    if((data[at]&1)!=0){
     if(len<3)throw new IllegalArgumentException("Truncated connection port");
     int next=((data[at+1]&255)<<8)|(data[at+2]&255);
     if(next==0 || (port!=0 && port!=next))throw new IllegalArgumentException("Invalid connection port");
     port=next;
    }
   }
   at+=len;
  }
  return new LyraAdvertisement(flags,type,id.toString(),name,port,types);
 }
}
