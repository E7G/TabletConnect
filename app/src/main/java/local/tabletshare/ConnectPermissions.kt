// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import local.tabletshare.ui.ActionRow

/** Core LAN and transfer notifications only. No clipboard, BLE, overlay or input grants. */
@Composable
internal fun ConnectPermissions(host: MainActivity) {
    var refresh by remember { mutableIntStateOf(0) }
    var requested by rememberSaveable { mutableStateOf(false) }
    var pending by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(host) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh++
        }
        host.lifecycle.addObserver(observer)
        onDispose { host.lifecycle.removeObserver(observer) }
    }
    val missing = remember(refresh) {
        buildList {
            if (host.needsLan()) add(LAN)
            if (host.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val grant = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        pending = false
        requested = true
        refresh++
        if (it[LAN] == true) AutoLinks.restore(host)
    }
    val manage = requested || missing.isEmpty()
    val lan = if (LAN in missing) "局域网未授权" else "局域网已授权"
    val notice = if (Manifest.permission.POST_NOTIFICATIONS in missing) "通知可选，未授权" else "通知已授权"
    ActionRow(if (manage) "管理互联权限" else "一键授权", "$lan · $notice") {
        if (!pending) {
            if (manage) {
                host.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + host.packageName)))
            } else {
                pending = true
                grant.launch(missing.toTypedArray())
            }
        }
    }
}
