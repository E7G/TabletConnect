// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package com.xiaomi.miplay.media;
import android.media.*;
public final class MediaCodecHelper {
 public static String getCodecName(String mime,String[] features,boolean encoder){
  if(mime==null)return "";
  for(MediaCodecInfo info:new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()){
   if(info.isEncoder()!=encoder)continue;
   try{MediaCodecInfo.CodecCapabilities caps=info.getCapabilitiesForType(mime);boolean supported=true;
    if(features!=null)for(String f:features)if(!caps.isFeatureSupported(f))supported=false;
    if(supported)return info.getName();
   }catch(IllegalArgumentException ignored){}
  }return "";
 }
}
