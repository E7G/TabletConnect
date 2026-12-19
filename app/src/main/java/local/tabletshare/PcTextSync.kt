// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.*
import android.content.*
import android.os.PersistableBundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay
import local.tabletshare.lyra.*
import java.util.UUID

/** Only the user's confirmation on a specific live tablet or PC sheet can start this.
 * There is intentionally no auto-restore and no local clipboard read path. */
internal object PcTextSync {
    const val CHANNEL = "account_links"
    const val NOTIFICATION = 53
    const val STOP = "local.tabletshare.END_PC_TEXT."
    class Grant(val peer: LanDiscovery.Target, val channel: LyraChannel,
                route: PcSendRoute, context: Context) {
        val start = SystemClock.elapsedRealtime()
        val window = PcTextWindow(route, start)
        val action = STOP + UUID.randomUUID()
        val stop = PendingIntent.getService(context, 55,
            Intent(context, PeerLinkService::class.java).setAction(action),
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
        var received by mutableIntStateOf(0)
    }

    var changed: (() -> Unit)? = null
    var current by mutableStateOf<Grant?>(null)
        private set
    @Volatile private var worker: Grant? = null

    fun notifications(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        return manager.areNotificationsEnabled() &&
            (manager.getNotificationChannel(CHANNEL)?.importance ?: 0) > 0
    }
    private fun awake(context: Context) =
        context.getSystemService(PowerManager::class.java).isInteractive &&
            !context.getSystemService(KeyguardManager::class.java).isDeviceLocked

    fun start(context: Context, peer: LanDiscovery.Target, selected: PcSendRoute): Boolean {
        val refresh = changed ?: return false
        if (current != null || TextSync.current != null || PeerLinks.clipboardRoute(peer) !== selected ||
            !notifications(context) || !awake(context)) return false
        val link = TextSync.channels[peer.id] ?: return false
        val grant = Grant(peer,link,selected,context.applicationContext)
        current = grant
        worker = grant
        refresh()
        return true
    }

    fun stop(grant: Grant? = current) {
        if (grant == null || grant !== current) return
        worker = null
        grant.window.close()
        current = null
        grant.stop.cancel()
        changed?.invoke()
    }

    // Link thread: never consult Compose state or retain the shared frame.
    private fun matching(id: String, link: LyraChannel?) = worker?.takeIf {
        it.peer.id == id && it.channel === link && TextSync.channels[id] === link
    }
    fun live(id: String, link: LyraChannel?) =
        matching(id,link)?.window?.ready(SystemClock.elapsedRealtime()) == true
    fun offer(id: String, link: LyraChannel?, frame: ByteArray) {
        matching(id,link)?.window?.offer(frame,SystemClock.elapsedRealtime())
    }

    // Main thread of the existing foreground service. Recheck before writing,
    // including the notification action for this exact grant (not an old one).
    fun tick(context: Context, peer: LanDiscovery.Target) {
        val grant = current?.takeIf { it.peer === peer } ?: return
        val manager = context.getSystemService(NotificationManager::class.java)
        val visible = runCatching {
            notifications(context) && manager.activeNotifications.any { posted ->
                posted.id == NOTIFICATION && posted.notification.actions?.any {
                    it.actionIntent == grant.stop
                } == true
            }
        }.getOrDefault(false)
        val allowed = TextSync.current == null && TextSync.channels[peer.id] === grant.channel &&
            awake(context) && notifications(context)
        val now = SystemClock.elapsedRealtime()
        if (!grant.window.check(PeerLinks.clipboardRoute(peer),allowed,visible,now)) {
            stop(grant)
            return
        }
        val item = grant.window.take(now) ?: return
        val written = runCatching {
            val clip = ClipData.newPlainText("小米剪贴板", item.text)
            // Peer notifications carry no reliable sensitivity flag. Hide previews.
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        }.isSuccess
        if (written) grant.received++ else {
            stop(grant)
            Toast.makeText(context,"无法写入剪贴板，连续接收已停止",Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable internal fun PcTextStatus(grant: PcTextSync.Grant) {
    var minutes by remember(grant) { mutableIntStateOf(0) }
    LaunchedEffect(grant) {
        while (PcTextSync.current === grant) {
            val left = PcTextWindow.DURATION_MS - (SystemClock.elapsedRealtime() - grant.start)
            minutes = ((left.coerceAtLeast(0L) + 59999) / 60000).toInt()
            delay(1000)
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("接收${grant.peer.kind}文字 · " + grant.peer.name, color=deviceTextColor(), maxLines=1)
            Text("剩余 " + minutes + " 分钟 · 已写入 " + grant.received + " 次",
                color=deviceTextColor(),style=MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick={ PcTextSync.stop(grant) }) { Text("停止接收文字") }
    }
}

@Composable internal fun PcTextSetting(peer: LanDiscovery.Target) {
    val context=LocalContext.current
    val route=PeerLinks.clipboardRoute(peer) ?: return
    var review by remember(route) { mutableStateOf(false) }
    var denied by remember(route) { mutableStateOf(false) }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        denied = !ok
        // Permission to notify is not consent to receive text.
        Toast.makeText(context,if(ok)"通知已允许，请再次点按连续接收并确认" else "未开启通知，仍可在本页临时接收",Toast.LENGTH_LONG).show()
    }
    LifecycleResumeEffect(route) { onPauseOrDispose { review=false } }
    val active=PcTextSync.current
    if (active!=null) {
        PcTextStatus(active)
        Text("改用临时接收、测试或接收文件会结束连续接收。",style=MaterialTheme.typography.bodySmall)
        return
    }
    OutlinedButton(onClick={review=true},modifier=Modifier.fillMaxWidth()) {
        Text("连续接收${peer.kind}文字 · 30 分钟")
    }
    if (!review) return
    val notify=PcTextSync.notifications(context)
    val ask=!denied && context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
        android.content.pm.PackageManager.PERMISSION_GRANTED
    AlertDialog(
        onDismissRequest={review=false},
        title={Text("连续接收${peer.kind}文字？")},
        text={Text("仅接收「"+peer.name+"」新复制的短文本（最多 2047 字节）。切换应用后仍会覆盖平板剪贴板，可能包括验证码、密码等敏感文字。不会读取或发送平板剪贴板，不接收文件。\n\n30 分钟后、熄屏、锁屏或断线时停止，重连不会恢复。也可在通知或设备中心随时停止。"+
            if(notify)"" else "\n\n需要开启跨端智联通知，以便查看和停止接收。允许通知后仍需重新确认。")},
        confirmButton={TextButton(onClick={
            review=false
            when {
                notify -> if(!PcTextSync.start(context,peer,route))
                    Toast.makeText(context,"连接或通知已变化，请重新选择设备",Toast.LENGTH_SHORT).show()
                ask -> permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                else -> runCatching {
                    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE,context.packageName))
                }.onFailure { Toast.makeText(context,"请在系统设置中开启通知",Toast.LENGTH_SHORT).show() }
            }
        }){Text(when{notify->"确认接收";ask->"申请通知权限";else->"通知设置"})}},
        dismissButton={TextButton(onClick={review=false}){Text("取消")}}
    )
}
