// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.NotificationManager
import androidx.compose.foundation.layout.*
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import local.tabletshare.lyra.LanDiscovery

@Composable internal fun LinkDialog(
    target: LanDiscovery.Target, name: String, ready: Boolean, checked: Boolean,
    account: () -> Unit, dismiss: () -> Unit
) {
    val context = LocalContext.current
    val state = PeerLinks.states[target.id]
    val active = state?.active == true
    val auto = AutoLinks.enabled(context)
    val binding=AutoLinks.entries(context)[target.id]
    val remembered=binding!=null
    val linked = state?.online == true
    var confirmDisconnect by remember(target.id){ mutableStateOf(false) }
    if(confirmDisconnect)AlertDialog(
        onDismissRequest={confirmDisconnect=false},
        title={Text("断开并忘记设备？")},
        text={Text("将停止与 "+target.name+" 的连接，移除自动重连、置顶和提醒设置。")},
        confirmButton={TextButton(onClick={
            if(PeerLinks.states[target.id]?.target===target)PeerLinks.disconnect(context,target.id)
            confirmDisconnect=false
            dismiss()
        }){Text("断开并忘记")}},
        dismissButton={TextButton(onClick={confirmDisconnect=false}){Text("取消")}}
    )
    val notify = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (linked) target.kind + "已同步" else "连接" + target.kind, color = deviceTextColor()) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(target.name + "\n\n" + when {
                !checked -> "正在检查设备证书…"
                !ready -> "请先扫码登录同一小米账号，并完成设备证书申请。"
                state != null -> state.message
                else -> "验证同一小米账号，交换设备名称与连接信息，并在后台保持连接。不会自动发送文件或投屏。"
            } + (if (ready && auto && !linked) "\n\n验证成功后断线、重启自动重连。可暂停连接，保留配对。" else "") + if (!notify && ready && !linked) "\n\n通知未开启，可在跨端智联中断开。" else "",
                color = deviceTextColor())
            if(linked && binding!=null && binding==target.type.toString()+":"+PeerLinks.pinned(target)) {
                key(target){ CenterActions(target) }
                Row {
                    TextButton(onClick={
                        if(PeerLinks.pinned(target)!=null)AutoLinks.toggleFavorite(context,target.id,binding)
                    }){Text(if(AutoLinks.favorite(context,target.id,binding))"取消置顶" else "置顶设备")}
                    if(auto) TextButton(onClick={
                        if(PeerLinks.pinned(target)!=null &&
                           AutoLinks.setPaused(context,target.id,binding,true))dismiss()
                    }){Text("暂停连接")}
                }
            }
            if (linked && state.target.type in listOf(4,14,21)) {
                key(state.target) {
                    val incoming=PeerLinks.request(state.target)
                    FilledTonalButton(onClick={
                        PeerLinks.route(state.target)?.let { route ->
                            context.startActivity(android.content.Intent(context,local.tabletshare.lyra.PcDisplayActivity::class.java)
                                .putExtra("route",route.token()))
                        }
                    },enabled=PeerLinks.route(state.target)!=null && GlobalKeyboard.current==null &&
                        PeerLinks.synergy==null && !PeerLinks.receiving && PeerLinks.lanInbox==null &&
                        TextSync.current==null && incoming==null) { Text("电脑扩展屏 / 镜像") }
                    if(GlobalKeyboard.current!=null)Text("请先结束键鼠共享，再接收电脑画面。")
                    var tab by remember{mutableIntStateOf(if(incoming!=null||GlobalKeyboard.current?.peer===state.target)2 else 0)}
                    val grant=TextSync.current?.takeIf{it.id==target.id}
                    LaunchedEffect(grant){if(grant!=null)tab=0}
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        listOf("剪贴板","互传",if(incoming!=null)"键鼠请求" else "键鼠共享").forEachIndexed { i,title ->
                            FilterChip(selected=tab==i,onClick={tab=i},label={Text(title)},
                                enabled=grant==null || i==0)
                        }
                    }
                    when(tab){
                        0 -> TextPanel(state.target.id)
                        1 -> ComputerTransferPanel(state.target)
                        else -> KeyboardPanel(state.target)
                    }
                }
            }else if(linked && state.target.type==2) {
                key(state.target) {
                    var tab by remember { mutableIntStateOf(0) }
                    val busy=TextSync.current?.id==state.target.id
                    LaunchedEffect(busy){ if(busy)tab=0 }
                    Row(horizontalArrangement=Arrangement.spacedBy(5.dp)){
                        listOf("剪贴板","互传","应用接力").forEachIndexed { i,title ->
                            FilterChip(selected=tab==i,onClick={tab=i},label={Text(title)},enabled=!busy||i==0)
                        }
                    }
                    when(tab){
                        0 -> TextPanel(state.target.id)
                        1 -> HandheldTransferPanel(state.target,auto,binding)
                        else -> RelayPanel(state.target)
                    }
                    AssistChip(enabled=!busy,onClick={
                        PeerLinks.shareRoute(state.target)?.let { route ->
                            context.startActivity(android.content.Intent(context,TabletDesktopActivity::class.java)
                                .putExtra("route",route.token()))
                        }
                    },label={Text("妙享桌面")})
                }
            }else if(linked){
                if(state.target.type==1){
                    val route=PeerLinks.shareRoute(state.target)
                    HandheldTransferPanel(state.target,auto,binding)
                    fun openPhone(screen:Class<*>){
                        if(route!=null&&PeerLinks.shareRoute(state.target)===route)
                            context.startActivity(android.content.Intent(context,screen).putExtra("phoneRoute",route.token()))
                    }
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Button(enabled=route!=null,onClick={openPhone(PhoneRelayActivity::class.java)}){Text("应用接力")}
                        if(mediaAvailable(context))OutlinedButton(enabled=route!=null,
                            onClick={openPhone(DesktopActivity::class.java)}){Text("妙享桌面")}
                    }
                    Text("进入接力页后接收手机当前应用或网页，点选后打开。",color=deviceTextColor(),
                        style=MaterialTheme.typography.bodySmall)
                    OutlinedButton(enabled=route!=null,onClick={
                        if(route!=null&&PeerLinks.shareRoute(state.target)===route)
                            context.startActivity(android.content.Intent(context,PhoneRelayActivity::class.java)
                                .putExtra("phoneRoute",route.token()).putExtra("showNotices",true))
                    }){Text("手机通知 · 接力期间")}
                }
                TextPanel(target.id)
            }
            }
        },
        confirmButton = {
            TextButton(enabled = checked, onClick = {
                if (active) dismiss() else if (!ready) account() else PeerLinks.open(context,target,name)
            }) { Text(when { active -> "返回设备中心"; !ready -> "小米账号"; state != null -> "重试"; else -> "连接并保持" }) }
        },
        dismissButton = { TextButton(onClick = {
            if (active || remembered)confirmDisconnect=true else dismiss()
        }) { Text(if (remembered) "忘记设备" else if(active) "断开" else "取消") } }
    )
}

