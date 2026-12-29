// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.input.InputManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.InputDevice
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import local.tabletshare.lyra.*
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Each PadShare session needs a local start or a verified one-shot ticket
 * matching this user's opt-in for exactly one certified computer. */
internal object GlobalKeyboard {
    const val ACTION="local.tabletshare.PAD_KEYS."
    var service:CoroutineScope?=null
    var refresh:(()->Unit)?=null
    var current by mutableStateOf<Session?>(null)
        private set
    var last by mutableStateOf("")
        private set
    fun requested(context:Context,peer:LanDiscovery.Target,ticket:SynergyProtocol.Request){
        val pin=PeerLinks.pinned(peer)?:return
        if(PeerLinks.request(peer)!==ticket||!ticket.pending()||
            !(AutoLinks.keyboardAllowed(context,peer,pin)||AutoLinks.displayAllowed(context,peer,pin))||
            PeerLinks.receiving||PeerLinks.lanInbox!=null||!PcDirect.permitted(context))return
        start(context,peer,ticket)
    }
    fun start(context:Context,peer:LanDiscovery.Target,automatic:SynergyProtocol.Request?=null){
        if(current!=null)return
        val scope=service
        val route=PeerLinks.route(peer)
        val parent=TextSync.channels[peer.id]
        val pin=PeerLinks.pinned(peer)
        if(scope==null||!scope.isActive||parent==null||route==null||pin==null||
            PeerLinks.synergy!=null||!route.live()){
            last="请等已验证电脑上线，并先停止本页键鼠测试";return
        }
        if(!PcTextSync.notifications(context)){
            last="请先开启跨端智联的常驻通知，以便随时停止共享";return
        }
        val ticket=PeerLinks.request(peer)
        if(automatic!=null&&(ticket!==automatic||!ticket.pending()||
            !(AutoLinks.keyboardAllowed(context,peer,pin)||AutoLinks.displayAllowed(context,peer,pin))))return
        val s=Session(context.applicationContext,scope,peer,parent,pin,route,ticket,automatic!=null)
        current=s
        last=""
        refresh?.invoke()
        scope.launch { s.run() }
    }
    fun stop(){current?.let{it.finish(if(it.displaying)"已停止电脑投屏" else "已停止全局键鼠共享")}}
    fun action(a:String?){
        val s=current?:return
        when(a){s.stopAction->stop();s.backAction->s.back()}
    }
    class Session(private val c:Context,private val scope:CoroutineScope,val peer:LanDiscovery.Target,
                  private val parent:LyraChannel,private val pin:String,private val route:PcSendRoute,
                  private val incoming:SynergyProtocol.Request?,private val automatic:Boolean){
        private val power=c.getSystemService(PowerManager::class.java)
        private val lock=c.getSystemService(KeyguardManager::class.java)
        private val input=c.getSystemService(InputManager::class.java)
        private val notices=c.getSystemService(NotificationManager::class.java)
        private val local=parent.lanEndpoint()?.address
        private fun action(a:String)=PendingIntent.getService(c,62,
            Intent(c,PeerLinkService::class.java).setAction(a),PendingIntent.FLAG_IMMUTABLE)
        val stopAction=ACTION+UUID.randomUUID()
        val backAction=ACTION+UUID.randomUUID()
        val stopIntent=action(stopAction)
        val backIntent=action(backAction)
        var status by mutableStateOf("正在检查全局键鼠授权")
            private set
        private val stopped=AtomicBoolean()
        @Volatile private var channel:LyraChannel?=null
        @Volatile private var stream:SynergyProtocol.Stream?=null
        @Volatile private var hid:TabletHid?=null
        @Volatile private var process:Process?=null
        @Volatile private var ready=false
        @Volatile private var noticeOk=false
        @Volatile private var opened=false
        @Volatile private var inbound:SynergyProtocol.SystemPad?=null
        @Volatile private var phase="HID"
        private val requestBack=AtomicBoolean()
        private val lanReady=AtomicBoolean()
        private var reason="键鼠连接已断开"
        private fun bound()=!stopped.get()&&scope.isActive&&route.live()&&local!=null&&
            (incoming==null||incoming.live())&&
            TextSync.channels[peer.id]===parent
        private fun valid()=bound()&&parent.lanEndpoint()?.address==local&&
            power.isInteractive&&!lock.isDeviceLocked
        private val inputRequested=CompletableDeferred<Unit>()
        private val keysGranted=!automatic||AutoLinks.keyboardAllowed(c,peer,pin)
        private fun keysLive()=keysGranted&&(!automatic||AutoLinks.keyboardAllowed(c,peer,pin))
        val projection:PcDisplayVisit?=if(automatic&&incoming!=null&&AutoLinks.displayAllowed(c,peer,pin))
            PcDisplayVisit(c,pin,{
                valid()&&noticeOk&&!inputRequested.isCompleted&&inbound!=null&&
                    PeerLinks.synergy?.second===inbound&&AutoLinks.displayAllowed(c,peer,pin)&&
                    PcDirect.permitted(c)&&TextSync.current==null
            },::update,::finish) else null
        val displaying get()=projection?.selected==true
        val deciding get()=projection!=null&&!displaying&&!inputRequested.isCompleted
        private fun permitted()=when{
            displaying->projection?.active()==true
            inputRequested.isCompleted->keysLive()
            else->keysLive()||projection!=null&&AutoLinks.displayAllowed(c,peer,pin)
        }
        private fun active()=noticeOk&&valid()&&(!ready||process?.isAlive==true)
        private fun visible()=runCatching{
            PcTextSync.notifications(c)&&notices.activeNotifications.any{ posted->
                posted.id==PcTextSync.NOTIFICATION&&posted.notification.actions?.any{it.actionIntent==stopIntent}==true
            }
        }.getOrDefault(false)
        private fun present():Boolean {
            var mouse=false;var keys=false
            for(id in input.inputDeviceIds){
                val d=input.getInputDevice(id)?:continue
                if(d.vendorId!=TabletHid.VENDOR)continue
                if(d.productId==TabletHid.MOUSE&&d.name=="TabletShare Mouse"&&d.supportsSource(InputDevice.SOURCE_MOUSE))mouse=true
                if(d.productId==TabletHid.KEYS&&d.name=="TabletShare Keyboard"&&d.supportsSource(InputDevice.SOURCE_KEYBOARD))keys=true
            }
            return mouse&&keys
        }
        private fun update(text:String){
            scope.launch {
                if(current===this@Session&&!stopped.get()&&status!=text){status=text;refresh?.invoke()}
            }
        }
        fun back(){
            if(displaying)return
            if(inbound!=null){requestBack.set(true);return}
            scope.launch(Dispatchers.IO){
                if(active())runCatching{stream?.returnMouse()}.onFailure{scope.launch{finish("共享已断开")}}
            }
        }
        fun finish(text:String){
            if(!stopped.compareAndSet(false,true))return
            projection?.close(text)
            reason=text
            status="正在停止共享"
            scope.launch(Dispatchers.IO){
                runCatching{stream?.returnMouse()}
                channel?.closeGracefully(SynergyProtocol.exitFrame())
                runCatching{hid?.close()}
            }
        }
        private fun device(){
            check(valid()&&noticeOk)
            // Fixed executable and fixed descriptors. No shell arguments from peers.
            val p=ProcessBuilder("/system/bin/su","-c","exec /system/bin/hid -")
                .redirectOutput(File("/dev/null")).redirectError(File("/dev/null")).start()
            process=p
            val writer=TabletHid(p.outputStream)
            hid=writer
            check(valid()&&noticeOk)
            writer.register()
            val until=SystemClock.elapsedRealtime()+12000
            while(valid()&&noticeOk&&p.isAlive&&SystemClock.elapsedRealtime()<until){
                if(present()){ready=true;return}
                Thread.sleep(100)
            }
            error("HID unavailable")
        }
        private fun connect(gate:SynergyProtocol.SystemPad){
            check(active())
            phase="IDENTITY"
            val identity=computerIdentity(c,peer,pin)
            val signer=c.packageManager.getPackageInfo(c.packageName,
                PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!.apkContentsSigners.first()
            val digest=MessageDigest.getInstance("SHA-256").digest(signer.toByteArray())
                .joinToString(""){"%02X".format(it.toInt() and 255)}
            val decoder=SynergyProtocol.Stream(gate){frame->channel?.send(frame)}
            stream=decoder
            val listener=object:LyraChannel.Listener{
                override fun state(s:String){
                    phase=when{
                        s.contains("握手完成")->"SERVICE"
                        s.contains("已接受服务")->"PROXY"
                        s.contains("证书")->"CERTIFICATE"
                        else->"CONNECT"
                    }
                }
                override fun opened(){
                    check(active());opened=true;phase="OPEN"
                    android.util.Log.i("TabletKeys","OUT_OPEN")
                    update("键鼠通道已打开，等待电脑共享")
                }
                override fun received(data:ByteArray){if(active())decoder.receive(data)}
                override fun pollTransfer(){if(active())decoder.pollReturn()}
            }
            val ch=LyraChannel("pcmanager:synergy",LyraProtocol.channelUserInfo(c.packageName,digest),
                listener,LyraAccountAuth(identity),identity.discoveryId,Build.MODEL)
            channel=ch
            ch.use{check(active());it.run(peer.address,peer.port)}
        }
        private fun pad(ticket:SynergyProtocol.Request?=null,reverse:Boolean=false):SynergyProtocol.SystemPad{
            return object:SynergyProtocol.SystemPad{
                private val writer:TabletHid get()=checkNotNull(hid)
                override fun inputAllowed()=!displaying&&(inputRequested.isCompleted||keysLive())
                // Only the parent network loop owns the PC-initiated child.
                override fun exitRequested()=reverse&&stopped.get()&&!displaying
                override fun backgroundDisplay()=if(reverse&&automatic&&!inputRequested.isCompleted)
                    projection?.takeIf{it.active()} else null
                override fun prepareInput():Boolean{
                    if(displaying||!keysLive()||!owned()||!this@Session.active())return false
                    if(ready)return true
                    inputRequested.complete(Unit)
                    return false
                }
                // Stream, HID parser and edge tracker check the same grant many
                // times per packet. Share the expensive system checks for that
                // interval, but always check again immediately before output.
                private var checkedAt=0L
                private fun owned()=!reverse||(inbound===this&&PeerLinks.synergy?.second===this&&ticket?.live()==true)
                private fun outputAllowed()=ready&&!displaying&&owned()&&this@Session.active()
                override fun active():Boolean{
                    if(!owned()||!bound()||!noticeOk)return false
                    val now=System.nanoTime()
                    if(checkedAt!=0L&&now-checkedAt in 0L..6_000_000L)return true
                    if(!this@Session.active()){checkedAt=0L;return false}
                    checkedAt=now
                    return true
                }
                override fun inputWait()=KeyboardWait()
                override fun preferLan()=projection==null&&reverse&&automatic&&ticket!=null&&ticket===incoming&&
                    owned()&&this@Session.active()&&AutoLinks.preferLan(c,peer,pin)
                override fun lanReady(){
                    check(preferLan()&&lanReady.compareAndSet(false,true))
                }
                override fun request()=ticket
                override fun direct():DirectUpgrade.Join?{
                    if(!reverse||ticket==null||!active()||!PcDirect.permitted(c))return null
                    val lease=QuickReceive.reserveKeyboard(c){
                        active()&&PcDirect.permitted(c)&&!PeerLinks.receiving&&PeerLinks.lanInbox==null
                    }
                    if(lease!=null)android.util.Log.i("TabletKeys","DIRECT_RESERVED")
                    return lease
                }
                override fun takeBackRequest()=requestBack.getAndSet(false)
                override fun connected(){
                    check(active());opened=true;phase="IN_OPEN"
                    android.util.Log.i("TabletKeys","IN_OPEN")
                }
                override fun screenWidth()=TabletHid.span(c.resources.displayMetrics.widthPixels)
                override fun screenHeight()=TabletHid.span(c.resources.displayMetrics.heightPixels)
                private var mouseReady=false
                private val timings=MouseTiming()
                override fun status(s:String){if(!displaying)update(if(deciding)"正在识别电脑协同请求" else s)}
                override fun observed(type:Int,valid:Boolean){}
                override fun pointer(dx:Float,dy:Float,click:Boolean){}
                override fun key(h:Int,v:Int,click:Boolean){
                    if(!outputAllowed())return
                    val k=when{h<0->80;h>0->79;v<0->82;v>0->81;click->40;else->return}
                    writer.keyboard(0,intArrayOf(k,0,0,0,0,0))
                    writer.keyboard(0,IntArray(6))
                }
                override fun entered(x:Float,y:Float){
                    if(!outputAllowed())return
                    android.util.Log.i("TabletKeys","ENTER")
                    writer.release()
                    writer.mouse(if(x>.5f)32767 else -32767,if(y>.5f)32767 else -32767,0,0)
                    Thread.sleep(68)
                    if(outputAllowed())writer.mouse(TabletHid.inset(x,screenWidth()),TabletHid.inset(y,screenHeight()),0,0)
                    mouseReady=false
                }
                override fun keyboard(mods:Int,keys:IntArray){if(outputAllowed())writer.keyboard(mods,keys)}
                override fun mouse(x:Int,y:Int,buttons:Int,wheel:Int){
                    val at=System.nanoTime()
                    if(!outputAllowed())return
                    val start=System.nanoTime()
                    writer.mouse(x,y,buttons,wheel)
                    timings.record(at,start,System.nanoTime())
                    if(!mouseReady){
                        mouseReady=true
                        update("鼠标已接入 · 沿原路移回电脑，Esc 停止")
                    }
                }
                override fun released(){timings.flush();runCatching{writer.release()};android.util.Log.i("TabletKeys","LEAVE")}
                override fun ended(){scope.launch{finish(if(displaying)"电脑已结束投屏" else "电脑已退出共享")}}
            }
        }
        private suspend fun negotiate(){
            update("正在验证电脑，等待键鼠共享请求")
            suspend fun openLan(){
                val failure=runCatching{connect(pad())}.exceptionOrNull()
                if(stopped.get()||!valid())return
                val code=Regex("（(-?[0-9]{1,10})）").find(failure?.message.orEmpty())?.groupValues?.get(1)
                android.util.Log.i("TabletKeys","OUT_END "+phase+" "+(failure?.javaClass?.simpleName?:"closed")+" "+(code?:"-"))
                stream=null;channel=null
                if(opened||failure is java.security.GeneralSecurityException||phase=="CERTIFICATE"||phase=="IDENTITY")return
                // A refused PC session must not silently turn into a second
                // direction. On this manager a PC-initiated request may choose
                // Wi-Fi Direct instead of the already proven LAN channel.
                withContext(Dispatchers.Main.immediate){
                    finish(when(code){
                        "1"->"电脑暂未接受共享（1）。请先结束小米互传，确认电脑管家就绪后再试。"
                        null->"电脑键鼠服务暂未就绪。请等电脑管家启动完成后再点开启。"
                        else->"电脑未接受键鼠共享 · 状态 $code"
                    })
                }
                return
            }
            if(incoming==null){openLan();return}
            // Never race two directions. Only a selected pending request
            // retains an exact, single-use ticket.
            withContext(Dispatchers.Main.immediate){
                if(!active()||PeerLinks.route(peer)!==route||PeerLinks.synergy!=null||
                    PeerLinks.lanInbox!=null||PeerLinks.receiving)return@withContext
                val ticket=incoming
                if(PeerLinks.request(peer)!==ticket||!ticket.pending())return@withContext
                val gate=pad(ticket,true)
                inbound=gate
                PeerLinks.synergy=parent to gate
                phase="IN_WAIT"
                android.util.Log.i("TabletKeys","IN_WAIT")
                update("正在接通电脑发来的键鼠请求")
                val deadline=SystemClock.elapsedRealtime()+65000L
                while(!lanReady.get()&&gate.active()&&(opened||SystemClock.elapsedRealtime()<deadline))delay(100)
                if(lanReady.get()&&gate.active()&&!opened&&PeerLinks.synergy?.second===gate){
                    PeerLinks.synergy=null
                    inbound=null
                    return@withContext
                }
                if(!opened&&!stopped.get())finish("电脑发起的通道未接通，请改从平板开启全局共享")
            }
            if(lanReady.get()&&!opened&&!stopped.get()&&inbound==null){
                update("正在通过局域网接回同一台电脑")
                delay(550)
                val ok=withContext(Dispatchers.Main.immediate){
                    active()&&PeerLinks.route(peer)===route&&PeerLinks.pinned(peer)==pin&&
                        PeerLinks.request(peer)==null&&PeerLinks.synergy==null&&PeerLinks.lanInbox==null&&
                        !PeerLinks.receiving&&AutoLinks.preferLan(c,peer,pin)
                }
                if(ok){
                    android.util.Log.i("TabletKeys","LAN_HANDOFF")
                    openLan()
                }
            }
        }
        suspend fun run(){
            try{
                for(i in 0 until 15){
                    if(!valid())break
                    if(visible()){noticeOk=true;break}
                    delay(100)
                }
                if(!valid()||!noticeOk){finish("平板已锁定、连接变更或通知不可见，未开启共享");return}
                update("正在确认电脑协同类型")
                val work=scope.async(Dispatchers.IO){
                    runCatching{
                        coroutineScope {
                            val setup=launch {
                                inputRequested.await()
                                if(!active()||PeerLinks.route(peer)!==route||
                                    (automatic&&!AutoLinks.keyboardAllowed(c,peer,pin)))return@launch
                                update("正在启动系统鼠标和键盘")
                                device()
                                android.util.Log.i("TabletKeys","HID_READY")
                                update("系统键鼠已就绪，等待鼠标移入")
                            }
                            try{negotiate()}finally{setup.cancelAndJoin()}
                        }
                    }
                }
                while(!work.isCompleted&&!stopped.get()){
                    delay(350)
                    noticeOk=visible()
                    if(!valid()||PeerLinks.route(peer)!==route||!noticeOk||
                        !permitted()||
                        ready&&(process?.isAlive!=true||!present())){
                        finish("平板锁定、通知关闭或键鼠连接已中断")
                    }
                }
                if(!stopped.get())finish(when{
                    !ready&&inputRequested.isCompleted->"系统键鼠未就绪，请确认 KernelSU 已授权跨端智联"
                    phase=="IDENTITY"||phase=="CERTIFICATE"->"电脑证书核对未通过，请重新连接"
                    else->"电脑已结束共享 · $phase"
                })
                withTimeoutOrNull(1500){work.join()}
            }finally{
                stopped.set(true)
                projection?.close(reason)
                inbound?.let{owner->
                    if(PeerLinks.synergy?.second===owner)PeerLinks.synergy=null
                    owner.request()?.dismiss()
                }
                inbound=null
                incoming?.dismiss()
                withContext(NonCancellable+Dispatchers.IO){
                    channel?.close()
                    runCatching{hid?.close()}
                    process?.let { p->
                        runCatching{p.outputStream.close()}
                        if(!p.waitFor(800,TimeUnit.MILLISECONDS))p.destroy()
                    }
                }
                stopIntent.cancel();backIntent.cancel()
                if(current===this){current=null;last=reason;refresh?.invoke()}
            }
        }
    }
}
