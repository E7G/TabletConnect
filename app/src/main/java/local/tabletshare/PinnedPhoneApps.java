// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare;
import android.content.*;
import android.content.pm.*;
import android.graphics.*;
import android.graphics.drawable.Icon;
import local.tabletshare.lyra.DesktopApps;
import org.json.*;
import java.util.*;

/** Local shortcuts contain an opaque ID; the remote device is rediscovered and authenticated each time. */
public final class PinnedPhoneApps {
 public static final class Pin {public final String key,phone,name,app;Pin(String k,String p,String a,String n){key=k;phone=p;app=a;name=n;}}
 private final Context context;private final SharedPreferences prefs;
 public PinnedPhoneApps(Context c){context=c;prefs=c.getSharedPreferences("phone_app_pins",0);}
 public List<Pin> all(){List<Pin> out=new ArrayList<>();for(Map.Entry<String,?> row:prefs.getAll().entrySet())try{JSONObject o=new JSONObject((String)row.getValue());String app=o.getString("app"),phone=o.getString("phone");if(DesktopApps.validId(app)&&phone.matches("[A-Za-z0-9_-]{1,128}"))out.add(new Pin(row.getKey(),phone,app,o.getString("name")));}catch(Exception ignored){}return out;}
 public Pin get(String key){for(Pin p:all())if(p.key.equals(key))return p;return null;}
 public Pin save(String phone,DesktopApps.App app){for(Pin p:all())if(p.phone.equals(phone)&&p.app.equals(app.id))return p;if(all().size()>=32)throw new IllegalStateException("最多固定 32 个手机应用");
  try{String key=UUID.randomUUID().toString();JSONObject o=new JSONObject().put("phone",phone).put("app",app.id).put("name",app.name);if(!prefs.edit().putString(key,o.toString()).commit())throw new IllegalStateException("固定入口保存失败");return new Pin(key,phone,app.id,app.name);}catch(JSONException e){throw new IllegalStateException("固定入口保存失败");}}
 public boolean pinHome(Pin pin,byte[] icon){ShortcutManager manager=context.getSystemService(ShortcutManager.class);if(manager==null||!manager.isRequestPinShortcutSupported())return false;
  Icon badge=Icon.createWithResource(context,android.R.drawable.ic_menu_view);
  if(icon!=null&&icon.length>0&&icon.length<=65536){BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(icon,0,icon.length,bounds);if(bounds.outWidth>0&&bounds.outHeight>0&&bounds.outWidth<=1024&&bounds.outHeight<=1024){Bitmap b=BitmapFactory.decodeByteArray(icon,0,icon.length);if(b!=null)badge=Icon.createWithBitmap(b);}}
  Intent intent=new Intent(context,PhoneAppShortcutActivity.class).setAction(Intent.ACTION_VIEW).putExtra("pin",pin.key);
  ShortcutInfo info=new ShortcutInfo.Builder(context,pin.key).setShortLabel("手机·"+pin.name).setLongLabel("打开手机上的 "+pin.name).setIcon(badge).setIntent(intent).build();return manager.requestPinShortcut(info,null);
 }
 public void remove(Pin pin){prefs.edit().remove(pin.key).apply();ShortcutManager manager=context.getSystemService(ShortcutManager.class);if(manager!=null)manager.disableShortcuts(Collections.singletonList(pin.key),"此手机应用入口已移除");}
}
