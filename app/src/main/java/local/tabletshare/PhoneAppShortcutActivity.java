// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare;
import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
/** Exported only to launch a locally saved opaque shortcut, never an arbitrary supplied package/host. */
public final class PhoneAppShortcutActivity extends Activity {
 @Override public void onCreate(Bundle state){super.onCreate(state);PinnedPhoneApps.Pin pin=new PinnedPhoneApps(this).get(getIntent().getStringExtra("pin"));
  if(pin!=null)startActivity(new Intent(this,DesktopActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("pin",pin.key));else startActivity(new Intent(this,MainActivity.class));finish();}
}
