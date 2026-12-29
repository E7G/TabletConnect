// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import local.tabletshare.lyra.LanDiscovery
import local.tabletshare.lyra.PcSendRoute
import local.tabletshare.ui.*

private data class Recipient(val target:LanDiscovery.Target, val route:PcSendRoute, val favorite:Boolean)

@Composable internal fun SendPanel(
    selected:LanDiscovery.Target?, count:Int, discovered:List<LanDiscovery.Target>,
    requested:Boolean, scanning:Boolean, failed:Boolean, choose:(Boolean)->Unit,
    select:(LanDiscovery.Target,PcSendRoute?)->Unit, findNearby:()->Unit
){
    val context=LocalContext.current
    val saved=AutoLinks.entries(context)
    val connected=if(selected!=null) emptyList() else PeerLinks.states.values.mapNotNull { state ->
        val peer=state.target
        val route=PeerLinks.shareRoute(peer) ?: return@mapNotNull null
        val binding=saved[peer.id]
        val favorite=binding!=null && binding==peer.type.toString()+":"+PeerLinks.pinned(peer)
            && AutoLinks.favorite(context,peer.id,binding)
        Recipient(peer,route,favorite)
    }.sortedWith(compareByDescending<Recipient>{it.favorite}.thenBy{it.target.name}.thenBy{it.target.id})
    val nearby=discovered.filter { peer ->
        SendPicker.nearby(peer.type,selected!=null,peer.id in saved,PeerLinks.states[peer.id]?.online==true)
    }
    PageContent(maxPageWidth=1040) {
        Card(insideMargin=PaddingValues(20.dp)){
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                if(selected!=null)DeviceArt(selected.type,Modifier.size(64.dp))
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)){
                    Text(when{
                        selected!=null -> "发送给 "+selected.name
                        count>0 -> "已选择 $count 个文件"
                        else -> "选择要发送的文件"
                    },fontSize=21.sp,fontWeight=FontWeight.SemiBold)
                    Note(when{
                        selected!=null && count>0 -> "已选择 $count 个文件 · 确认后才会发送"
                        selected!=null -> "已同步 · "+selected.kind+" · 选好文件后核对发送"
                        count>0 -> "选择接收方，核对文件后再发送"
                        else -> "照片、视频和文件都支持多选，最多 256 项"
                    })
                }
            }
            if(count==0){
                Spacer(Modifier.height(16.dp))
                BoxWithConstraints(Modifier.fillMaxWidth()){
                    if(HubLayout.pairedActions(maxWidth.value,LocalDensity.current.fontScale)){
                        Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
                            ActionButton("从图库选择",true,modifier=Modifier.weight(1f)){choose(true)}
                            ActionButton("从文件选择",modifier=Modifier.weight(1f)){choose(false)}
                        }
                    }else Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                        ActionButton("从图库选择",true,modifier=Modifier.fillMaxWidth()){choose(true)}
                        ActionButton("从文件选择",modifier=Modifier.fillMaxWidth()){choose(false)}
                    }
                }
            }else if(selected!=null){
                val route=PeerLinks.shareRoute(selected)
                Spacer(Modifier.height(16.dp))
                ActionButton("核对并发送",true,enabled=route!=null,modifier=Modifier.fillMaxWidth()){
                    if(route!=null) select(selected,route)
                }
            }
        }
        if(selected!=null)return@PageContent
        if(connected.isNotEmpty()){
            Text("已同步设备",fontSize=18.sp,fontWeight=FontWeight.SemiBold)
            BoxWithConstraints(Modifier.fillMaxWidth()){
                val columns=HubLayout.columns(maxWidth.value,LocalDensity.current.fontScale,connected.size)
                Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
                    connected.chunked(columns).forEach { row ->
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(10.dp)){
                            row.forEach { entry -> key(entry.route){
                                val peer=entry.target
                                ActionRow(peer.name,(if(entry.favorite)"置顶 · " else "")+peer.kind+
                                    (if(count==0)" · 选文件" else " · 核对发送"),
                                    modifier=Modifier.weight(1f).fillMaxHeight(),
                                    leading={DeviceArt(peer.type,Modifier.size(48.dp))}){select(peer,entry.route)}
                            } }
                            repeat(columns-row.size){Spacer(Modifier.weight(1f))}
                        }
                    }
                }
            }
        }else Note("同账号设备同步后会出现在这里。可先选文件，再查找附近手机。")
        if(count==0)return@PageContent
        if(requested){
            Text("附近手机",fontSize=18.sp,fontWeight=FontWeight.SemiBold)
            Note(when {
                failed -> "查找已中断，请检查局域网权限后重试。"
                nearby.isNotEmpty() -> "未验证同账号，请先确认对方设备。"
                scanning -> "正在同一 WLAN 查找其他手机…"
                discovered.any { it.id in saved && PeerLinks.states[it.id]?.online!=true } ->
                    "已配对的手机需要先恢复同步，请返回设备中心查看。"
                else -> "未发现其他手机，请在对方设备开启小米互传。"
            })
            nearby.forEach { peer -> key(peer) {
                ActionRow(peer.name,"附近手机 · 未验证同账号",leading={DeviceArt(1,Modifier.size(48.dp))}){
                    select(peer,null)
                }
            } }
        }
        if(!scanning) ActionButton(if(requested)"重新查找附近手机" else "查找附近手机",
            modifier=Modifier.fillMaxWidth(),action=findNearby)
    }
}
