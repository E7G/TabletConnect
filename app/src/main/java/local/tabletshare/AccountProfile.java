// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare;
import android.app.Activity;
import android.graphics.BitmapFactory;
import android.widget.ImageView;
import local.tabletshare.account.MiCredential;
import java.net.*;
import java.io.*;
import javax.net.ssl.HttpsURLConnection;
/** Profile photos are fetched without account cookies and only from Xiaomi image hosts. */
public final class AccountProfile {
 private AccountProfile(){}
 public static void loadAvatar(Activity activity,MiCredential value,ImageView image){image.setImageResource(Ui.drawable(activity,"avatar_default"));String marker=value==null?"":value.avatarUrl;image.setTag(marker);if(marker.isEmpty())return;new Thread(()->{try{URI uri=new URI(marker);String host=uri.getHost();if(!"https".equals(uri.getScheme())||host==null||uri.getUserInfo()!=null||!(host.endsWith(".xiaomi.net")||host.endsWith(".mi-img.com")||host.equals("account.xiaomi.com")))return;HttpsURLConnection c=(HttpsURLConnection)uri.toURL().openConnection();c.setConnectTimeout(8000);c.setReadTimeout(8000);c.setInstanceFollowRedirects(false);try{if(c.getResponseCode()!=200)return;ByteArrayOutputStream bytes=new ByteArrayOutputStream();try(InputStream in=c.getInputStream()){byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1){if(bytes.size()+n>1048576)return;bytes.write(b,0,n);}}byte[] raw=bytes.toByteArray();BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(raw,0,raw.length,bounds);if(bounds.outWidth<1||bounds.outHeight<1||bounds.outWidth>4096||bounds.outHeight>4096)return;BitmapFactory.Options options=new BitmapFactory.Options();options.inSampleSize=Math.max(1,Math.max(bounds.outWidth,bounds.outHeight)/256);android.graphics.Bitmap bitmap=BitmapFactory.decodeByteArray(raw,0,raw.length,options);activity.runOnUiThread(()->{if(!activity.isDestroyed()&&marker.equals(image.getTag())&&bitmap!=null)image.setImageBitmap(bitmap);});}finally{c.disconnect();}}catch(Exception ignored){}},"account-avatar").start();}
}
