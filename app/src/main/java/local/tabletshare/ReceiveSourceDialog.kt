// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay
import local.tabletshare.lyra.LanDiscovery
import local.tabletshare.lyra.LyraChannel
import local.tabletshare.lyra.PcSendRoute
import local.tabletshare.lyra.TransferProof

/** Capture the precise verified route displayed at the tap. A reminder or a
 * reconnect after the tap must never change what the user authorized. */
internal class PcReceiveChoice private constructor(
    val peer:LanDiscovery.Target, val channel:LyraChannel, val route:PcSendRoute
){
    companion object {
        fun forPeer(peer:LanDiscovery.Target):PcReceiveChoice? {
            val route=PeerLinks.route(peer) ?: return null
            val channel=TextSync.channels[peer.id] ?: return null
            return PcReceiveChoice(peer,channel,route)
        }
    }
    fun current()=route===PeerLinks.route(peer) && route.live() && TextSync.channels[peer.id]===channel
}

/** Choosing a source does not advertise nearby or subscribe to the clipboard.
 * Only a tap on a specific verified source starts a file-only grant. */
@Composable internal fun ReceiveSourceDialog(dismiss: () -> Unit, nearby: () -> Unit,
    initial: PcReceiveChoice? = null) {
    val context = LocalContext.current
    val clipboardPeers = PeerLinks.states.values.mapNotNull { state ->
        state.target.takeIf {
            state.online && PeerLinks.fileClipboardRoute(it) != null &&
                TextSync.channels[it.id]?.lanEndpoint() != null
        }
    }.sortedWith(compareByDescending<local.tabletshare.lyra.LanDiscovery.Target> { it.id in PeerLinks.reminders }.thenBy { it.name })
    val pcs=PeerLinks.states.values.mapNotNull { if(it.online)PcReceiveChoice.forPeer(it.target) else null }
    var owned by remember { mutableStateOf<TextSync.Grant?>(null) }
    var direct by remember { mutableStateOf<PcReceiveChoice?>(null) }
    var permissionFor by remember { mutableStateOf<PcReceiveChoice?>(null) }
    var receipts by remember { mutableStateOf(emptyList<TransferProof>()) }
    var note by remember { mutableStateOf("") }
    fun stop() {
        owned?.let { if (TextSync.current === it) TextSync.end(it.id) }
        owned = null
        direct = null
    }
    LifecycleResumeEffect(Unit) {
        onPauseOrDispose { stop() }
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){ ok ->
        val selected=permissionFor
        permissionFor=null
        note=when{
            !ok -> "未授权附近的设备，未开启直连接收。"
            selected==null || !selected.current() -> "电脑连接已变，请重新选择。"
            else -> {
                if(TextSync.current==null && PeerLinks.lanInbox==null && PeerLinks.synergy==null)
                    selected.channel.close()
                "已授权，电脑同步后请查看自动收件状态。"
            }
        }
    }
    fun native(pc:PcReceiveChoice) {
        when{
            !pc.current() -> note="电脑连接已变，请重新选择"
            QuickReceive.stopIntent()!=null -> note="正在收件，请先等待当前传输结束"
            TextSync.current!=null || PeerLinks.lanInbox!=null || PeerLinks.receiving || PeerLinks.synergy!=null ->
                note="请先停止其他收件或键鼠共享"
            !PcDirect.permitted(context) -> {permissionFor=pc;permission.launch(PcDirect.permission)}
            PcDirect.capabilities(context)==0 -> note="请检查 Wi-Fi 及系统直连支持"
            else -> {receipts=emptyList();note="";direct=pc}
        }
    }
    fun select(pc:LanDiscovery.Target) {
        val g = if (PeerLinks.fileClipboardRoute(pc)!=null && PeerLinks.lanInbox == null)
            TextSync.start(context, pc.id, false, true) else null
        if (g != null) { owned = g; note = "" }
        else note = "连接已变化或其他接收正在使用，请重新选择"
    }
    // Don't take over the automatic receiver just to show its status.
    LaunchedEffect(initial) {
        if(initial!=null){
            if(!initial.current())note="电脑连接已变，请重新选择"
            else if(!QuickReceive.pcAuto(context,initial.peer))native(initial)
        }
    }
    val grant = owned
    val selected = clipboardPeers.firstOrNull { it.id == grant?.id }
    if (grant != null) LaunchedEffect(grant, selected) {
        while (selected != null && TextSync.current === grant && TextSync.live(grant.id, grant.channel)) {
            delay(250)
        }
        if (owned === grant) {
            note = if (TextSync.current === grant) "接收已结束，请重新选择设备" else ""
            stop()
        }
    }
    AlertDialog(
        onDismissRequest = { stop(); dismiss() },
        title = { Text(if (direct!=null) "电脑原生互传" else if (grant == null) "选择文件来源" else "从"+(selected?.kind?:"设备")+"接收文件") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val source=direct
                if(source!=null){
                    Text(source.peer.name,color=deviceTextColor(),style=MaterialTheme.typography.titleMedium)
                    LanFileOffer(source,directMode=true){message,files->
                        direct=null;note=message;receipts=files
                    }
                }else if (grant == null) {
                    if(note.isNotEmpty())Text(note)
                    TransferProofs(receipts,received=true)
                    if(pcs.isNotEmpty()){
                        Text("电脑原生互传", color=deviceTextColor(),style=MaterialTheme.typography.titleMedium)
                        Text("在电脑右键文件 → 使用小米互传发送。不用复制文件；必要时仅建立临时直连。")
                        pcs.sortedByDescending{it.route===initial?.route}.forEach {pc ->
                            key("native",pc.route){
                                val automatic=QuickReceive.pcAuto(context,pc.peer)
                                if(automatic)Text(pc.peer.name+" · 自动收件已开启。平板亮屏解锁时，可关闭此页直接从电脑发送。")
                                Button(modifier=Modifier.fillMaxWidth(),onClick={native(pc)}){
                                    Text((if(automatic)"手动接收 · " else "电脑互传 · ")+pc.peer.name)
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                    Text("图片与文件剪贴板 · 局域网", color = deviceTextColor(), style = MaterialTheme.typography.titleMedium)
                    if (clipboardPeers.isEmpty()) {
                        Text("暂无在线来源，请先在设备中心连接手机、平板或电脑。")
                    } else {
                        Text(if(clipboardPeers.any { it.id in PeerLinks.reminders })
                            "点选有提醒的设备，再查看文件信息。确认前不会下载。"
                            else "点选设备，再到对端复制文件。手机需支持小米跨设备文件复制；文件管理器内的移动或粘贴不一定会触发。")
                        clipboardPeers.forEach { pc ->
                            key(pc.id) {
                                FilledTonalButton(modifier = Modifier.fillMaxWidth(), onClick = {
                                    select(pc)
                                }) {
                                    val count=PeerLinks.reminders[pc.id]?.item?.files
                                    Text(if(count==null)"从"+pc.kind+" · " + pc.name + " 接收" else pc.name+" · "+count+" 个文件待确认")
                                }
                            }
                        }
                    }
                    HorizontalDivider()
                    if(QuickReceive.enabled(androidx.compose.ui.platform.LocalContext.current)) {
                        Text("仅同账号设备",style=MaterialTheme.typography.titleMedium)
                        Text("亮屏解锁时，已验证的同账号电脑可直接右键发送，无需打开此页。电脑互传需要附近设备权限，剪贴板文件仍由你选择。")
                    }
                    Text("附近设备", style = MaterialTheme.typography.titleMedium)
                    Text("普通小米互传可能需要蓝牙和 Wi-Fi 直连。仅使用局域网时请选文件剪贴板，或用支持局域网的同账号设备主动发送。")
                    TextButton(onClick = nearby) { Text("打开附近设备接收") }
                } else if (selected != null && TextSync.current === grant) {
                    Text(selected.name, color = deviceTextColor(), style = MaterialTheme.typography.titleMedium)
                    ClipboardFilesPanel(grant)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { stop(); dismiss() }) { Text(if (grant == null && direct==null) "取消" else "关闭") }
        }
    )
}