@Composable private fun HandheldTransferPanel(target:LanDiscovery.Target,auto:Boolean,binding:String?){
    val context=LocalContext.current
    val kind=if(target.type==2)"平板" else "手机"
    val route=PeerLinks.shareRoute(target)
    val full=PeerLinks.pinned(target)
    val receiving=QuickReceive.enabled(context)
    val fast=full!=null&&AutoLinks.handheldDirectEnabled(context,target,full)
    val nearby=PcDirect.permitted(context)
    Spacer(Modifier.height(8.dp))
    OutlinedCard(Modifier.fillMaxWidth()){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Text("小米互传",style=MaterialTheme.typography.titleMedium)
            Text(when {
                route==null -> "连接已变化，请重新选择${kind}。"
                !receiving -> "自动收件已关闭，可在互联设置中打开小米互传。"
                else -> "在对方设备选择文件 → 分享 → 小米互传 → 本机。保持平板亮屏解锁，收到后自动保存到 Download。"
            },style=MaterialTheme.typography.bodySmall)
            FilledTonalButton(modifier=Modifier.fillMaxWidth(),enabled=route!=null,onClick={
                if(route!=null&&PeerLinks.shareRoute(target)===route)
                    TransferActivity.forPeer(context,target)
            }){Text("发照片或文件到${kind}")}
            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                Text("允许这台${kind}临时直连",Modifier.weight(1f))
                Switch(checked=fast,enabled=TextSync.current?.id!=target.id&&route!=null&&full!=null&&(fast||(
                    nearby&&receiving&&auto&&binding=="${target.type}:$full")),onCheckedChange={on->
                    if(full!=null)AutoLinks.setHandheldDirect(context,target,full,on)
                })
            }
            Text(when {
                TextSync.current?.id==target.id -> "请先结束与这台设备的剪贴板会话。"
                !nearby -> "直连需要“附近的设备”权限。局域网收件不需要。"
                !auto||binding==null -> "开启自动重连并记住${kind}后才可授权直连。"
                else -> "切换时${kind}会重连，请在空闲时操作。仅当${kind}要求时临时直连，可能短暂影响 Wi-Fi。"
            },style=MaterialTheme.typography.bodySmall)
        }
    }
    Spacer(Modifier.height(8.dp))
}
