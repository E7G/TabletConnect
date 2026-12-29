// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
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
    mobile:(LanDiscovery.Target)->Unit,fromReminder:Boolean,initial: PcReceiveChoice? = null) {
    var tab by remember { mutableIntStateOf(if(fromReminder)1 else 0) }
    val handheld=PeerLinks.states.values.mapNotNull{ state->
        state.target.takeIf{ state.online && (it.type==1||it.type==2) && PeerLinks.shareRoute(it)!=null }
    }.sortedBy{it.name}
    val context = LocalContext.current
    val clipboardPeers = PeerLinks.states.values.mapNotNull { state ->
        state.target.takeIf {
            state.online && PeerLinks.clipboardRoute(it) != null &&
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
                if(TextSync.current==null && PeerLinks.lanInbox==null && PeerLinks.synergy==null &&
                    !PeerLinks.receiving && !QuickReceive.manualBlocked())
                    selected.channel.close()
                "已授权，电脑同步后请查看自动收件状态。"
            }
        }
    }
    fun native(pc:PcReceiveChoice) {
        when{
            !pc.current() -> note="电脑连接已变，请重新选择"
            QuickReceive.manualBlocked() -> note="正在处理传输，未切换收件方式。"
            TextSync.current!=null || PeerLinks.lanInbox!=null || PeerLinks.receiving || PeerLinks.synergy!=null ->
                note="请先停止其他收件或键鼠共享"
            !PcDirect.permitted(context) -> {permissionFor=pc;permission.launch(PcDirect.permission)}
            PcDirect.capabilities(context)==0 -> note="请检查 Wi-Fi 及系统直连支持"
            else -> {receipts=emptyList();note="";direct=pc}
        }
    }
    fun select(choice:TextSync.FileChoice) {
        val g=choice.claim(context)
        if (g != null) { owned = g; note = "" }
        else note = "连接或提醒已变化，请检查当前接收并重新选择"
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
    val showing=direct!=null || grant!=null
    androidx.compose.ui.window.Dialog(onDismissRequest={stop();dismiss()},
        properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)){
        Surface(modifier=Modifier.safeDrawingPadding().padding(12.dp).widthIn(max=558.dp)
            .fillMaxWidth().heightIn(max=760.dp),shape=RoundedCornerShape(26.dp),
            color=MaterialTheme.colorScheme.surface){
            Column(Modifier.padding(horizontal=18.dp,vertical=14.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text(when{direct!=null->"电脑直连接收";grant!=null->"文件剪贴板";else->"接收文件"},
                        Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                    TextButton(onClick={stop();dismiss()}){ Text("关闭") }
                }
                if(!showing)Row(Modifier.fillMaxWidth().padding(vertical=8.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh,RoundedCornerShape(18.dp))
                    .padding(4.dp).selectableGroup()){
                    listOf("小米互传","剪贴板","附近设备").forEachIndexed{i,label->
                        val chosen=tab==i
                        Box(Modifier.weight(1f).heightIn(min=48.dp).clip(RoundedCornerShape(15.dp))
                            .background(if(chosen)MaterialTheme.colorScheme.surfaceContainerLow else Color.Transparent)
                            .selectable(chosen,enabled=permissionFor==null,role=Role.Tab,onClick={
                                if(tab!=i){tab=i;note=""}
                            }).padding(vertical=6.dp),contentAlignment=Alignment.Center){
                            Text(label,color=if(chosen)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                style=MaterialTheme.typography.titleSmall)
                        }
                    }
                }
                key(tab,showing){
                    Column(Modifier.fillMaxWidth().weight(1f,fill=false).verticalScroll(rememberScrollState())
                        .padding(vertical=8.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                        val source=direct
                        if(source!=null){
                            Text(source.peer.name,style=MaterialTheme.typography.titleMedium)
                            LanFileOffer(source,directMode=true){message,files->
                                direct=null;note=message;receipts=files
                            }
                        }else if(grant!=null){
                            if(selected!=null&&TextSync.current===grant){
                                Text(selected.name,style=MaterialTheme.typography.titleMedium)
                                ClipboardFilesPanel(grant)
                            }
                        }else{
                            AutoReceiveCard(inDialog=true)
                            if(note.isNotEmpty())Text(note,color=MaterialTheme.colorScheme.primary)
                            when(tab){
                                0 -> {
                                    TransferProofs(receipts,received=true)
                                    val automatic=QuickReceive.enabled(context)
                                    Text(when{
                                        QuickReceive.inProgress -> "自动收件进行中，关闭此页不会中断。"
                                        !automatic -> "自动收件已关闭。可在互联设置打开“小米互传”，或手动接收电脑文件。"
                                        pcs.isEmpty()&&handheld.isEmpty() -> "还没有已同步的设备。请先在设备中心连接同账号的手机、平板或电脑。"
                                        else -> "保持本机亮屏解锁。电脑右键文件、手机或平板点分享，选择小米互传 → 本机。"
                                    },style=MaterialTheme.typography.bodyMedium)
                                    pcs.sortedByDescending{it.route===initial?.route}.forEach{pc->
                                        key(pc.route){
                                            val auto=QuickReceive.pcAuto(context,pc.peer)
                                            val help=when{
                                                auto -> "已开启自动收件，可关闭此页"
                                                !PcDirect.permitted(context) -> "直连需要附近设备权限"
                                                PcDirect.capabilities(context)==0 -> "请检查 Wi-Fi 和直连支持"
                                                else -> "请先手动接收，再从电脑发送"
                                            }
                                            ReceivePeer(pc.peer,help,if(auto)"手动接收" else "直连接收",
                                                permissionFor==null&&!QuickReceive.inProgress){native(pc)}
                                        }
                                    }
                                    handheld.forEach{peer->
                                        val route=PeerLinks.shareRoute(peer)?:return@forEach
                                        val pin=PeerLinks.pinned(peer)?:return@forEach
                                        val allowed=AutoLinks.handheldDirectEnabled(context,peer,pin)
                                        val help=when{
                                            !automatic -> "自动收件已关闭"
                                            !AutoLinks.centerBound(context,peer,pin) -> "仅局域网 · 直连需要记住设备"
                                            !allowed -> "仅局域网 · 对方可能要求直连"
                                            !PcDirect.permitted(context) -> "直连需要附近设备权限"
                                            PcDirect.capabilities(context)==0 -> "请检查 Wi-Fi 和直连支持"
                                            else -> "已允许按需直连，发完即断"
                                        }
                                        key(route){
                                            ReceivePeer(peer,help,"收件设置",QuickReceive.cancelAction==null){
                                                if(PeerLinks.shareRoute(peer)===route&&route.live()&&PeerLinks.pinned(peer)==pin)
                                                    mobile(peer)
                                                else note="连接已变化，请重新选择设备"
                                            }
                                        }
                                    }
                                }
                                1 -> {
                                    Text(when{
                                        clipboardPeers.isEmpty() -> "请先在设备中心连接支持文件剪贴板的设备。"
                                        clipboardPeers.any{it.id in PeerLinks.reminders} -> "点选有提醒的设备查看文件信息。确认前不会下载。"
                                        else -> "点选设备，再在对端复制文件。仅支持小米跨设备文件剪贴板。"
                                    },style=MaterialTheme.typography.bodyMedium)
                                    clipboardPeers.forEach{peer->
                                        val choice=TextSync.FileChoice(peer)
                                        val hint=choice.hint
                                        key(peer,hint){
                                            ReceivePeer(peer,when{
                                                hint==null->"等待对端复制文件"
                                                hint.item.imageCode>=0->"有图片待确认"
                                                else->"${hint.item.files} 个文件待确认"
                                            },if(hint==null)"选择" else "查看",true){
                                                select(choice)
                                            }
                                        }
                                    }
                                }
                                else -> {
                                    Text("接收附近设备通过小米互传发送的文件。可能使用蓝牙和 Wi-Fi 直连，未验证的发送方仍需确认。")
                                    Button(enabled=!QuickReceive.inProgress,onClick={
                                        if(QuickReceive.manualBlocked())note="请在当前传输结束后再开启附近接收" else nearby()
                                    },modifier=Modifier.fillMaxWidth()){Text("打开附近设备接收")}
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun ReceivePeer(peer:LanDiscovery.Target,help:String,action:String,enabled:Boolean,onClick:()->Unit){
    Surface(color=MaterialTheme.colorScheme.surfaceContainerLow,shape=RoundedCornerShape(18.dp)){
        Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically){
            DeviceArt(peer.type,Modifier.size(44.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)){
                Text(peer.name,style=MaterialTheme.typography.titleMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
                Text(help,color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick=onClick,enabled=enabled){Text(action)}
        }
    }
}
