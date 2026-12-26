// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import local.tabletshare.lyra.LanDiscovery

// Device labels can sit inside gradients, surfaces or dialogs, each with
// different inherited content colors. Keep button foregrounds theme-managed.
@Composable
internal fun deviceTextColor(light: Color = Color.Unspecified): Color =
    if (isSystemInDarkTheme()) Color.White else light

private data class DeviceCard(
    val id:String, val label:String, val kind:String, val type:Int, val status:String,
    val target:LanDiscovery.Target?, val saved:String?, val online:Boolean,
    val favorite:Boolean, val pending:Boolean
)

@Composable private fun DeviceMark(type:Int,online:Boolean) {
    val ink=if(online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Box(Modifier.size(42.dp).background(ink.copy(alpha=.11f),CircleShape),contentAlignment=Alignment.Center) {
        Canvas(Modifier.size(26.dp)){
            val u=size.width/26f
            fun lineAt(x:Float,end:Float,y:Float){
                drawLine(ink,Offset(u*x,u*y),Offset(u*end,u*y),1.6f*u,StrokeCap.Round)
            }
            if(type==4 || type==14 || type==21){
                drawRoundRect(ink,Offset(3*u,4.5f*u),Size(20*u,14*u),CornerRadius(2*u),style=Stroke(1.6f*u))
                lineAt(1.5f,24.5f,21.5f)
            }else{
                val left=if(type==1)6.5f else 4f
                drawRoundRect(ink,Offset(left*u,2*u),Size((26-2*left)*u,22*u),CornerRadius(3*u),style=Stroke(1.6f*u))
                lineAt(11f,15f,20.8f)
            }
        }
    }
}

@Composable internal fun DeviceCards(
    devices:List<LanDiscovery.Target>,waiting:Map<String,String>,
    relay:(LanDiscovery.Target,String?)->Unit,
    open:(LanDiscovery.Target)->Unit, connect:(LanDiscovery.Target)->Unit, receive:(PcReceiveChoice)->Unit, send:()->Unit
) {
    val context=LocalContext.current
    val saved=AutoLinks.entries(context)
    val auto=AutoLinks.enabled(context)
    val rows=devices.map { peer ->
        val view=PeerLinks.states[peer.id]
        val online=view?.online==true && PeerLinks.pinned(peer)!=null
        val known=saved[peer.id]?.takeIf { online && it==peer.type.toString()+":"+PeerLinks.pinned(peer) }
        val status=when{
            online && PeerLinks.request(peer)!=null -> "键鼠请求 · 点按查看"
            online -> "已同步"
            view?.active==true -> "连接中"
            view!=null -> "已断开"
            saved[peer.id]?.startsWith(peer.type.toString()+":")==true -> if(auto)"等待重连" else "已记住"
            peer.type in listOf(1,2,4,14,21) -> "附近设备"
            else -> "仅发现"
        }
        DeviceCard(peer.id,peer.name,peer.kind,peer.type,status,peer,known,online,
            known!=null && AutoLinks.favorite(context,peer.id,known),online && peer.id in PeerLinks.reminders)
    } + waiting.map { (id,binding) ->
        val type=binding.substringBefore(':').toInt()
        DeviceCard(id,AutoLinks.alias(context,id),when(type){1->"手机";2->"平板";else->"电脑"},type,
            when {AutoLinks.paused(context,id,binding)->"已暂停 · 保留配对";auto->"等待上线 · 自动重连";else->"已记住 · 自动重连已关闭"},null,binding,false,AutoLinks.favorite(context,id,binding),false)
    }
    if(rows.isEmpty())return
    val sorted=rows.sortedWith(compareByDescending<DeviceCard>{it.pending}
        .thenByDescending{it.favorite}.thenByDescending{it.online}.thenBy{it.label}.thenBy{it.id})
    var savedPhone by remember { mutableStateOf<DeviceCard?>(null) }
    savedPhone?.let { card ->
        SavedPhoneRelay(card.id,requireNotNull(card.saved),relay){savedPhone=null}
    }
    var manage by remember { mutableStateOf<String?>(null) }
    val offline=rows.firstOrNull { it.id==manage && it.target==null }
    if(offline!=null) key(offline.id,offline.saved) {
        var forget by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest={manage=null},
            title={Text(if(forget)"忘记这台设备？" else offline.label, color=deviceTextColor())},
            text={
                Column{
                    Text(if(forget)"将清除此设备的自动重连、置顶和提醒设置，不删除已接收文件。"
                        else if(!auto)"自动重连已关闭。可在设置里重新开启。"
                        else if(offline.saved!=null && AutoLinks.paused(context,offline.id,offline.saved))
                            "设备已暂停，恢复时会重新查找并验证同账号身份。"
                        else "设备当前离线。在同一局域网上线后将自动验证身份并重连。")
                    if(!forget)TextButton(onClick={forget=true}){Text("忘记设备")}
                }
            },
            confirmButton={
                TextButton(onClick={
                    if(offline.saved!=null && AutoLinks.entries(context)[offline.id]==offline.saved &&
                        PeerLinks.states[offline.id]?.active!=true) {
                        if(forget)PeerLinks.disconnect(context,offline.id)
                        else AutoLinks.toggleFavorite(context,offline.id,offline.saved)
                    }
                    manage=null
                }){Text(if(forget)"确认忘记" else if(offline.favorite)"取消置顶" else "置顶设备")}
            },
            dismissButton={TextButton(onClick={manage=null}){Text("取消")}}
        )
    }else if(manage!=null)LaunchedEffect(manage){manage=null}
    val dark=isSystemInDarkTheme()
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top=12.dp,bottom=8.dp)){
        val columns=if(maxWidth>=584.dp && LocalDensity.current.fontScale<=1.25f)2 else 1
        Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
            sorted.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    row.forEach { card -> key(card.id) {
                        val peer=card.target
                        val pc=if(peer!=null && card.online)PcReceiveChoice.forPeer(peer) else null
                        val shape=RoundedCornerShape(22.dp)
                        val details:()->Unit={if(peer==null)manage=card.id else open(peer)}
                        Column(Modifier.weight(1f).fillMaxHeight().clip(shape)
                            .background(if(dark)Color(0xff182336) else Color.White.copy(alpha=.86f))
                            .clickable(enabled=card.type in listOf(1,2,4,14,21),onClickLabel="设备详情",onClick=details)
                            .padding(14.dp)){
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                DeviceMark(card.type,card.online)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(card.kind+" · "+card.label, color=deviceTextColor(), maxLines=1,overflow=TextOverflow.Ellipsis,
                                        fontSize=16.sp,fontWeight=FontWeight.Medium)
                                    Row(verticalAlignment=Alignment.CenterVertically) {
                                        if(card.online) {
                                            Spacer(Modifier.size(7.dp).background(if(dark)Color(0xff58dea0) else Color(0xff158454),CircleShape))
                                            Spacer(Modifier.width(6.dp))
                                        }
                                        val charge=if(card.online&&peer!=null)CenterPanelState.power(peer) else null
                                        Text(if(card.pending)"文件待确认" else charge?.label?:card.status,
                                            color=deviceTextColor(if(card.online) MaterialTheme.colorScheme.primary
                                                else MaterialTheme.colorScheme.onSurfaceVariant),
                                            fontSize=13.sp)
                                    }
                                }
                                if(card.favorite)Text("已置顶",color=deviceTextColor(MaterialTheme.colorScheme.primary),fontSize=12.sp)
                                Text(" ›",color=MaterialTheme.colorScheme.onSurfaceVariant,fontSize=23.sp)
                            }
                            Spacer(Modifier.weight(1f))
                            val hint=if(pc!=null)PeerLinks.reminders[card.id] else null
                            if(hint!=null && pc!=null && hint.channel===pc.channel){
                                TextButton(onClick={
                                    if(pc.current() && PeerLinks.reminders[card.id]===hint){
                                        context.startActivity(android.content.Intent(context,FileNoticeActivity::class.java)
                                            .setIdentifier(hint.token))
                                    }
                                }){Text(if(hint.item.imageCode>=0)"查看剪贴板图片" else "查看剪贴板文件 · "+hint.item.files+" 个")}
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                if(pc!=null){
                                    Button(modifier=Modifier.weight(1f),contentPadding=PaddingValues(horizontal=6.dp),
                                        onClick={TransferActivity.forPeer(context,pc.peer)}){Text("发送到电脑")}
                                    val automatic=QuickReceive.pcAuto(context,pc.peer)
                                    FilledTonalButton(modifier=Modifier.weight(1f),contentPadding=PaddingValues(horizontal=6.dp),
                                        enabled=QuickReceive.cancelAction==null,
                                        onClick={receive(pc)}){Text(if(automatic)"收件方式" else "直连接收")}
                                }else if(peer==null) {
                                    val binding=card.saved
                                    if(auto && binding!=null && AutoLinks.paused(context,card.id,binding)){
                                        FilledTonalButton(onClick={
                                            if(context.needsLan())android.widget.Toast.makeText(context,"请先在设置中允许局域网访问",android.widget.Toast.LENGTH_SHORT).show()
                                            else AutoLinks.setPaused(context,card.id,binding,false)
                                        }){Text("恢复连接")}
                                    }else TextButton(onClick=details){Text("管理设备")}
                                }else if(card.type in listOf(1,2,4,14,21)) {
                                    val busy=PeerLinks.states[peer.id]?.active==true
                                    if(!busy) FilledTonalButton(onClick={connect(peer)}){
                                        Text(if(saved[peer.id]!=null)"重新连接" else "连接")
                                    } else TextButton(onClick=details){Text(if(card.online)"设备详情" else "连接中…")}
                                    if(card.online && PeerLinks.shareRoute(peer)!=null)
                                        FilledTonalButton(onClick={TransferActivity.forPeer(context,peer)}){Text("发文件")}
                                    else if(card.type==1 && !busy)TextButton(onClick=send){Text("发文件")}
                                }
                            }
                            if(peer==null && card.type==1 && card.saved!=null &&
                                AutoLinks.automatic(context)[card.id]==card.saved){
                                FilledTonalButton(modifier=Modifier.fillMaxWidth(),onClick={savedPhone=card}){
                                    Text("应用接力")
                                }
                            }else if(peer!=null && card.type==1){
                                val token=PeerLinks.shareRoute(peer)?.token()
                                val watching=PhoneRelayWatch.active(token)
                                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                    FilledTonalButton(
                                        modifier=Modifier.weight(1f),
                                        enabled=token!=null || PeerLinks.states[peer.id]?.active!=true,
                                        onClick={relay(peer,token)}
                                    ){Text(if(watching)"返回接力" else if(token!=null)"应用接力" else "连接后接力")}
                                    if(watching)TextButton(onClick={PhoneRelayWatch.stopFor(token)}){Text("停止等待")}
                                }
                            }
                        }
                    } }
                    if(row.size<columns)Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}
