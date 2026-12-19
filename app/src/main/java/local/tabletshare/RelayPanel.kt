// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.*
import local.tabletshare.lyra.*
import java.security.MessageDigest
import java.util.concurrent.atomic.*

/** A lease for this one verified tablet. It cannot request a display, send
 * inputs, read a local browser, accept arbitrary Intents or run in background. */
private class RelayLease(val probe:Boolean) {
    val live=AtomicBoolean(true)
    val link=AtomicReference<LyraChannel?>()
    val events=MirrorRelay()
    val deadline=SystemClock.elapsedRealtime() + if(probe) 20000L else 120000L
    fun stop() {
        live.set(false)
        events.clear()
        link.get()?.close()
    }
}

@Composable internal fun RelayPanel(peer:LanDiscovery.Target) {
    val context=LocalContext.current
    val app=context.applicationContext
    val route=PeerLinks.shareRoute(peer)
    val parent=TextSync.channels[peer.id]
    val pin=PeerLinks.pinned(peer)
    if(peer.type!=2 || route==null || parent==null || pin==null){
        Text("请先连接并验证这台平板。")
        return
    }
    val guard=app.getSystemService(KeyguardManager::class.java)
    val power=app.getSystemService(PowerManager::class.java)
    var lease by remember(route){mutableStateOf<RelayLease?>(null)}
    var offer by remember(route){mutableStateOf<MirrorRelay.Offer?>(null)}
    var status by remember(route){mutableStateOf("接收对方主动接力的 HTTPS 网页。仅本页有效，不投屏、不传 Cookie，不自动打开。")}
    fun stop(reason:String){
        lease?.stop()
        lease=null;offer=null;status=reason
    }
    LifecycleResumeEffect(route) {
        onPauseOrDispose { if(lease!=null)stop("已退出接力") }
    }
    val active=lease
    fun valid(l:RelayLease)=l.live.get() && route.live() && TextSync.channels[peer.id]===parent &&
        parent.lanEndpoint()!=null && power.isInteractive && !guard.isDeviceLocked &&
        SystemClock.elapsedRealtime()<l.deadline
    if(active!=null)LaunchedEffect(active) {
        val owner=this
        val connected=AtomicBoolean(false)
        val stage=AtomicReference<String?>(null)
        var result="接力连接已结束"
        val task=async(Dispatchers.IO){
            runCatching { runInterruptible {
                fun checkLive(){check(owner.isActive && valid(active))}
                checkLive()
                val identity=computerIdentity(app,peer,pin)
                val signer=app.packageManager.getPackageInfo(app.packageName,
                    PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!.apkContentsSigners.first()
                val sha=MessageDigest.getInstance("SHA-256").digest(signer.toByteArray())
                    .joinToString(""){"%02X".format(it.toInt() and 255)}
                val decoder=LyraDesktopProtocol.Decoder()
                val listener=object:LyraChannel.Listener {
                    override fun relaySdk()=true
                    override fun state(message:String) {
                        when(message) {
                            "正在协商接力数据通道" -> stage.set("协商端口")
                            "等待对端确认接力数据通道" -> stage.set("等待关联")
                            "核验接力关联" -> stage.set("核验关联")
                        }
                    }
                    override fun opened() {
                        checkLive()
                        connected.set(true)
                        if(active.probe)active.link.get()?.closeGracefully(null)
                        else owner.launch {if(lease===active)status="接力通道已建立 · 等待对端发送网页"}
                    }
                    override fun received(data:ByteArray){
                        try {
                            if(active.probe)return
                            checkLive()
                            decoder.accept(data){ kind,body ->
                                try {
                                    checkLive()
                                    val now=SystemClock.elapsedRealtime()
                                    if(active.events.accept(kind,body,now)){
                                        val next=active.events.peek(now)
                                        next?.receipt()?.let { checkLive();active.link.get()!!.send(it) }
                                        owner.launch {
                                            if(lease===active && valid(active) && active.events.peek(SystemClock.elapsedRealtime())===next){
                                                offer=next
                                                status=if(next==null)"等待可接力的网页" else "收到网页 · 请核对来源和域名"
                                            }
                                        }
                                    }
                                } finally {body.fill(0)}
                            }
                        } finally {data.fill(0)}
                    }
                }
                val ch=LyraChannel(MirrorRelay.SERVICE,LyraProtocol.channelUserInfo(app.packageName,sha),
                    listener,LyraAccountAuth(identity),identity.discoveryId,Build.MODEL)
                active.link.set(ch)
                ch.use {checkLive();it.run(peer.address,peer.port)}
            }}
        }
        try{
            status=if(active.probe)"正在检测接力通道，不接收内容" else "正在验证接力通道…"
            while(valid(active)&&!task.isCompleted){
                delay(200)
                if(offer!=null && active.events.peek(SystemClock.elapsedRealtime())==null){
                    offer=null;status="接力已过期或已撤回"
                }
            }
            if(!task.isCompleted)active.link.get()?.close()
            val error=task.await().exceptionOrNull()
            val code=Regex("（(-?[0-9]{1,10})）").find(error?.message.orEmpty())?.groupValues?.get(1)
            result=when{
                active.probe && connected.get()->"接力通道检测通过，未接收网页"
                !valid(active)->"接力已到期或原连接已结束"
                code!=null->"对端未接受接力服务 · 状态 "+code
                stage.get()!=null && !connected.get()->"接力未建立 · "+stage.get()
                !connected.get()->"接力通道未建立，请确认对端已开启应用接力"
                else->"对端结束了本次接力"
            }
        }finally{
            active.stop()
            task.cancel()
            if(lease===active){lease=null;offer=null;status=result}
        }
    }
    Text(status,style=MaterialTheme.typography.bodyMedium,color=deviceTextColor())
    val item=offer
    if(item!=null && active!=null){
        Text("来源应用："+item.source)
        Text("https://"+item.host,color=MaterialTheme.colorScheme.primary)
        Button(onClick={
            if(lease!==active || !valid(active) || PeerLinks.shareRoute(peer)!==route){
                stop("原连接已结束")
            }else{
                val url=active.events.consume(item,SystemClock.elapsedRealtime())
                stop("接力已结束")
                if(url==null)status="内容已变化，请重新接力"
                else runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
                }.onFailure{status="没有可用的网页处理应用"}
            }
        }){Text("在此平板打开")}
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
        if(active==null){
            FilledTonalButton(onClick={lease=RelayLease(false)}){Text("接收网页 · 2 分钟")}
            TextButton(onClick={lease=RelayLease(true)}){Text("检测连接")}
        }else TextButton(onClick={stop("接力已停止")}){Text("停止接力")}
    }
}
