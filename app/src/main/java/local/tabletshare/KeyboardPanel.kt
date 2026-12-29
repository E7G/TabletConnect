// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import android.os.SystemClock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.*
import local.tabletshare.lyra.*
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

/** The independent service session survives navigation. Diagnostics and
 * unsolicited PC invitations stay scoped to this window. */
@Composable internal fun KeyboardPanel(peer: LanDiscovery.Target) {
    val context = LocalContext.current.applicationContext
    var running by remember(peer) { mutableStateOf(false) }
    val incoming=PeerLinks.request(peer)
    var selected by remember(peer){mutableStateOf<SynergyProtocol.Request?>(null)}
    var waiting by remember(peer){mutableStateOf(false)}
    var label by remember(peer) { mutableStateOf("仅本页响应键鼠，方向键移动，空格或单击变色。切换应用即停止。") }
    var x by remember(peer){mutableFloatStateOf(.5f)}
    var y by remember(peer){mutableFloatStateOf(.5f)}
    var lit by remember(peer){mutableStateOf(false)}
    var moved by remember(peer){mutableStateOf(false)}
    var clicks by remember(peer){mutableIntStateOf(0)}
    var pressed by remember(peer){mutableStateOf(false)}
    fun navigate(dx:Float,dy:Float,click:Boolean,key:Boolean){
        if(!running&&!waiting)return
        if(key)pressed=true else moved=true
        x=(x+dx).coerceIn(.02f,.98f)
        y=(y+dy).coerceIn(.06f,.94f)
        if(click){lit=!lit;clicks++}
        label="本页键鼠 · 鼠标"+(if(moved)"已响应" else "待移动")+"，键盘"+(if(pressed)"已响应" else "待按键")+" · 点击 "+clicks
    }
    fun reset(){clicks=0;x=.5f;y=.5f;lit=false;moved=false;pressed=false}
    val activeStream=remember(peer){AtomicReference<SynergyProtocol.Stream?>()}
    val holder=remember(peer){AtomicReference<LyraChannel?>()}
    fun releasePc(){
        runCatching{activeStream.get()?.returnMouse()}
    }
    LifecycleResumeEffect(peer) {
        onPauseOrDispose {
            if(running)releasePc()
            if(running||waiting)label="已停止协商"
            selected?.dismiss()
            selected=null
            running=false
            waiting=false
        }
    }
    if(waiting)LaunchedEffect(peer,selected){
        reset()
        val once=selected
        if(once!=null&&(PeerLinks.request(peer)!==once || !once.pending())){
            label="此次请求已结束"
            selected=null
            waiting=false
            return@LaunchedEffect
        }
        val parent=TextSync.channels[peer.id]
        val pin=PeerLinks.pinned(peer)
        val guard=context.getSystemService(android.app.KeyguardManager::class.java)
        val owner=this
        val until=SystemClock.elapsedRealtime()+120000L
        if(parent==null||pin==null||parent.lanEndpoint()==null||
            PeerLinks.lanInbox!=null||PeerLinks.receiving||PeerLinks.synergy!=null){
            selected=null
            label="需要在线的已验证电脑，请先停止文件接收"
            waiting=false
            return@LaunchedEffect
        }
        val gate=object:SynergyProtocol.Pad{
            override fun pointer(dx:Float,dy:Float,click:Boolean){owner.launch{if(active())navigate(dx/500,dy/240,click,false)}}
            override fun key(h:Int,v:Int,click:Boolean){owner.launch{if(active())navigate(h*.05f,v*.1f,click,true)}}
            override fun ended(){owner.launch{waiting=false;label="电脑已结束共享"}}
            private val seen=mutableSetOf<String>()
            override fun entered(px:Float,py:Float){owner.launch{if(active()){x=px;y=py}}}
            override fun request()=once
            override fun active()=owner.isActive && (once==null||once.live()) &&
                PeerLinks.synergy?.second===this &&
                TextSync.channels[peer.id]===parent && !guard.isDeviceLocked &&
                SystemClock.elapsedRealtime()<until
            override fun status(s:String){
                owner.launch {if(active())label=s}
            }
            override fun observed(type:Int,validInput:Boolean){
                val tag=when{
                    type==44 -> "协商请求"
                    type==0 -> "心跳"
                    type==1 -> "握手"
                    validInput&&type==3 -> "鼠标消息"
                    validInput&&type==4 -> "键盘消息"
                    else -> "其他消息"
                }
                if(seen.add(tag))status("电脑主动连接 · "+seen.joinToString(" → "))
            }
        }
        try{
            PeerLinks.synergy=parent to gate
            label=if(once!=null)"正在建立本页键鼠会话" else "等待电脑连接 · 请查看电脑管家中的键鼠共享入口。2 分钟后自动结束。"
            while(gate.active() && PeerLinks.pinned(peer)==pin &&
                PeerLinks.lanInbox==null&&!PeerLinks.receiving)delay(200)
            label=when{
                once!=null -> "本次请求已结束 · "+label
                SystemClock.elapsedRealtime()>=until -> "测试结束 · "+label
                else -> "协商已停止，请保持电脑在线"
            }
        }finally{
            once?.dismiss()
            if(selected===once)selected=null
            if(PeerLinks.synergy?.second===gate)PeerLinks.synergy=null
            waiting=false
        }
    }
    var closing by remember(peer){mutableStateOf(false)}
    fun stopPc(){
        if(!running||closing)return
        releasePc()
        closing=true
        val ch=holder.get()
        if(ch==null){running=false;closing=false;return}
        label="正在将控制权交还电脑"
        ch.closeGracefully(SynergyProtocol.exitFrame())
    }
    if (running) LaunchedEffect(peer) {
        closing=false
        val scope = this
        val parent = TextSync.channels[peer.id]
        val pin = PeerLinks.pinned(peer)
        val local=parent?.lanEndpoint()?.address
        if(parent==null || pin==null || local==null){
            label="设备连接已更新，请重新打开电脑卡片"
            running=false
            return@LaunchedEffect
        }
        val keyguard=context.getSystemService(android.app.KeyguardManager::class.java)
        fun checkLive(){
            check(scope.isActive && TextSync.channels[peer.id]===parent &&
                parent.lanEndpoint()?.address==local && !keyguard.isDeviceLocked)
        }
        reset()
        val inputSeen=java.util.concurrent.atomic.AtomicBoolean(false)
        val worker = async(Dispatchers.IO) {
            runCatching { runInterruptible {
                checkLive()
                val identity=computerIdentity(context,peer,pin)
                val signer = context.packageManager.getPackageInfo(context.packageName,
                    PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!.apkContentsSigners.first()
                val digest = MessageDigest.getInstance("SHA-256").digest(signer.toByteArray())
                    .joinToString("") { "%02X".format(it.toInt() and 255) }
                val pad=object:SynergyProtocol.Pad{
                    override fun active()=scope.isActive && running && !closing && TextSync.channels[peer.id]===parent &&
                        !keyguard.isDeviceLocked && parent.lanEndpoint()?.address==local
                    override fun status(message:String){
                        android.util.Log.i("MiSynergy",message)
                        scope.launch{if(active())label=message}
                    }
                    override fun entered(px:Float,py:Float){scope.launch{if(active()){x=px;y=py}}}
                    override fun pointer(dx:Float,dy:Float,click:Boolean){
                        inputSeen.set(true)
                        scope.launch{if(active())navigate(dx/500,dy/240,click,false)}
                    }
                    override fun key(h:Int,v:Int,click:Boolean){
                        inputSeen.set(true)
                        scope.launch{if(active())navigate(h*.05f,v*.1f,click,true)}
                    }
                    override fun ended(){scope.launch{stopPc()}}
                    private val seen=mutableSetOf<Int>()
                    override fun observed(kind:Int,valid:Boolean){
                        if(seen.size<8 && seen.add(kind))android.util.Log.i("MiSynergy","control type="+kind)
                    }
                }
                val stream=SynergyProtocol.Stream(pad){response->checkLive();checkNotNull(holder.get()).send(response)}
                activeStream.set(stream)
                val listener = object : LyraChannel.Listener {
                    override fun state(message: String) {
                        val step = when {
                            message.contains("握手完成") -> "已验证证书，申请键鼠协同服务"
                            message.contains("已接受服务") -> "服务已响应，正在建立通道"
                            message.contains("证书") -> "正在验证电脑证书"
                            else -> "正在连接电脑"
                        }
                        scope.launch { label = step }
                    }
                    override fun opened() {
                        checkLive()
                        scope.launch { label = "键鼠通道已打开，等待电脑协商" }
                        // Synergy is not the cast service. Wait for the PC's
                        // negotiation instead of sending a type 1 cast request.
                    }
                    override fun received(data: ByteArray) {
                        checkLive()
                        stream.receive(data)
                    }
                }
                val app = LyraProtocol.channelUserInfo(context.packageName,digest)
                val channel = LyraChannel("pcmanager:synergy",app,listener,
                    LyraAccountAuth(identity),identity.discoveryId,Build.MODEL)
                holder.set(channel)
                channel.use { it.run(peer.address,peer.port) }
            } }
        }
        try {
            val started=SystemClock.elapsedRealtime()
            var expired = false; val result = withTimeoutOrNull(120000) {
                while(!worker.isCompleted){
                    if(TextSync.channels[peer.id]!==parent||PeerLinks.pinned(peer)!=pin||keyguard.isDeviceLocked){
                        expired=true;label="设备已断开或锁定，测试已停止"
                        return@withTimeoutOrNull null
                    }
                    if(!closing&&SystemClock.elapsedRealtime()-started>117000L)stopPc()
                    delay(150)
                }
                worker.await()
            }
            if(expired)return@LaunchedEffect
            val failure = result?.exceptionOrNull()
            val code = Regex("（(-?[0-9]{1,10})）").find(failure?.message.orEmpty())?.groupValues?.get(1)
            label = when {
                closing -> "平板已停止共享"
                inputSeen.get() -> "测试已结束 · "+label
                result == null -> "测试结束：" + label
                code != null -> "电脑未接受服务 · 状态 " + code
                failure is java.security.GeneralSecurityException -> "证书验证失败，未建立控制通道"
                else -> "测试已断开：" + label
            }
        } finally {
            activeStream.set(null)
            worker.cancel()
            holder.getAndSet(null)?.close()
            closing=false
            running = false
        }
    }
    HorizontalDivider(Modifier.padding(vertical=8.dp))
    val full=PeerLinks.pinned(peer)
    if(full!=null){
        val visible=AutoLinks.showPcActions(context,peer.id,full)
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            Text("电脑端协同入口",modifier=Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
            TextButton(enabled=!running&&!waiting,onClick={
                if(PeerLinks.pinned(peer)==full){
                    AutoLinks.setPcActions(context,peer.id,full,!visible)
                    PeerLinks.setActions?.invoke(peer,!visible)
                }
            }){Text(if(visible)"已显示 · 点按隐藏" else "已隐藏 · 点按显示")}
        }
    }
    val global=GlobalKeyboard.current
    Text("全局键鼠共享",style=MaterialTheme.typography.titleMedium)
    if(full!=null&&AutoLinks.showPcActions(context,peer.id,full)&&AutoLinks.rememberedComputer(context,peer.id,peer.type,full)){
        val allow=AutoLinks.keyboardAllowed(context,peer,full)
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            Text("允许这台电脑发起",modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodyLarge)
            Switch(checked=allow,enabled=allow||(!waiting&&!running&&global==null&&PcTextSync.notifications(context)&&PcDirect.permitted(context)),
                onCheckedChange={AutoLinks.keyboard(context,peer,full,it)})
        }
        Text(when{
            !PcDirect.permitted(context)->"需先允许附近的设备。"
            !PcTextSync.notifications(context)->"需允许常驻通知，以便随时停止。"
            else->"开启后，亮屏解锁时自动接受这台同账号电脑的全局控制，按需建立临时直连。关掉开关可撤销。"
        },style=MaterialTheme.typography.bodySmall)
        if(allow){
            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                Text("优先低延迟",modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodyLarge)
                Switch(checked=AutoLinks.preferLan(context,peer,full)&&!AutoLinks.displayAllowed(context,peer,full),
                    enabled=global==null&&!waiting&&!running&&!AutoLinks.displayAllowed(context,peer,full),
                    onCheckedChange={AutoLinks.setPreferLan(context,peer,full,it)})
            }
            Text(if(AutoLinks.displayAllowed(context,peer,full))"后台投屏已开。电脑发起时先直连，协商后区分键鼠与投屏。"
                else "电脑请求直连时，改由平板通过当前局域网连接同一台电脑一次。关闭则沿用直连。",
                style=MaterialTheme.typography.bodySmall)
        }
    }
    if(global!=null){
        Text(global.peer.name+" · "+global.status,style=MaterialTheme.typography.bodyMedium)
        if(global.displaying||global.deciding){
            Button(onClick={GlobalKeyboard.stop()}){Text(if(global.displaying)"结束电脑投屏" else "取消连接")}
            return
        }
        Text("退到桌面仍可使用。沿原路移回电脑，Esc 或锁屏停止。",style=MaterialTheme.typography.bodySmall)
        Row {
            Button(onClick={GlobalKeyboard.stop()}){Text("停止共享")}
            TextButton(onClick={global.back()}){Text("移回电脑")}
        }
        return
    }
    if(!running&&!waiting){
        Text("开启后，这台电脑可操作平板桌面和其他应用。需 KernelSU 授权；可从常驻通知停止，锁屏或断开即退出。",style=MaterialTheme.typography.bodyMedium)
        if(GlobalKeyboard.last.isNotEmpty())Text(GlobalKeyboard.last,color=deviceTextColor())
        Row {
            Button(onClick={GlobalKeyboard.start(context,peer)},enabled=PeerLinks.route(peer)!=null){
                Text(if(incoming!=null)"接受全局共享" else "开启全局共享")
            }
        }
    }
    HorizontalDivider(Modifier.padding(vertical=8.dp))
    var showTest by remember(peer){mutableStateOf(false)}
    if(!running&&!waiting&&incoming==null){
        TextButton(onClick={showTest=!showTest}){Text(if(showTest)"收起测试区" else "仅测试本页键鼠")}
        if(!showTest)return
    }
    Text("仅本页测试",style=MaterialTheme.typography.titleMedium)
    if(!running&&!waiting&&incoming!=null){
        Text("电脑请求键鼠协同。仅允许本页测试区响应，离开即停。20 秒内未选择将自动忽略。",
            color=deviceTextColor(),style=MaterialTheme.typography.bodyMedium)
        Row{
            TextButton(onClick={
                if(PeerLinks.request(peer)===incoming){
                    selected=incoming
                    waiting=true
                }else label="此次请求已结束"
            }){Text("仅允许本次")}
            TextButton(onClick={
                incoming.dismiss()
                label="已拒绝本次请求"
            }){Text("拒绝")}
        }
        return
    }
    Text(label,style=MaterialTheme.typography.bodyMedium)
    if(running||waiting){
        val bg=MaterialTheme.colorScheme.surfaceVariant
        val dot=MaterialTheme.colorScheme.primary
        Canvas(Modifier.fillMaxWidth().height(146.dp)){
            drawRect(if(lit)dot.copy(alpha=.45f) else bg)
            val px=x*(size.width-22.dp.toPx())
            val py=y*(size.height-26.dp.toPx())
            val path=androidx.compose.ui.graphics.Path().apply{
                moveTo(px,py)
                lineTo(px+1.dp.toPx(),py+20.dp.toPx())
                lineTo(px+6.dp.toPx(),py+15.dp.toPx())
                lineTo(px+11.dp.toPx(),py+25.dp.toPx())
                lineTo(px+15.dp.toPx(),py+23.dp.toPx())
                lineTo(px+10.dp.toPx(),py+13.dp.toPx())
                lineTo(px+18.dp.toPx(),py+13.dp.toPx())
                close()
            }
            drawPath(path,androidx.compose.ui.graphics.Color.Black,style=androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx()))
            drawPath(path,androidx.compose.ui.graphics.Color.White)
        }
        Text("方向键移动指针，空格或单击变色，Esc 退出 · 2 分钟后停止",style=MaterialTheme.typography.bodySmall)
    }
    Row {
        if(waiting||running){
            if(running)TextButton(enabled=!closing,onClick={releasePc()}){Text("移回电脑")}
            Button(enabled=!closing,onClick={
                if(running)stopPc() else {selected?.dismiss();waiting=false;label="已停止键鼠测试"}
            }){Text("停止测试")}
        }else{
            TextButton(onClick={running=true;label="正在连接电脑"}) { Text("启动键鼠测试") }
            TextButton(onClick={waiting=true}) { Text("等待电脑连接") }
        }
    }
}
