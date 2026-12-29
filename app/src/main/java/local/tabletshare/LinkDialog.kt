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
internal fun openPeerDesktop(context:android.content.Context,peer:LanDiscovery.Target,route:local.tabletshare.lyra.PcSendRoute){
    if(PeerLinks.shareRoute(peer)!==route)return
    when(peer.type){
        1 -> context.startActivity(android.content.Intent(context,DesktopActivity::class.java).putExtra("phoneRoute",route.token()))
        2 -> context.startActivity(android.content.Intent(context,TabletDesktopActivity::class.java).putExtra("route",route.token()))
    }
}

@Composable private fun BackgroundPcControls(peer:LanDiscovery.Target,full:String){
    val c=LocalContext.current
    val display=AutoLinks.displayAllowed(c,peer,full)
    val keys=AutoLinks.keyboardAllowed(c,peer,full)
    val visible=AutoLinks.showPcActions(c,peer.id,full)
    val receive=QuickReceive.enabled(c)
    val idle=GlobalKeyboard.current==null&&PeerLinks.synergy==null&&PeerLinks.request(peer)==null
    val ready=visible&&idle&&PcDirect.permitted(c)&&PcTextSync.notifications(c)&&PeerLinks.route(peer)!=null
    var more by remember(peer){mutableStateOf(false)}
    var overlay by remember{mutableStateOf(android.provider.Settings.canDrawOverlays(c))}
    androidx.lifecycle.compose.LifecycleResumeEffect(peer){
        overlay=android.provider.Settings.canDrawOverlays(c)
        onPauseOrDispose{}
    }
    HorizontalDivider()
    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
        Column(Modifier.weight(1f)){
            Text("后台接收电脑投屏",style=MaterialTheme.typography.titleMedium)
            Text(if(!display)"允许这台电脑发起镜像和扩展，亮屏解锁时自动打开。"
                else if(overlay)"在电脑管家直接选择镜像或扩展，离开画面即停止。"
                else "收到邀请时，点常驻通知显示画面。",style=MaterialTheme.typography.bodySmall)
        }
        Switch(checked=display,enabled=display||ready,onCheckedChange={AutoLinks.display(c,peer,full,it)})
    }
    if(!visible)Text("请先在键鼠共享中显示电脑端协同入口。")
    else if(!PcDirect.permitted(c)||!PcTextSync.notifications(c))Text("需要附近设备和通知权限。")
    if(display&&!overlay)TextButton(onClick={
        runCatching{c.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            android.net.Uri.parse("package:"+c.packageName)))}
    }){Text("允许自动打开画面")}
    TextButton(onClick={more=!more}){
        Text(if(more)"收起后台设置" else "后台设置 · 键鼠"+(if(keys)"已开" else "已关")+" · 自动收件"+(if(receive)"已开" else "已关"))
    }
    if(more){
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            Text("允许这台电脑发起全局键鼠共享",Modifier.weight(1f))
            Switch(checked=keys,enabled=keys||ready,onCheckedChange={AutoLinks.keyboard(c,peer,full,it)})
        }
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            Text("自动收件 · 所有已验证的同账号设备",Modifier.weight(1f))
            Switch(checked=receive,onCheckedChange={QuickReceive.set(c,it)})
        }
        Text("仅亮屏解锁时接入，按需临时直连。键鼠使用已授权的系统 HID，投屏不授予键鼠控制。可在通知中停止。",style=MaterialTheme.typography.bodySmall)
        if(display&&keys)Text("电脑发起时优先使用直连，以区分投屏与键鼠。",style=MaterialTheme.typography.bodySmall)
    }
}

