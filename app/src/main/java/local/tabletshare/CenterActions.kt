// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import local.tabletshare.lyra.*

internal object CenterPanelState {
    private data class Sample(val charge:DevicePower,val expires:Long)
    // Only a verified live Target owns samples or commands. A scan ID is a
    // short routing hint; it cannot transfer ownership across a rebind.
    private val samples=mutableStateMapOf<LanDiscovery.Target,Sample>()
    private val declines=mutableStateMapOf<LanDiscovery.Target,Int>()
    val clients=mutableStateMapOf<LanDiscovery.Target,CenterDuplex>()
    val reconnect=mutableStateMapOf<LanDiscovery.Target,()->String>()
    private val watchers=java.util.concurrent.ConcurrentHashMap<LanDiscovery.Target,MutableSet<Any>>()
    fun visible(t:LanDiscovery.Target)=watchers.containsKey(t)
    private val manual=mutableSetOf<LanDiscovery.Target>()
    fun manualBusy(t:LanDiscovery.Target)=t in manual
    fun begin(t:LanDiscovery.Target)=manual.add(t)
    fun finish(t:LanDiscovery.Target){manual.remove(t)}
    fun declined(t:LanDiscovery.Target,status:Int){
        if(PeerLinks.pinned(t)!=null)declines[t]=status
    }
    fun refusal(t:LanDiscovery.Target)=declines[t]
    fun clearRefusal(t:LanDiscovery.Target){declines.remove(t)}
    fun remove(t:LanDiscovery.Target){
        reconnect.remove(t)
        samples.remove(t);clients.remove(t);declines.remove(t);watchers.remove(t);manual.remove(t)
    }
    fun recent(t:LanDiscovery.Target)=(samples[t]?.expires?:0L)>SystemClock.elapsedRealtime()
    fun record(t:LanDiscovery.Target,percent:Int,plug:Int){
        if(PeerLinks.pinned(t)!=null && percent in 0..100 && plug in 0..15){
            declines.remove(t)
            samples[t]=Sample(DevicePower(percent,null,plugged=plug),SystemClock.elapsedRealtime()+90000)
        }
    }
    @Composable private fun watch(t:LanDiscovery.Target){
        val host=LocalContext.current as? androidx.lifecycle.LifecycleOwner ?: return
        val route=PeerLinks.shareRoute(t)?:return
        DisposableEffect(host,t,route){
            val tag=Any()
            fun hide(){ watchers.computeIfPresent(t){_,set->set.apply { remove(tag) }.takeIf { it.isNotEmpty() }} }
            val observer=androidx.lifecycle.LifecycleEventObserver { _,event ->
                when(event){
                    androidx.lifecycle.Lifecycle.Event.ON_RESUME ->
                        watchers.compute(t){_,set->(set?:mutableSetOf()).apply{add(tag)}}
                    androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> hide()
                    else -> Unit
                }
            }
            host.lifecycle.addObserver(observer)
            onDispose { host.lifecycle.removeObserver(observer);hide() }
        }
    }
    @Composable fun power(t:LanDiscovery.Target):DevicePower?{
        if(t.type==1)watch(t)
        val sample=samples[t]?:return null
        LaunchedEffect(t,sample){
            delay((sample.expires-SystemClock.elapsedRealtime()).coerceAtLeast(0))
            // A sample can expire while a live channel still owns the only
            // profile slot. Only an unbind may remove that active client.
            if(samples[t]===sample)samples.remove(t)
        }
        return sample.charge.takeIf{SystemClock.elapsedRealtime()<sample.expires}
    }
}

