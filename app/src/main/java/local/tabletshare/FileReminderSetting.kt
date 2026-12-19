// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.NotificationManager
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import local.tabletshare.lyra.LanDiscovery

@Composable internal fun FileReminderSetting(peer: LanDiscovery.Target) {
    val context=LocalContext.current
    val full=PeerLinks.pinned(peer) ?: return
    val binding=peer.type.toString()+":"+full
    val remembered=AutoLinks.entries(context)[peer.id]==binding && AutoLinks.enabled(context)
    val enabled=AutoLinks.fileReminders(context,peer.id,binding)
    val notifications=context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
    var confirm by remember(peer,full){mutableStateOf(false)}
    fun set(on:Boolean){
        confirm=false
        if(PeerLinks.pinned(peer)==full && AutoLinks.setFileReminders(context,peer.id,binding,on))
            PeerLinks.setReminders?.invoke(peer,on)
    }
    Row(Modifier.fillMaxWidth().padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
        Column(Modifier.weight(1f).padding(end=12.dp)){
            Text(peer.kind+"文件提醒",style=MaterialTheme.typography.titleSmall)
            Text(when {
                !remembered -> "需启用自动重连并记住此设备"
                !enabled -> "对端复制文件后，在这里收到提醒"
                !notifications -> "仅在设备中心提示，系统通知未开启"
                else -> "已开启 · 解锁时提醒，不自动接收"
            },style=MaterialTheme.typography.bodySmall)
        }
        Switch(checked=enabled,enabled=remembered || enabled,onCheckedChange={
            if(it)confirm=true else set(false)
        })
    }
    if(confirm)AlertDialog(
        onDismissRequest={confirm=false},
        title={Text("开启"+peer.kind+"文件提醒？")},
        text={Text("仅对已验证的 "+peer.name+" 生效，自动重连后继续。平板亮屏且解锁时，小米剪贴板会在后台发送新复制通知，可能附带文字预览。提醒模式会丢弃预览，不写入剪贴板，不读取历史。只在内存保留最新文件序号和数量，最长 90 秒。\n\n点「查看文件信息」才获取名称和大小，确认后才下载。锁屏或断线会清除提醒，可随时在这里关闭。")},
        confirmButton={TextButton(onClick={set(true)}){Text("确认开启")}},
        dismissButton={TextButton(onClick={confirm=false}){Text("取消")}}
    )
}