@Composable internal fun LinkDialog(
    target: LanDiscovery.Target, name:String, ready:Boolean, checked:Boolean,
    account:()->Unit, dismiss:()->Unit, initial:HubPage=HubPage.HOME
) = key(target) {
    val context=LocalContext.current
    val state=PeerLinks.states[target.id]?.takeIf{it.target===target}
    val active=state?.active==true
    val linked=state?.online==true && PeerLinks.pinned(target)!=null
    val binding=AutoLinks.entries(context)[target.id]
    val remembered=linked && binding!=null && binding=="${target.type}:"+PeerLinks.pinned(target)
    val auto=AutoLinks.enabled(context)
    val phone=target.type==1
    val pc=target.type==4||target.type==14||target.type==21
    val route=if(linked)PeerLinks.shareRoute(target) else null
    val incoming=if(pc&&linked)PeerLinks.request(target) else null
    val current=GlobalKeyboard.current?.takeIf{it.peer===target}
    val keys=current!=null&&!current.displaying
    val full=if(pc&&remembered)PeerLinks.pinned(target) else null
    val standby=full!=null&&AutoLinks.displayAllowed(context,target,full)
    val clipboard=TextSync.current?.id==target.id
    val power=if(linked&&!pc)CenterPanelState.power(target) else null
    var confirm by remember(linked,binding){mutableStateOf(false)}
    var page by remember(linked){mutableStateOf(when{
        !linked -> HubPage.HOME
        clipboard -> HubPage.CLIP
        initial==HubPage.MANAGE -> HubPage.MANAGE
        initial==HubPage.FILES -> HubPage.FILES
        pc && (incoming!=null || initial==HubPage.KEYS) -> HubPage.KEYS
        else -> HubPage.HOME
    })}
    fun back(){if(page==HubPage.HOME)dismiss() else page=HubPage.HOME}
    fun openRelay(notices:Boolean){
        if(route==null||PeerLinks.shareRoute(target)!==route)return
        context.startActivity(android.content.Intent(context,PhoneRelayActivity::class.java)
            .putExtra("phoneRoute",route.token()).putExtra("showNotices",notices))
    }
    DeviceSheet(target.name,target.kind,target.type,linked,active&&!linked,power,page,
        back={back()},close=dismiss,manage={page=HubPage.MANAGE}){
        if(!linked){
            val notify=context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
            Text(when{
                !checked -> "正在检查小米账号…"
                !ready -> "请先登录相同的小米账号，完成设备认证。"
                state!=null -> state.message
                else -> "连接前会验证双方账号。连接不会自动发送文件或启动投屏。"
            })
            if(ready&&auto)Text("验证成功后将自动重连，可随时暂停。",style=MaterialTheme.typography.bodyMedium)
            if(!notify&&ready)Text("通知未开启，可在跨端智联中断开。")
            if(!active)Button(enabled=checked,modifier=Modifier.fillMaxWidth(),onClick={
                if(!ready)account() else PeerLinks.open(context,target,name)
            }){Text(when{!ready->"小米账号";state!=null->"重试";else->"连接设备"})}
            if(active)TextButton(onClick={confirm=true}){Text(if(binding==null)"断开" else "断开并忘记设备")}
        }else when(page){
            HubPage.HOME -> {
                val media=mediaAvailable(context)
                if(FindPad.playing)Button(onClick={FindPad.stop()}){Text("停止本机响铃")}
                if(route==null)Text("正在准备局域网连接…",style=MaterialTheme.typography.bodyMedium)
                DeviceTools {
                    if(pc){
                        val blocked=when{
                            incoming!=null -> "请先处理键鼠请求"
                            GlobalKeyboard.current!=null -> "请先结束键鼠共享"
                            PeerLinks.synergy!=null||PeerLinks.receiving||PeerLinks.lanInbox!=null||TextSync.current!=null -> "其他协同任务正在使用连接"
                            else -> null
                        }
                        action(HubPage.DISPLAY,when{
                            current?.displaying==true->"投屏中 · 点按结束"
                            blocked!=null->blocked
                            standby->"电脑可发起 · 点按手动等待"
                            else->"将电脑画面显示到平板"
                        },enabled=current?.displaying==true||blocked==null&&route!=null,active=current?.displaying==true){
                            if(current?.displaying==true){current.finish("已结束投屏");return@action}
                            if(route!=null&&PeerLinks.route(target)===route)
                                context.startActivity(android.content.Intent(context,local.tabletshare.lyra.PcDisplayActivity::class.java)
                                    .putExtra("route",route.token()))
                        }
                        action(HubPage.KEYS,when{incoming!=null->"电脑请求连接，点按查看";keys->"共享中 · 点按管理";full!=null&&AutoLinks.keyboardAllowed(context,target,full)->"已允许电脑发起";else->"用电脑键鼠操作平板"},
                            active=keys||incoming!=null){page=HubPage.KEYS}
                    }else{
                        if(!phone||media)action(HubPage.DESKTOP,if(phone)"在平板上使用手机" else "打开另一台平板的桌面",enabled=route!=null){
                            if(route!=null)openPeerDesktop(context,target,route)
                        }
                        action(HubPage.RELAY,enabled=route!=null){
                            if(phone)openRelay(false) else page=HubPage.RELAY
                        }
                    }
                    action(HubPage.FILES,if(pc&&QuickReceive.pcAuto(context,target))"已开启后台自动收件" else "发送文件与接收设置"){page=HubPage.FILES}
                    val clipOn=PeerLinks.pinned(target)?.let{ AutoLinks.backgroundText(context,target,it) }==true
                    action(HubPage.CLIP,when{
                        PcTextSync.current?.members?.get(target.id)?.out?.ready==true -> "双向同步文字"
                        PcTextSync.current?.members?.get(target.id)?.ready==true -> "正在后台接收文字"
                        clipOn -> "已开启 · 等待恢复"
                        else -> "后台接收文字与文件提醒"
                    },active=clipOn){page=HubPage.CLIP}
                    if(phone){
                        val watch=PhoneNoticeWatch.summary(target)
                        action(HubPage.NOTICES,watch?:"选择应用，接收手机通知提醒",enabled=route!=null,active=watch!=null){page=HubPage.NOTICES}
                    }
                    if(remembered) action(HubPage.FIND,if(pc)"允许电脑查找本平板" else "电量与查找权限"){page=HubPage.FIND}
                    action(HubPage.MANAGE){page=HubPage.MANAGE}
                }
                if(full!=null)BackgroundPcControls(target,full)
            }
            HubPage.MANAGE -> {
                Text(target.name,style=MaterialTheme.typography.titleMedium)
                if(remembered&&binding!=null){
                    val pinned=AutoLinks.favorite(context,target.id,binding)
                    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                        Text("置顶设备",Modifier.weight(1f))
                        Switch(checked=pinned,onCheckedChange={on->
                            if(PeerLinks.pinned(target)!=null && on!=AutoLinks.favorite(context,target.id,binding))
                                AutoLinks.toggleFavorite(context,target.id,binding)
                        })
                    }
                    if(auto)Text("暂停会保留配对，撤销本设备的自动直连、投屏、键鼠和查找许可。",style=MaterialTheme.typography.bodySmall)
                    if(auto)OutlinedButton(onClick={
                        if(PeerLinks.pinned(target)!=null && AutoLinks.setPaused(context,target.id,binding,true))dismiss()
                    }){Text("暂停连接，保留配对")}
                }
                TextButton(onClick={confirm=true}){Text(if(binding==null)"断开连接" else "断开并忘记设备",color=MaterialTheme.colorScheme.error)}
            }
            HubPage.FIND -> if(remembered)CenterActions(target) else Text("设备绑定已变化，请返回设备中心。")
            HubPage.CLIP -> TextPanel(target.id)
            HubPage.FILES -> if(pc)ComputerTransferPanel(target) else HandheldTransferPanel(target,auto,binding)
            HubPage.KEYS -> if(pc)KeyboardPanel(target)
            HubPage.RELAY -> if(target.type==2)RelayPanel(target)
            HubPage.NOTICES -> if(phone&&route!=null)key(route){
                PhoneNoticePanel(target)
                TextButton(onClick={openRelay(true)}){Text("在应用接力中查看通知")}
            }else Text("手机连接已变化，请返回设备中心。")
            else -> Unit
        }
    }
    if(confirm)AlertDialog(onDismissRequest={confirm=false},
        title={Text(if(binding==null)"断开连接？" else "断开并忘记设备？")},
        text={Text(if(binding==null)"将结束与这台设备的连接。" else "将停止与 "+target.name+" 的连接，移除自动重连、置顶和提醒设置。")},
        confirmButton={TextButton(onClick={
            if(PeerLinks.states[target.id]?.target===target&&AutoLinks.entries(context)[target.id]==binding)
                PeerLinks.disconnect(context,target.id)
            confirm=false;dismiss()
        }){Text(if(binding==null)"断开" else "断开并忘记")}},
        dismissButton={TextButton(onClick={confirm=false}){Text("取消")}})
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