private suspend fun centerRequest(c:Context,t:LanDiscovery.Target,pin:String,method:Int):String{
    val parent=TextSync.channels[t.id]?:return "请重新连接"
    check(PeerLinks.pinned(t)==pin&&AutoLinks.centerBound(c,t,pin))
    val shared=parent.onExistingProfile(method)
    val answer=if(shared!=null){
        try{
            runInterruptible(Dispatchers.IO){shared.get(8,java.util.concurrent.TimeUnit.SECONDS)}
        }finally{shared.cancel(false)}
    }else CenterPanelState.clients[t]?.request(method)?:runInterruptible(Dispatchers.IO){
        fun active()=TextSync.channels[t.id]===parent && parent.lanEndpoint()!=null &&
            AutoLinks.centerBound(c,t,pin)
        check(active())
        val identity=computerIdentity(c,t,pin)
        if(t.type==1&&method==CenterChannel.POWER){
            return@runInterruptible parent.refreshPhonePower(centerIdentity(c),identity,
                identity.discoveryId,Build.MODEL){active()}
        }
        lateinit var channel:LyraChannel
        var response:ByteArray?=null
        var sent=false
        val listener=object:LyraChannel.Listener {
            override fun state(message:String){}
            override fun opened(){
                check(active()&&!sent)
                sent=true
                channel.send(CenterChannel.request(method,System.currentTimeMillis()))
            }
            override fun received(data:ByteArray){
                try{
                    if(sent&&active()&&CenterChannel.response(method,data)>=0){
                        response=data.clone()
                        channel.close()
                    }
                }finally{data.fill(0)}
            }
        }
        channel=LyraChannel(CenterChannel.SERVICE,centerIdentity(c),listener,
            LyraAccountAuth(identity),identity.discoveryId,Build.MODEL)
        channel.use { it.runCenter(parent){active()} }
        check(active())
        checkNotNull(response)
    }
    if(PeerLinks.pinned(t)!=pin||TextSync.channels[t.id]!==parent)return "连接已变化，请重新选择设备"
    val code=CenterChannel.response(method,answer)
    if(method==CenterChannel.POWER){
        // Every phone path now records the accepted sample via Host.observed.
        // A joined read must not overwrite a newer cable event or renew its TTL.
        if(t.type!=1)CenterPanelState.record(t,code,answer[4].toInt())
        return "已更新电量"
    }
    return when(code){
        0 -> if(method==CenterChannel.START)"对方已接受响铃请求" else "对方已接受停止请求"
        CenterChannel.RINGING -> "对方正在响铃"
        CenterChannel.IDLE -> "对方未响铃"
        else -> "对方未接受请求（$code）"
    }
}

