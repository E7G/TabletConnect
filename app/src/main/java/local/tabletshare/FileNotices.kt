// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import local.tabletshare.ui.InterconnectivityTheme

private const val CHANNEL="file_hints"
private const val CODE=65

/** One replaceable, expiring system notification per verified source. Neither
 * the notification nor its intent contains a file name, device ID or link. */
internal class FileNotices {
    private class Posted(val tag:String,val token:String,val tap:PendingIntent)
    private val posted=mutableMapOf<String,Posted>()

    fun update(context:Context){
        val nm=context.getSystemService(NotificationManager::class.java)
        val hints=PeerLinks.reminders
        val allowed=hints.isNotEmpty() && nm.areNotificationsEnabled() &&
            context.getSystemService(PowerManager::class.java).isInteractive &&
            !context.getSystemService(KeyguardManager::class.java).isDeviceLocked
        posted.keys.toList().forEach { id ->
            if(!allowed || hints[id]==null){
                posted.remove(id)?.let { it.tap.cancel();nm.cancel(it.tag,CODE) }
            }
        }
        if(!allowed)return
        nm.createNotificationChannel(NotificationChannel(CHANNEL,"跨设备文件提醒",NotificationManager.IMPORTANCE_DEFAULT))
        if(nm.getNotificationChannel(CHANNEL)?.importance==NotificationManager.IMPORTANCE_NONE)return
        hints.forEach { (id,hint) ->
            val old=posted[id]
            if(old?.token==hint.token)return@forEach
            val peer=PeerLinks.states[id]?.target ?: return@forEach
            if(PeerLinks.clipboardRoute(peer)==null || TextSync.channels[id]!==hint.channel)return@forEach
            val remaining=hint.slot.remaining(hint.item,SystemClock.elapsedRealtime())
            if(remaining<=0L)return@forEach
            val tag=old?.tag ?: java.util.UUID.randomUUID().toString()
            val open=Intent(context,FileNoticeActivity::class.java).setIdentifier(hint.token)
            val tap=PendingIntent.getActivity(context,CODE,open,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
            val note=Notification.Builder(context,CHANNEL)
                .setSmallIcon(R.drawable.ic_connect_tile)
                .setContentTitle(if(hint.item.imageCode>=0)peer.kind+"复制了图片" else peer.kind+"复制了 "+hint.item.files+" 个文件")
                .setContentText("点按查看接收选项，确认前不下载")
                .setVisibility(Notification.VISIBILITY_SECRET)
                .setOnlyAlertOnce(true).setTimeoutAfter(remaining)
                .setContentIntent(tap).setAutoCancel(true).build()
            old?.tap?.cancel()
            try {
                nm.notify(tag,CODE,note)
                posted[id]=Posted(tag,hint.token,tap)
            }catch(_:SecurityException){tap.cancel()}
        }
    }
}

/** A tap can redeem exactly the displayed hint once. It does not fetch a
 * manifest, cancel a text session or choose a new peer after reconnection. */
class FileNoticeActivity:ComponentActivity(){
    private var owned:TextSync.Grant?=null
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val token=intent.identifier
        val entry=PeerLinks.reminders.entries.singleOrNull { it.value.token==token }
        val hint=entry?.value
        val peer=entry?.let { PeerLinks.states[it.key]?.target }
        if(peer!=null && hint!=null && savedInstanceState==null &&
            TextSync.channels[peer.id]===hint.channel && PeerLinks.clipboardRoute(peer)!=null &&
            PcTextSync.current==null && TextSync.current==null && PeerLinks.lanInbox==null &&
            getSystemService(PowerManager::class.java).isInteractive &&
            !getSystemService(KeyguardManager::class.java).isDeviceLocked &&
            hint.slot.remaining(hint.item,SystemClock.elapsedRealtime())>0L){
            val g=TextSync.start(this,peer.id,false,true)
            if(g!=null && g.notice===hint.item)owned=g
            else if(g!=null)TextSync.end(g.id)
        }
        setContentView(ComposeView(this).apply{
            setContent {
                InterconnectivityTheme {
                    val g=owned
                    Surface(Modifier.fillMaxSize()){
                        Column(Modifier.safeDrawingPadding().padding(24.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement=Arrangement.spacedBy(16.dp)){
                            Text("小米剪贴板",style=MaterialTheme.typography.titleLarge)
                            if(g!=null && peer!=null && TextSync.current===g){
                                Text(peer.name,style=MaterialTheme.typography.titleMedium)
                                ClipboardFilesPanel(g)
                            }else Text("本次提醒已失效或正在使用其他接收功能。请返回设备中心重新选择。")
                            TextButton(onClick={finish()}){Text("关闭")}
                        }
                    }
                    if(g!=null)LaunchedEffect(g) {
                        while(TextSync.current===g && TextSync.live(g.id,g.channel))delay(200)
                        finish()
                    }
                }
            }
        })
    }
    override fun onPause(){
        owned?.let { if(TextSync.current===it)TextSync.end(it.id) }
        super.onPause()
        finish()
    }
}
