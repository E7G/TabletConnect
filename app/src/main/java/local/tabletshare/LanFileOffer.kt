// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.KeyguardManager
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.*
import local.tabletshare.lyra.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** One decision for the exact, immutable manifest. Never use the first name
 * as a stand-in for the rest of a batch, even on the general receive screen. */
internal class PcFileInvite(val peer:String,val items:List<ExpressInbox.Entry>,val bytes:Long,
                            val decide:(Boolean)->Unit)

@Composable internal fun PcFileDialog(invite:PcFileInvite) = key(invite) {
    val count=invite.items.size
    AlertDialog(
        onDismissRequest={invite.decide(false)},
        title={Text("接收 "+count+" 个文件？",color=deviceTextColor())},
        text={
            Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
                Text("来自电脑 · \u2068"+invite.peer+"\u2069",color=deviceTextColor(),maxLines=2,
                    overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text("共 "+invite.bytes+" 字节 · 逐个校验后保存到 Download。30 秒未确认将拒绝。")
                if(invite.items.any { it.renamed() })Text("同名文件已自动编号，以下为保存时使用的名称。")
                LazyColumn(Modifier.weight(1f,fill=false).heightIn(max=300.dp),
                    verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(invite.items) { i, file ->
                        Column {
                            Text((i+1).toString()+". \u2068"+file.name+"\u2069",
                                style=MaterialTheme.typography.titleSmall,color=deviceTextColor())
                            Text(file.size.toString()+" 字节",style=MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton={TextButton(onClick={invite.decide(true)}){
            Text(if(count==1)"接收" else "全部接收（"+count+"）")
        }},
        dismissButton={TextButton(onClick={invite.decide(false)}){Text("拒绝")}}
    )
}

/** One foreground MiExpress batch on the selected connection only. */
@Composable internal fun LanFileOffer(selection:PcReceiveChoice, directMode:Boolean=false, finish:(String,List<TransferProof>)->Unit){
    val context=LocalContext.current.applicationContext
    val peer=selection.peer
    val visit=remember(selection,directMode){QuickReceive.visit()}
    val claimed=remember(peer){AtomicReference<ExpressInbox?>()}
    var status by remember(peer){mutableStateOf("正在开启局域网接收…")}
    var offer by remember(peer){mutableStateOf<PcFileInvite?>(null)}
    // Only the waiting screen can arm a negotiated join. Empty marks a
    // consumed selection: never fall back to FAST or pair again on a retry.
    val mode=remember(selection){AtomicReference<String?>(null)}
    var editing by remember(selection){mutableStateOf(false)}
    var code by remember(selection){mutableStateOf("")}
    var locked by remember(selection){mutableStateOf(false)}
    LifecycleResumeEffect(visit){
        onPauseOrDispose { visit.stop() }
    }
    LaunchedEffect(visit){
        val parent=selection.channel
        if(!selection.current()||parent.lanEndpoint()==null||PeerLinks.lanInbox!=null||PeerLinks.synergy!=null||PeerLinks.receiving||TextSync.current!=null){
            finish("需要已验证的局域网电脑，请先停止键鼠等待或其他接收",emptyList())
            return@LaunchedEffect
        }
        val guard=context.getSystemService(KeyguardManager::class.java)
        val power=context.getSystemService(android.os.PowerManager::class.java)
        val deadline=SystemClock.elapsedRealtime()+300000L
        val owner=this
        val result=CompletableDeferred<String>()
        val answer=CountDownLatch(1)
        val savedProofs=AtomicReference<List<TransferProof>>(emptyList())
        var acceptedCount=0
        val accept=AtomicBoolean(false)
        val gate=object:ExpressInbox.Gate {
            override fun directEnabled()=directMode
            override fun direct():DirectUpgrade.Join? {
                if(!directMode || !active() || PcDirect.capabilities(context)==0)return null
                val pin=mode.getAndUpdate { if(it==null||it=="fast")"fast" else "" }
                if(pin=="")return null
                owner.launch { locked=true;editing=false;code="" }
                val choice=pin?.takeUnless{it=="fast"}?.let{DirectUpgrade.OwnerChoice(it)}
                return PcDirect(context,choice,{s->status(s)}){active()}
            }
            override fun noOffer(){
                if(directMode)status("电脑未发出直连邀请，可重新发送")
                else super.noOffer()
            }
            override fun active()=visit.live() && owner.isActive && (!directMode || PcDirect.permitted(context)) &&
                selection.route.live() && PeerLinks.lanInbox?.second===this && TextSync.channels[peer.id]===parent &&
                (claimed.get()!=null||SystemClock.elapsedRealtime()<deadline) && transferUnlocked(power,guard) &&
                visit.live()
            override fun storage(job:ExpressInbox)=ReceivedDownloads.pending(context){
                check(active() && claimed.get()===job && accept.get() && acceptedCount>0)
            }
            override fun approve(job:ExpressInbox,from:String,items:List<ExpressInbox.Entry>,total:Long):Boolean{
                if(!active()||!claimed.compareAndSet(null,job))return false
                owner.launch {
                    if(active() && answer.count>0 && QuickReceive.enabled(context) && selection.current()) {
                        acceptedCount=items.size
                        accept.set(true)
                        status="同账号自动收件中"
                        answer.countDown()
                    } else if(active()&&answer.count>0)offer=PcFileInvite(peer.name,items,total){yes->
                        if(answer.count>0){
                            accept.set(yes&&active())
                            acceptedCount=if(accept.get())items.size else 0
                            offer=null
                            status=if(accept.get())"正在接收电脑文件" else "正在拒绝"
                            answer.countDown()
                        }
                    }
                }
                return try {
                    val accepted=answer.await(30,TimeUnit.SECONDS)&&accept.get()&&active()
                    owner.launch{offer=null}
                    accepted
                }catch(_:InterruptedException){false}
            }
            private var last=0L
            override fun progress(job:ExpressInbox,n:Long,total:Long){
                val now=SystemClock.elapsedRealtime()
                if(now-last>250||n==total){
                    last=now
                    owner.launch {status="正在接收电脑文件 · $n / $total 字节"}
                }
            }
            override fun saving(job:ExpressInbox){
                check(active() && claimed.get()===job && accept.get() && acceptedCount>0)
                owner.launch {status="正在回读并校验下载文件…"}
            }
            override fun verifying(job:ExpressInbox,n:Long,total:Long){
                val now=SystemClock.elapsedRealtime()
                if(now-last<350 || total<=0)return
                last=now
                owner.launch {status="正在回读并校验下载文件 · ${n*100/total}%"}
            }
            override fun published(job:ExpressInbox,proofs:List<TransferProof>){
                savedProofs.set(proofs)
                if(directMode)android.util.Log.i("TabletDirect","下载回读完成")
            }
            override fun status(s:String){
                owner.launch {if(active()&&claimed.get()==null)status=s}
            }
            override fun finished(job:ExpressInbox,s:String,saved:Boolean){
                if(claimed.get()===job){
                    result.complete(if(saved)s+" · 回读校验通过" else s)
                }
                else owner.launch{if(active())status="电脑互传已中断，可重新发送"}
            }
        }
        if(!QuickReceive.tryManual { PeerLinks.lanInbox=parent to gate }){
            visit.stop()
            finish("正在处理另一项传输，未切换收件方式。",emptyList())
            return@LaunchedEffect
        }
        status=if(directMode)"请在电脑右键文件 → 小米互传。仅本次临时直连，请保持亮屏和此页开启，最多等待 5 分钟。" else if(QuickReceive.enabled(context)) "等待同账号电脑发送 · 局域网自动收件"
            else "等待电脑小米互传 · 仅局域网，不使用直连。可一次接收多个文件，须先确认清单。"
        try{
            while(!result.isCompleted&&gate.active()&&selection.current())delay(200)
            if(result.isCompleted)finish(result.await(),savedProofs.get())
            else finish((if(directMode)"直连" else "局域网")+"收件已停止，请保持设备在线及页面可见",emptyList())
        }finally{
            visit.stop()
            answer.countDown()
            if(PeerLinks.lanInbox?.second===gate)PeerLinks.lanInbox=null
        }
    }
    Text(status,style=MaterialTheme.typography.bodyMedium)
    if(directMode && !locked && offer==null){
        if(!editing)TextButton(onClick={editing=true}){ Text("快速入组失败？按设备协商") }
        else {
            Text("发送前输入本机直连识别码。仅这一次查找指定电脑，并请求系统配对；可能出现配对提示。",style=MaterialTheme.typography.bodySmall)
            OutlinedTextField(value=code,onValueChange={value->code=value.filter{it in '0'..'9'}.take(10)},
                singleLine=true,label={ Text("电脑识别码 · 10 位") },
                keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType=androidx.compose.ui.text.input.KeyboardType.Number))
            Row {
                TextButton(onClick={editing=false;code=""}){Text("取消")}
                Button(enabled=code.length==10 && code.toLong()<=4294967295L,onClick={
                    if(mode.compareAndSet(null,code)){
                        locked=true;editing=false;code=""
                        status="本次按指定设备协商。请现在从电脑右键发送，保持此页开启。"
                    }
                }){Text("仅本次协商")}
            }
        }
    }
    Row{
        TextButton(onClick={visit.stop();finish("已停止接收",emptyList())}){Text(if(directMode)"停止直连接收" else "停止局域网接收")}
    }
    offer?.let { item ->
        PcFileDialog(item)
    }
}