@Composable internal fun CenterActions(target:LanDiscovery.Target){
    val c=LocalContext.current.applicationContext
    val pin=PeerLinks.pinned(target)?:return
    val scope=rememberCoroutineScope()
    val power=CenterPanelState.power(target)
    var busy by remember(target,pin){mutableStateOf(false)}
    var note by remember(target,pin){mutableStateOf("")}
    var confirm by remember(target,pin){mutableStateOf(false)}
    val refusal=CenterPanelState.refusal(target)
    val ring=AutoLinks.ringAllowed(c,target,pin)
    val alarm=AutoLinks.alarmAllowed(c,target,pin)
    val ready=AutoLinks.centerBound(c,target,pin)
    val handheld=target.type==1||target.type==2
    val listening=CenterPanelState.clients[target]?.cardOnly==true
    fun send(method:Int){
        if(busy||PeerLinks.pinned(target)!=pin)return
        busy=true;note="正在连接设备…"
        scope.launch {
            if(!CenterPanelState.begin(target)){busy=false;note="设备正在同步，请稍后再试";return@launch}
            try{ note=centerRequest(c,target,pin,method) }
            catch(e:CancellationException){throw e}
            catch(e:LyraChannel.ProfileDeclinedException){
                if(PeerLinks.pinned(target)==pin)CenterPanelState.declined(target,e.status)
                note=if(method==CenterChannel.POWER)"" else "对方未接受查找请求"
            }
            catch(_:java.net.SocketTimeoutException){note="设备状态请求超时，其他互联功能不受影响"}
            catch(_:java.util.concurrent.TimeoutException){note="对方未在 8 秒内回复，未重复发送"}
            catch(_:LyraChannel.PeerClosedException){note="对方已关闭设备状态通道"}
            catch(_:Exception){note="未收到回执，请检查对方是否在线并支持该功能"}
            finally{CenterPanelState.finish(target);busy=false}
        }
    }
    if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("响铃查找？")},
        text={Text("将在「"+target.name+"」播放提示音。")},
        confirmButton={TextButton(onClick={confirm=false;send(CenterChannel.START)}){Text("响铃")}},
        dismissButton={TextButton(onClick={confirm=false}){Text("取消")}})
    Spacer(Modifier.height(8.dp))
    if(FindPad.playing){
        Button(onClick={FindPad.stop()},modifier=Modifier.fillMaxWidth()){
            Text("停止本机响铃")
        }
    }
    if(handheld) {
        Row(verticalAlignment=Alignment.CenterVertically){
            Text(power?.label?:if(refusal!=null)"暂未获取电量" else "电量待查询",modifier=Modifier.weight(1f),color=deviceTextColor())
            TextButton(enabled=ready&&!busy&&!listening,onClick={send(CenterChannel.POWER)}){Text("刷新电量")}
        }
        power?.source?.let{Text(it,style=MaterialTheme.typography.bodySmall,color=deviceTextColor())}
        if(ready&&refusal!=null&&!busy&&CenterPanelState.clients[target]==null){
            val code=if(refusal in 0..65535)"（$refusal）" else ""
            Text(if(target.type==1&&ring)"手机已同步，但未接受电量和查找连接$code。同类平板可能共用名额，不影响基础连接。"
                else "对方未接受设备状态请求$code。可在对方的融合设备中心点选此平板。",style=MaterialTheme.typography.bodySmall)
        }
        Row{
            FilledTonalButton(enabled=ready&&!busy&&!listening,onClick={confirm=true}){Text(if(target.type==1)"查找手机" else "响铃查找")}
            TextButton(enabled=ready&&!busy&&!listening,onClick={send(CenterChannel.STOP)}){Text("停止对方响铃")}
            TextButton(enabled=ready&&!busy&&!listening,onClick={send(CenterChannel.STATUS)}){Text("状态")}
        }
    }
    Row(verticalAlignment=Alignment.CenterVertically){
        Text(if(target.type==1)"允许这台手机响铃查找本平板" else "允许这台设备响铃查找本机",Modifier.weight(1f),color=deviceTextColor(),style=MaterialTheme.typography.bodyMedium)
        Switch(checked=ring,enabled=ready&&(ring||FindPad.available(c)),onCheckedChange={AutoLinks.setRing(c,target,pin,it)})
    }
    if(ring)Row(verticalAlignment=Alignment.CenterVertically){
        Text("振动时也响铃 · 使用闹钟音量",Modifier.weight(1f),color=deviceTextColor(),style=MaterialTheme.typography.bodyMedium)
        Switch(checked=alarm,enabled=ready,onCheckedChange={AutoLinks.setAlarm(c,target,pin,it)})
    }
    if(ready&&ring&&!FindPad.playing){
        val seconds by produceState(FindPad.cooldownSeconds(),target,pin){
            while(true){
                value=FindPad.cooldownSeconds()
                if(value==0)break
                delay(250)
            }
        }
        if(seconds>0)Text("本机已停止响铃，${seconds} 秒后可再次查找。无需重复点按。",
            style=MaterialTheme.typography.bodyMedium,color=deviceTextColor())
    }
    if(ready&&ring&&target.type==1){
        val client=CenterPanelState.clients[target]
        val connect=CenterPanelState.reconnect[target]
        if(client!=null){
            Text(client.locateHint,style=MaterialTheme.typography.bodyMedium,color=deviceTextColor())
            if(client.visitSeconds>0)TextButton(onClick={client.endWait()}){
                Text("结束等待（剩余 ${client.visitSeconds} 秒）")
            }
        }
        else {
            Text(if(refusal!=null)"正在等待手机主动连接。如需立即重新申请，可手动修复。"
                else "手机同步后，可直接在手机的融合设备中心打开本平板。若查找按钮缺失，再尝试修复连接。",style=MaterialTheme.typography.bodySmall,color=deviceTextColor())
            TextButton(enabled=!busy&&connect!=null,onClick={
                if(PeerLinks.pinned(target)==pin)note=connect?.invoke().orEmpty()
            }){Text("修复手机设备中心连接")}
        }
    }
    Text(when{
        !ready -> "自动重连关闭或已暂停，设备状态共享不可用"
        !FindPad.available(c) -> "请先开启通知，以便在本机停止响铃"
        target.type==1&&!ring -> "开启后，在手机的融合设备中心重新打开本平板卡片，查看「响铃查找」。"
        alarm -> "仅此设备 · 锁屏可查找，渐强播放，最长 20 秒。静音、勿扰、通话或闹钟音量为零时不响。"
        else -> "仅此设备 · 最长 20 秒。默认跟随通知音量，振动或静音模式下不响。"
    },style=MaterialTheme.typography.bodySmall)
    if(ring&&android.os.Build.VERSION.SDK_INT>=37)
        Text("重启平板或更新应用后，请打开一次跨端智联，再回到桌面，以恢复后台响铃。",style=MaterialTheme.typography.bodySmall)
    if(note.isNotEmpty()&&(note!="已更新电量"||power!=null))Text(note,style=MaterialTheme.typography.bodySmall)
}
