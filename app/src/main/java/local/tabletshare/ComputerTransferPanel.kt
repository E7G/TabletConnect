// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.*
import local.tabletshare.account.CredentialStore
import local.tabletshare.account.PairingIdentity
import local.tabletshare.lyra.LanDiscovery
import local.tabletshare.lyra.AndroidSender
import local.tabletshare.lyra.LyraSender
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.UUID

internal fun computerIdentity(context: Context,peer: LanDiscovery.Target,pin:String):PairingIdentity {
    require(peer.type in listOf(1,2,4,14,21))
    val account=CredentialStore(context).load() ?: error("No account")
    return PairingIdentity(context,account,peer.id,peer.type).apply { requireFullId(pin) }
}

@Composable internal fun ComputerTransferPanel(peer:LanDiscovery.Target) {
    val context=LocalContext.current.applicationContext
    var receipts by remember(peer){ mutableStateOf(emptyList<local.tabletshare.lyra.TransferProof>()) }
    var mode by remember(peer) { mutableIntStateOf(0) }
    var incoming by remember(peer) { mutableStateOf<PcReceiveChoice?>(null) }
    val pc=PcReceiveChoice.forPeer(peer)
    var confirm by remember(peer) { mutableStateOf(false) }
    val automatic=QuickReceive.pcAuto(context,peer)
    var info by remember(peer,automatic) { mutableStateOf("") }
    LifecycleResumeEffect(peer) { onPauseOrDispose { mode=0;confirm=false } }
    if(confirm) AlertDialog(onDismissRequest={confirm=false},
        title={Text("发送测试文件？")},
        text={Text("向已验证的电脑 "+peer.name+" 发送一个自动生成的短文本文件。不读取平板已有文件。")},
        confirmButton={TextButton(onClick={confirm=false;mode=2}){Text("确认发送")}},
        dismissButton={TextButton(onClick={confirm=false}){Text("取消")}})
    if(mode==1||mode==2)LaunchedEffect(peer,mode){
        val pin=PeerLinks.pinned(peer)
        val ticket=PeerLinks.route(peer)
        val parent=TextSync.channels[peer.id]
        if(pin==null||ticket==null||parent==null){info="需要已验证的电脑";mode=0;return@LaunchedEffect}
        val probe=mode==1
        val transfer=AndroidSender.create(context){}
        transfer.requireSession { ticket.live() && TextSync.channels[peer.id]===parent && parent.lanEndpoint()!=null }
        // Keep the same synthetic fixture across retries and in-place builds.
        val prefs=context.getSharedPreferences("transfer_fixture",Context.MODE_PRIVATE)
        val id=if(probe) "00000000" else prefs.getString("marker",null)?.takeIf {
            it.matches(Regex("[0-9a-f]{8}"))
        } ?: UUID.randomUUID().toString().take(8).also { prefs.edit().putString("marker",it).apply() }
        val fileName="TC-OSS-CHECK-"+id+".txt"
        val bytes=("TC-OSS-CHECK-"+id+"\n").repeat(4).toByteArray()
        val digest=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
        val worker=async(Dispatchers.IO) {
            runCatching {
                runInterruptible {
                    val identity=computerIdentity(context,peer,pin)
                    if(probe)transfer.checkComputer(peer,identity)
                    else transfer.sendComputer(peer,listOf(FileTransfer.Source(fileName,"text/plain",
                        bytes.size.toLong()){ByteArrayInputStream(bytes)}),identity)
                }
            }
        }
        try {
            val result=withTimeoutOrNull(if(probe)30000L else 90000L){
                while(!worker.isCompleted){info="电脑互传 · "+transfer.computerStep();delay(250)}
                worker.await()
            }
            val code=Regex("（(-?[0-9]{1,10})）").find(result?.exceptionOrNull()?.message.orEmpty())?.groupValues?.get(1)
            info=when {
                transfer.delivery()==LyraSender.Delivery.DECLINED -> "电脑未接受邀请，未发送文件内容"
                transfer.delivery()==LyraSender.Delivery.AWAITING_RECEIPT -> "未收到最终回执，请先在电脑查看 "+fileName+"，避免重复发送"
                result==null -> "电脑互传超时 · "+transfer.computerStep()
                result.isFailure -> "电脑互传中断 · "+transfer.computerStep()+(if(code==null)"" else " · 状态 "+code)+(if(probe)"" else " · "+fileName)
                probe -> "电脑已完成 Express 握手，未发送文件"
                else -> "电脑已确认接收 "+fileName+" · SHA-256 "+digest
            }
        }finally{worker.cancel();transfer.close();mode=0}
    }
    HorizontalDivider(Modifier.padding(vertical=8.dp))
    Text("小米互传 · 电脑",style=MaterialTheme.typography.titleMedium)
    val nearby=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){ granted->
        val selected=incoming
        incoming=null
        if(granted && selected!=null && selected.current()){
            info="已授权，正在刷新电脑连接。同步后请查看自动收件状态。"
            if(PeerLinks.synergy==null && PeerLinks.lanInbox==null && !PeerLinks.receiving && TextSync.current==null && !QuickReceive.manualBlocked())
                selected.channel.close()
        }else info=if(granted)"电脑连接已变，请重新选择。" else "未授权附近的设备，仍可使用局域网接收。"
    }
    if(mode==3||mode==4){
        val source=incoming
        if(source==null)LaunchedEffect(peer){mode=0}
        else LanFileOffer(source,directMode=mode==4){message,items->info=message;receipts=items;incoming=null;mode=0}
        return
    }
    if(mode==0)AutoReceiveCard(inDialog=true)
    if(mode==0)Text(when{
        pc==null||!pc.current() -> "等待电脑同步，暂不能接收。"
        QuickReceive.inProgress -> "自动收件进行中，关闭此页不会中断。"
        TextSync.current!=null||PeerLinks.synergy!=null||PeerLinks.lanInbox!=null||PeerLinks.receiving ->
            "请先结束正在使用的收件或键鼠共享。"
        automatic -> "自动收件已开启。平板亮屏解锁时，在电脑右键文件 → 小米互传即可，无需打开此页。若没有响应，可改用手动接收。"
        !PcDirect.permitted(context) -> "电脑互传需要附近设备权限。点「电脑直连接收」授权，保持平板亮屏解锁。"
        else -> "未开启电脑自动收件。请先点「电脑直连接收」，再在电脑右键文件 → 小米互传。"
    },style=MaterialTheme.typography.bodyMedium)
    if(mode==0)Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
        FilledTonalButton(onClick={TransferActivity.forPeer(context,peer)}) { Text("发送到电脑") }
        Button(enabled=TextSync.current==null&&PeerLinks.synergy==null&&!QuickReceive.inProgress,onClick={
            when{
                pc==null || !pc.current() -> info="等待电脑完成验证"
                QuickReceive.manualBlocked() -> info="已有传输任务，未切换收件方式。"
                !PcDirect.permitted(context) -> {incoming=pc;nearby.launch(PcDirect.permission)}
                PcDirect.capabilities(context)==0 -> info="请检查 Wi-Fi 及系统直连支持"
                else -> {receipts=emptyList();incoming=pc;mode=4}
            }
        }) { Text(if(automatic)"手动接收" else "电脑直连接收") }
    }
    if(info.isNotEmpty())Text(info,style=MaterialTheme.typography.bodyMedium)
    TransferProofs(receipts,received=true)
    var diagnostics by remember(peer){mutableStateOf(false)}
    if(mode==0)TextButton(onClick={diagnostics=!diagnostics}){
        Text(if(diagnostics)"收起互传诊断" else "更多接收方式与诊断")
    }
    if(diagnostics||mode!=0)Column {
        if(mode==0) {
            TextButton(enabled=TextSync.current==null&&pc!=null&&!QuickReceive.inProgress,onClick={
                if(!QuickReceive.manualBlocked()&&pc?.current()==true){
                    receipts=emptyList();incoming=pc;mode=3
                }
            }) { Text("局域网接收") }
            TextButton(onClick={mode=1}) { Text("检测通道") }
            TextButton(onClick={confirm=true}) { Text("发送测试文件") }
        }else TextButton(onClick={mode=0;info="检测或发送已停止"}) { Text("停止互传") }
    }
}
