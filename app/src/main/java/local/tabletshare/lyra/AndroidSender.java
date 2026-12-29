// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.function.Consumer;
import local.tabletshare.ShareDeviceSettings;

/** Keep the app name and signing metadata out of the wire state machine. */
public final class AndroidSender {
 private AndroidSender(){}
 public static LyraSender create(Context context,Consumer<String> status){
  String pkg=context.getPackageName(),name=ShareDeviceSettings.load(context).name;
  try{
   PackageInfo info=context.getPackageManager().getPackageInfo(pkg,PackageManager.GET_SIGNING_CERTIFICATES);
   byte[] digest=MessageDigest.getInstance("SHA-256").digest(info.signingInfo.getApkContentsSigners()[0].toByteArray());
   StringBuilder value=new StringBuilder();
   for(byte b:digest){if(value.length()>0)value.append(':');value.append(String.format(Locale.ROOT,"%02X",b&255));}
   return new LyraSender(pkg,name,value.toString(),status);
  }catch(Exception e){throw new IllegalStateException("无法读取本应用签名",e);}
 }
}
