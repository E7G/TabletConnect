// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.*
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.mutableStateMapOf
import local.tabletshare.R
import kotlinx.coroutines.*
import local.tabletshare.account.CredentialStore
import local.tabletshare.account.PairingIdentity
import local.tabletshare.lyra.*
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

// Main-thread session registry. Never restores or initiates a session from persisted endpoints.
internal object PeerLinks {
    data class View(val target: LanDiscovery.Target, val message: String,
                    val online: Boolean = false, val active: Boolean = true)
    val states = mutableStateMapOf<String, View>()
    class Reminder(val channel: LyraChannel, val slot: FileReminder, val item: ContinuityText.Item) {
        val token=java.util.UUID.randomUUID().toString()
    }
    val reminders = mutableStateMapOf<String,Reminder>()
    var setReminders: ((LanDiscovery.Target,Boolean)->Unit)? = null
    @Volatile var inbox: ExpressInbox.Gate? = null
    val requests = mutableStateMapOf<String,SynergyProtocol.Request>()
    fun request(peer:LanDiscovery.Target):SynergyProtocol.Request? =
        requests[peer.id]?.takeIf { it.pending() && route(peer)!=null }
    fun dismissRequest(id:String) { requests.remove(id)?.dismiss() }
    var setActions: ((LanDiscovery.Target,Boolean)->Unit)?=null
    @Volatile var synergy: Pair<LyraChannel,SynergyProtocol.Gate>? = null
    @Volatile var lanInbox: Pair<LyraChannel,ExpressInbox.Gate>? = null
    @Volatile var receiving = false
        private set
    private val bindings = mutableMapOf<String, Pair<LanDiscovery.Target,String>>()
    private val routes=mutableStateMapOf<String,PcSendRoute>()
    fun verified(target: LanDiscovery.Target, fullId: String) {
        dismissRequest(target.id)
        routes.remove(target.id)?.revoke()
        bindings[target.id] = target to fullId
        when(target.type) {
            4,14,21 -> routes[target.id]=PcSendRoute(target.type,target.id,fullId)
            1,2 -> routes[target.id]=PcSendRoute.forHandheld(target.type,target.id,fullId)
        }
    }
    fun unbind(target: LanDiscovery.Target) {
        FindPad.release(target)
        CenterPanelState.remove(target)
        if(bindings[target.id]?.first === target){
            PcTextSync.current?.takeIf { it.peer === target }?.let { PcTextSync.stop(it) }
            routes.remove(target.id)?.revoke()
            dismissRequest(target.id)
            bindings.remove(target.id)
        }
    }
    fun route(target:LanDiscovery.Target):PcSendRoute? =
        if(target.type==4 || target.type==14 || target.type==21) shareRoute(target) else null
    // Only the clipboard and its opt-in file hints extend to tablets.
    fun clipboardRoute(target:LanDiscovery.Target):PcSendRoute? =
        if (target.type==2) shareRoute(target) else route(target)
    // Phone file notices are limited to a visible, explicitly chosen session.
    // This does not enroll the phone in continuous text or background hints.
    fun fileClipboardRoute(target:LanDiscovery.Target):PcSendRoute? =
        if(target.type==1)shareRoute(target) else clipboardRoute(target)
    fun shareRoute(target:LanDiscovery.Target):PcSendRoute? {
        val ticket=routes[target.id] ?: return null
        if(!ticket.matches(ticket.token(),target.type,pinned(target)))return null
        return ticket.takeIf { TextSync.channels[target.id]?.lanEndpoint()!=null }
    }
    fun selectedSendPeer(token:String?):LanDiscovery.Target? {
        if(token.isNullOrEmpty())return null
        return states.values.singleOrNull { it.online && shareRoute(it.target)?.token()==token }?.target
    }
    fun shareShortcut(id:String?):PcSendRoute? {
        if(id.isNullOrEmpty())return null
        return states.values.mapNotNull { if(it.online)shareRoute(it.target) else null }
            .singleOrNull { it.selectedBy(id) }
    }
    fun pinned(target: LanDiscovery.Target): String? {
        val v=states[target.id] ?: return null
        if(!v.online || v.target !== target)return null
        return bindings[target.id]?.takeIf { it.first === target }?.second
    }
    private val activeReceivers = mutableSetOf<Any>()
    fun receiveMode(owner: Any, live: Boolean) {
        if (live) activeReceivers.add(owner) else activeReceivers.remove(owner)
        receiving = activeReceivers.isNotEmpty()
    }
    // UI discovery and background retry use the same session and binding gate.
    var onVisible: ((LanDiscovery.Target) -> Unit)? = null
    private val pending = mutableMapOf<String, Pair<LanDiscovery.Target, String>>()
    private const val STOP = "local.tabletshare.DISCONNECT"
    fun open(c: Context, peer: LanDiscovery.Target, name: String) {
        if (states[peer.id]?.active == true) return
        val saved=AutoLinks.entries(c)[peer.id]
        if(saved!=null && AutoLinks.paused(c,peer.id,saved))return
        states[peer.id] = View(peer,"正在连接…")
        pending[peer.id] = peer to name.ifBlank { Build.MODEL }
        try {
            c.startForegroundService(Intent(c,PeerLinkService::class.java).putExtra("id",peer.id))
        } catch (_: RuntimeException) {
            pending.remove(peer.id)
            states[peer.id] = View(peer,"无法启动互联服务，请在前台重试。",active=false)
        }
    }
    fun take(id: String) = pending.remove(id)
    fun disconnect(c: Context, id: String) {
        AutoLinks.forget(c,id)
        stopOne(c,id)
    }
    fun stopOne(c:Context,id:String) {
        pending.remove(id)
        PcTextSync.current?.takeIf { it.peer.id == id }?.let { PcTextSync.stop(it) }
        dismissRequest(id)
        routes.remove(id)?.revoke()
        TextSync.end(id)
        // Withdraw access immediately; do not wait for the service stop intent.
        TextSync.channels.remove(id)?.requestDisconnect()
        reminders.remove(id)
        bindings.remove(id)
        states.remove(id)
        runCatching {
            c.startService(Intent(c,PeerLinkService::class.java).setAction(STOP).putExtra("id",id))
        }
    }
    fun clear(c: Context) {
        AutoLinks.forgetAll(c)
        stopAll(c)
    }
    fun stopAll(c: Context) {
        PcTextSync.stop()
        TextSync.current?.let { TextSync.end(it.id) }
        TextSync.channels.values.forEach { it.requestDisconnect() }
        TextSync.channels.clear()
        bindings.clear()
        reminders.clear()
        pending.clear()
        routes.values.forEach { it.revoke() }
        routes.clear()
        requests.keys.toList().forEach(::dismissRequest)
        states.clear()
        c.stopService(Intent(c,PeerLinkService::class.java))
    }
    private val stateVersionLock = Any()
    fun nextStateVersion(c: Context): Long = synchronized(stateVersionLock) {
        val prefs = c.getSharedPreferences("lyra_state_version", Context.MODE_PRIVATE)
        val saved = prefs.getLong("version", 0L)
        val next = LyraNetworking.nextStateVersion(saved)
        prefs.edit().putLong("version", next).apply()
        next
    }
    fun stopping(i: Intent?) = i?.action == STOP && i.getStringExtra("id")!=null
}

class PeerLinkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private class Session(val target: LanDiscovery.Target, val pin: String?) {
        val link = AtomicReference<LyraChannel?>()
        val synced = AtomicBoolean(false)
        val slot = FileReminder()
        @Volatile var wantsReminders = false
        @Volatile var actions=false
        var centerWorker:Job?=null
        var job: Job? = null
        @Volatile var revoked=false
        fun end() {
            revoked=true
            centerWorker?.cancel()
            PeerLinks.unbind(target)
            wantsReminders=false
            slot.enable(false)
            PeerLinks.reminders.remove(target.id)
            if (synced.get()) link.get()?.requestDisconnect()
            else job?.cancel()
        }
    }
    @Volatile private var battery:DevicePower?=null
    private val powerMonitor=LocalPower{battery=it}
    private var draining = 0
    private val sessions = mutableMapOf<String,Session>()
    override fun onBind(intent: Intent?) = null
    private val discovery by lazy { LanDiscovery(this) }
    private val net by lazy { getSystemService(ConnectivityManager::class.java) }
    private var retry: Job? = null
    private var misses = 0
    @Volatile private var wifi: Network? = null
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            scope.launch {
                wifi = network
                misses = 0
                plan(300)
            }
        }
        override fun onLost(network: Network) {
            scope.launch {
                if (network != wifi) return@launch
                wifi = null
                discovery.stop()
                retry?.cancel()
                sessions.values.toList().forEach { it.link.get()?.close() }
            }
        }
    }
    private val screenOff = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                PhoneRelayWatch.stop()
                GlobalKeyboard.stop()
                PcTextSync.stop()
                TextSync.current?.let { TextSync.end(it.id) }
                QuickReceive.cancel()
                sessions.values.forEach { it.slot.enable(false) }
                PeerLinks.reminders.clear()
                PeerLinks.requests.keys.toList().forEach(PeerLinks::dismissRequest)
                refresh()
            }
        }
    }
    override fun onCreate() {
        super.onCreate()
        powerMonitor.register(this)
        PhoneRelayWatch.clearOrphans(this)
        registerReceiver(screenOff,android.content.IntentFilter(Intent.ACTION_SCREEN_OFF),Context.RECEIVER_NOT_EXPORTED)
        PcTextSync.changed = ::refresh
        // Do not republish share shortcuts and clipboard prompts on every chunk.
        QuickReceive.changed = ::refreshNotification
        GlobalKeyboard.service=scope
        GlobalKeyboard.refresh=::refreshNotification
        PeerLinks.onVisible = ::resumeKnown
        PeerLinks.setReminders={peer,on ->
            val s=sessions[peer.id]
            if(s!=null && s.target===peer && s.synced.get() && (!on||PeerLinks.clipboardRoute(peer)!=null)){
                s.wantsReminders=on
                if(!on){
                    s.slot.enable(false)
                    PeerLinks.reminders.remove(peer.id)
                }
                refresh()
            }
        }
        PeerLinks.setActions={peer,on->
            val session=sessions[peer.id]
            if(session!=null && session.target===peer && session.synced.get()){
                session.actions=on
                if(!on){
                    PeerLinks.dismissRequest(peer.id)
                    refresh()
                }
            }
        }
        net.registerNetworkCallback(NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),callback)
    }
    private fun missing() = AutoLinks.automatic(this).filterKeys { !sessions.containsKey(it) }
    private fun resumeKnown(t: LanDiscovery.Target) {
        if (wifi == null || needsLan() || !AutoLinks.enabled(this)) return
        val binding = missing()[t.id] ?: return
        if (!binding.startsWith(t.type.toString()+":")) return
        start(t,ShareDeviceSettings.load(this).name,binding.substringAfter(':'))
        refresh()
    }
    private fun plan(wait: Long) {
        retry?.cancel()
        if (wifi == null || !AutoLinks.enabled(this) || missing().isEmpty()) {
            discovery.stop()
            return
        }
        retry = scope.launch {
            delay(wait)
            if (needsLan() || wifi == null || missing().isEmpty()) return@launch
            discovery.startOverview(object: LanDiscovery.Listener {
                override fun found(t: LanDiscovery.Target) = resumeKnown(t)
                override fun status(text: String) = Unit
            })
            delay(16000)
            misses = minOf(5,misses+1)
            plan(minOf(45000L,2000L shl misses))
        }
    }
    private fun start(t: LanDiscovery.Target, name: String, pin: String?) {
        if (sessions.containsKey(t.id)) return
        val session = Session(t,pin)
        sessions[t.id] = session
        PeerLinks.states[t.id] = PeerLinks.View(t, if (pin != null) "正在自动重连…" else "正在验证…")
        session.job = scope.launch { runLink(session,name) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra("id")
        if(intent?.action?.startsWith(FindPad.STOP)==true){
            FindPad.stopIf(intent.action)
        } else if (intent?.action?.startsWith(GlobalKeyboard.ACTION)==true) {
            GlobalKeyboard.action(intent.action)
        } else if (intent?.action?.startsWith(QuickReceive.STOP_PREFIX) == true) {
            intent.action?.let { QuickReceive.stopIfCurrent(it) }
        } else if (intent?.action?.startsWith(PcTextSync.STOP) == true) {
            PcTextSync.current?.takeIf { it.action == intent.action }?.let { PcTextSync.stop(it) }
            // Never route this action through DISCONNECT, which also forgets devices.
        } else if (id!=null && PeerLinks.stopping(intent)) {
            // The confirmed UI already removed the selected binding. Never
            // treat a stale service action as permission to forget all peers.
            PeerLinks.states.remove(id)
            sessions.remove(id)?.let { old ->
                draining++
                old.end()
                scope.launch {
                    old.job?.join()
                    draining--
                    refresh()
                }
            }
        } else if (id != null) {
            val request = PeerLinks.take(id)
            if (request != null && !sessions.containsKey(id)) {
                val pinned = AutoLinks.entries(this)[id]
                if(pinned!=null && AutoLinks.paused(this,id,pinned)) PeerLinks.states.remove(id)
                else if (pinned == null || pinned.startsWith(request.first.type.toString()+":"))
                    start(request.first,request.second,pinned?.substringAfter(':'))
                else PeerLinks.states[id] = PeerLinks.View(request.first,"设备类型与记录不符",active=false)
            }
        }
        refresh()
        plan(200)
        return if (AutoLinks.enabled(this)) START_STICKY else START_NOT_STICKY
    }

    private val fileNotices=FileNotices()
    private val shareTargets=ShareTargets()
    private fun refresh() {
        fileNotices.update(this)
        shareTargets.refresh(this)
        refreshNotification()
    }
    private fun refreshNotification() {
        if (sessions.isEmpty() && missing().isEmpty()) {
            if (draining > 0) return
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        val channel = PcTextSync.CHANNEL
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel,"跨端智联",NotificationManager.IMPORTANCE_LOW))
        val open=centerIntent(this,53,false)
        val manage=centerIntent(this,54,true)
        val count = sessions.values.count { it.synced.get() }
        val grant = PcTextSync.current
        val pcAuto=sessions.values.any { session ->
            !session.revoked && session.synced.get() && QuickReceive.pcAuto(this,session.target)
        }
        val keys=GlobalKeyboard.current
        val label = if(keys!=null) "全局键鼠 · "+keys.status
            else if(grant != null) "正在接收${grant.peer.kind}文字 · 熄屏或断线即停止"
            else if(QuickReceive.message!=null) QuickReceive.message.orEmpty()
            else if(PeerLinks.reminders.isNotEmpty()) "有文件待确认 · 点按打开设备中心"
            else if(PeerLinks.requests.values.any{it.pending()}) "电脑请求键鼠协同 · 打开设备中心确认"
            else if (sessions.isEmpty()) "等待已验证设备上线" else if (count == 0) "正在验证附近设备…" else "已同步 " + count + " 台设备" +
                (if(pcAuto)" · 电脑自动收件已开启" else if(sessions.values.any { it.wantsReminders }) " · 文件提醒已开启" else "")
        val builder = Notification.Builder(this,channel)
            .setSmallIcon(R.drawable.ic_connect_tile).setContentTitle("跨端智联")
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentText(label).setContentIntent(open).setOnlyAlertOnce(true).setOngoing(true)
        if(keys!=null){
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentTitle("键鼠共享 · "+keys.peer.name)
                .addAction(Notification.Action.Builder(null,"停止共享",keys.stopIntent).build())
                .addAction(Notification.Action.Builder(null,"移回电脑",keys.backIntent).build())
        }
        if (grant != null) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .setWhen(System.currentTimeMillis() + PcTextWindow.DURATION_MS -
                    (SystemClock.elapsedRealtime() - grant.start))
                .setUsesChronometer(true).setChronometerCountDown(true)
                .addAction(Notification.Action.Builder(null,"停止接收文字",grant.stop).build())
        } else if(keys==null)builder.addAction(Notification.Action.Builder(null,"管理连接",manage).build())
        QuickReceive.stopIntent()?.let { action ->
            val stop=PendingIntent.getService(this, 56, Intent(this,PeerLinkService::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
            builder.addAction(Notification.Action.Builder(null,"取消收件",stop).build())
        }
        if(grant==null&&keys==null) {
            if(QuickReceive.message!=null&&QuickReceive.detail.isNotEmpty()){
                builder.setStyle(Notification.BigTextStyle().bigText(label+"\n"+QuickReceive.detail))
            }
            QuickReceive.percent?.let { builder.setProgress(100,it.coerceAtLeast(0),it<0) }
            if(QuickReceive.savedBatch) {
                val downloads=Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if(downloads.resolveActivity(packageManager)!=null){
                    val view=PendingIntent.getActivity(this,57,downloads,PendingIntent.FLAG_IMMUTABLE)
                    builder.addAction(Notification.Action.Builder(null,"查看下载",view).build())
                }
            }
        }
        startForeground(PcTextSync.NOTIFICATION,builder.build())
    }

    private suspend fun runLink(s: Session,name: String) {
        val target = s.target
        val id = target.id
        var status = "正在检查设备证书"
        fun show(msg: String) {
            if (sessions[id] !== s || PeerLinks.states[id]?.active != true) return
            status = msg
            PeerLinks.states[id] = PeerLinks.View(target,msg,s.synced.get())
        }
        val task = scope.async(Dispatchers.IO) {
            runCatching {
                runInterruptible {
                    val credential = CredentialStore(applicationContext).load() ?: throw GeneralSecurityException()
                    val own = PairingIdentity(applicationContext,credential,id,target.type)
                    s.pin?.let { own.requireFullId(it) }
                    val pc=target.type==4||target.type==14||target.type==21
                    // This peer is authenticated before opened(). Only phone
                    // sessions support the local CAST handoff/desktop sink.
                    val phoneRelay=target.type==1 && mediaAvailable(applicationContext)
                    val lock=getSystemService(KeyguardManager::class.java)
                    val power=getSystemService(android.os.PowerManager::class.java)
                    fun remindersAllowed() = (pc||target.type==2) && s.wantsReminders && !s.revoked && s.synced.get() &&
                        power.isInteractive && !lock.isDeviceLocked && TextSync.channels[id]===s.link.get() &&
                        s.link.get()?.lanEndpoint()!=null
                    val invitation=object:SynergyProtocol.Invitation{
                        override fun foreground():SynergyProtocol.Gate? {
                            val grant=PeerLinks.synergy?:return null
                            return grant.second.takeIf { grant.first===s.link.get()&&it.active() }
                        }
                        override fun active():Boolean{
                            val link=s.link.get()?:return false
                            if(!pc||s.revoked||!s.synced.get()||TextSync.channels[id]!==link)return false
                            val grant=PeerLinks.synergy
                            if(grant?.first===link && grant.second is SynergyProtocol.SystemPad)
                                return grant.second.active()
                            return (s.actions||foreground()!=null)&&power.isInteractive&&!lock.isDeviceLocked&&
                                link.lanEndpoint()!=null
                        }
                        override fun pending(request:SynergyProtocol.Request){
                            scope.launch{
                                if(sessions[id]!==s||!active()||!s.actions||!request.pending()||
                                    PeerLinks.route(target)==null){
                                    request.dismiss()
                                    return@launch
                                }
                                PeerLinks.requests.put(id,request)?.dismiss()
                                if(!s.revoked && s.synced.get() && s.link.get()===TextSync.channels[id] &&
                                    PeerLinks.pinned(target)==own.verifiedPeer()){
                                    GlobalKeyboard.requested(applicationContext,target,request)
                                }
                                refresh()
                                try{
                                    while(request.pending() && sessions[id]===s && active() &&
                                        s.actions && PeerLinks.route(target)!=null)delay(150)
                                }finally{
                                    if(request.pending())request.dismiss()
                                    if(PeerLinks.requests[id]===request){
                                        PeerLinks.requests.remove(id)
                                        refresh()
                                    }
                                }
                            }
                        }
                        override fun status(message:String){
                            foreground()?.status(message)
                        }
                    }
                    // Only the *current* verified channel is eligible. Its child
                    // must separately prove possession of the parent's key.
                    val handheld=target.type==1 || target.type==2
                    fun pcRadio(child:Boolean):Boolean {
                        if(!pc||s.revoked)return false
                        val link=s.link.get()?:return false
                        return AutoLinks.computerRadio(applicationContext,id,target.type,s.pin,
                            own.verifiedPeer(),s.synced.get(),TextSync.channels[id]===link,child)
                    }
                    fun handheldDirect()=handheld && !s.revoked && s.synced.get() &&
                        AutoLinks.handheldDirect(applicationContext,id,target.type,own.verifiedPeer())
                    val automatic=QuickReceive.gate(applicationContext, type=target.type, trustedDirect={
                        handheldDirect() || (pc && s.synced.get() && !s.revoked &&
                            AutoLinks.rememberedComputer(applicationContext,id,target.type,own.verifiedPeer()))
                    }) {
                        val link=s.link.get()
                        !s.revoked && s.synced.get() && link!=null &&
                            TextSync.channels[id]===link && link.lanEndpoint()!=null
                    }
                    val combined=LyraChannel.Services(automatic,invitation)
                    val mobilePresence = if(handheld) LyraNetworking.SharePresence() else null
                    val centerGate=CenterChannel(object:CenterChannel.Host {
                        override fun live():Boolean {
                            if(!s.synced.get()||s.revoked)return false
                            val ch=s.link.get()?:return false
                            return TextSync.channels[id]===ch && ch.lanEndpoint()!=null &&
                                AutoLinks.centerBound(applicationContext,target,own.verifiedPeer())
                        }
                        override fun percent()=battery?.percent?:-1
                        override fun plugged()=battery?.plugged?:-1
                        // Level and cable must come from a single battery broadcast.
                        override fun powerState()=battery?.let{CenterChannel.packPower(it.percent,it.plugged)}?:-1
                        override fun queryBattery()=handheld
                        override fun phonePeer()=target.type==1
                        override fun desktop()=pc
                        override fun observed(percent:Int,plug:Int){
                            scope.launch {
                                if(sessions[id]===s&&live()){
                                    CenterPanelState.record(target,percent,plug)
                                    if(target.type==1)android.util.Log.i("TabletCenter","PHONE_POWER_RECEIVED")
                                }
                            }
                        }
                        override fun allowsRing()=live() && AutoLinks.ringAllowed(applicationContext,target,own.verifiedPeer())
                        override fun ring(method:Int)=FindPad.handle(applicationContext,target,method,
                            {AutoLinks.alarmAllowed(applicationContext,target,own.verifiedPeer())}){allowsRing()}
                    })
                    val listener = object : LyraChannel.Listener {
                        // Do not use the PC service profile for tablets. Only their physical
                        // Networking transport is shared (KCP over the current WLAN).
                        // Cheap selector only. CenterChannel rechecks the exact live
                        // binding before accepting a child and every command.
                        override fun center()=if(s.synced.get()&&!s.revoked)centerGate else null
                        private var centerPublished=false
                        // The sender's device center may have one channel per
                        // peer type. Never dial for a passive background update.
                        private val probe=CenterChannel.Probe()
                        private fun ensurePower(){
                            if(target.type!=1)return
                            val service=mobilePresence?:return
                            val parent=s.link.get()?:return
                            val seen=CenterPanelState.visible(target)
                            if(!probe.schedule(SystemClock.elapsedRealtime(),seen,
                                    seen&&service.centerAvailable()&&centerGate.active()&&!centerGate.hasInbound()))return
                            scope.launch {
                                if(sessions[id]!==s||s.revoked||s.centerWorker?.isActive==true){
                                    probe.finished();return@launch
                                }
                                val worker=launch(start=CoroutineStart.LAZY) worker@{
                                    fun current()=service.centerAvailable()&&TextSync.channels[id]===parent&&centerGate.active()
                                    delay(1500)
                                    if(!current()||!CenterPanelState.visible(target)||centerGate.hasInbound()||
                                        CenterPanelState.recent(target)||CenterPanelState.manualBusy(target)||
                                        CenterPanelState.refusal(target)!=null)return@worker
                                    val client=CenterDuplex(centerGate,::current)
                                    CenterPanelState.clients[target]=client
                                    try{
                                        client.run(applicationContext,target,own.verifiedPeer(),parent)
                                    }catch(e:CancellationException){throw e}
                                    catch(e:LyraChannel.ProfileDeclinedException){
                                        if(sessions[id]===s&&current())CenterPanelState.declined(target,e.status)
                                    }catch(e:Exception){
                                        android.util.Log.i("TabletCenter",when(e){
                                            is LyraChannel.PeerClosedException -> "PHONE_PEER_CLOSED"
                                            is java.net.SocketTimeoutException -> "PHONE_CHANNEL_TIMEOUT"
                                            else -> "PHONE_CHANNEL_ENDED"
                                        })
                                    }finally{
                                        CenterPanelState.clients.remove(target,client)
                                    }
                                }
                                s.centerWorker=worker
                                worker.invokeOnCompletion {
                                    if(s.centerWorker===worker)s.centerWorker=null
                                    probe.finished()
                                }
                                worker.start()
                            }
                        }
                        override fun syncOverLan()=pc || target.type==2 || target.type==1
                        override fun wifiCapabilities()=if(pcRadio(false) ||
                            (handheld && !s.revoked && QuickReceive.enabled(applicationContext) &&
                                (handheldDirect() || (!s.synced.get() && s.pin?.let{AutoLinks.handheldDirect(applicationContext,id,target.type,it)}==true))))
                            PcDirect.capabilities(applicationContext) else 0
                        override fun directCapabilities():Int {
                            val link=s.link.get()?:return 0
                            if(s.revoked||!s.synced.get()||TextSync.channels[id]!==link||link.lanEndpoint()==null)return 0
                            if(!pcRadio(true)&&!(handheldDirect()&&QuickReceive.enabled(applicationContext)))return 0
                            return PcDirect.capabilities(applicationContext)
                        }
                        override fun wlanChannel(local:java.net.InetAddress):Int {
                            if(s.revoked || (!pcRadio(true)&&!handheldDirect()))return 0
                            val wlan=wifi ?: return 0
                            return runCatching {
                                // Report the interface used by this authenticated LAN peer,
                                // not a new Wi-Fi Direct group or a stale scan result.
                                if(net.getLinkProperties(wlan)?.linkAddresses?.any{it.address==local}!=true)
                                    return 0
                                val info=net.getNetworkCapabilities(wlan)?.transportInfo as? WifiInfo
                                    ?: return 0
                                ScanResult.convertFrequencyMhzToChannelIfSupported(info.frequency)
                                    .takeIf{it in 1..233} ?: 0
                            }.getOrDefault(0)
                        }
                        override fun peerLabel() = target.name
                        override fun packageLabel() = this@PeerLinkService.packageName
                        override fun receiver(): LyraChannel.Receiver? {
                            val parent=s.link.get() ?: return null
                            if(!s.synced.get() || s.revoked || TextSync.channels[id]!==parent)return null
                            val selected=PeerLinks.lanInbox
                            // A pre-armed system keyboard may advertise alongside
                            // the file service. Only its own child can consume it.
                            val exclusive=PeerLinks.synergy?.takeUnless{it.second is SynergyProtocol.SystemPad}
                            return combined.forSession(parent,pc,selected?.first,selected?.second,
                                PeerLinks.receiving,PeerLinks.inbox,exclusive?.first)
                        }
                        override fun state(message: String) {
                            scope.launch { if (!s.synced.get()) show(message) }
                        }
                        private var clipEnabled = false
                        private var published = false
                        private var keysPublished = false
                        private var handheldFast=false
                        private var pcFast=false
                        private var pcCheckAt=0L
                        private var announced: ByteArray? = null
                        private fun continuousText() = (pc || target.type==2) && s.synced.get() &&
                            PcTextSync.live(id,s.link.get()) && power.isInteractive && !lock.isDeviceLocked &&
                            s.link.get()?.lanEndpoint()!=null
                        private fun clipboardAvailable():Boolean {
                            val live=TextSync.live(id,s.link.get())
                            val watch=remindersAllowed()
                            s.slot.enable(watch && !live)
                            return s.synced.get() && (live || watch || continuousText())
                        }
                        private fun announce(on: Boolean,keys:Boolean=false) {
                            clipEnabled = clipboardAvailable()
                            val fast=(pc||on)&&wifiCapabilities()!=0
                            val centerOn=centerGate.active()
                            val outgoing = LyraNetworking.announce(own.installationId,
                                credential.userId,name,Build.MODEL,own,phoneRelay,on,
                                PeerLinks.nextStateVersion(this@PeerLinkService),clipEnabled,pc,
                                if(s.synced.get() && (on||keys)) s.link.get()?.lanEndpoint() else null,keys,fast,centerOn)
                            val nextFast=handheld&&fast
                            s.link.get()!!.send(outgoing)
                            if(pc){
                                pcFast=fast
                                pcCheckAt=SystemClock.elapsedRealtime()+5000
                            }
                            if(nextFast!=handheldFast){
                                val peer=if(target.type==2)"TABLET" else "PHONE"
                                android.util.Log.i("TabletInbox",peer+(if(nextFast)"_DIRECT_READY" else "_LAN_ONLY"))
                            }
                            handheldFast=nextFast
                            announced = outgoing
                            centerPublished=centerOn
                            published = on
                            keysPublished = keys
                        }
                        override fun opened() {
                            state("双方证书握手完成，等待设备同步回执")
                            // Publish only after peerAccepted binds this exact session.
                            announce(false)
                        }
                        override fun updateServices() {
                            if (!s.synced.get()) return
                            // Wait for the main thread to publish the full binding
                            // and this exact channel before the first PC update.
                            if(pc && (s.revoked || s.link.get()!==TextSync.channels[id]))return
                            ensurePower()
                            val owner=receiver()
                            val live = owner is ExpressInbox.Gate || owner===combined
                            val keys = owner is SynergyProtocol.Invitation || owner===combined
                            val refresh=mobilePresence?.refresh(SystemClock.elapsedRealtime(),live)==true
                            val now=SystemClock.elapsedRealtime()
                            val changed=if(pc && now>=pcCheckAt){
                                pcCheckAt=now+5000
                                pcFast!=(wifiCapabilities()!=0)
                            }else handheld && handheldFast!=(live && automatic.directEnabled() && wifiCapabilities()!=0)
                            if (centerPublished!=centerGate.active() || live != published || keys != keysPublished ||
                                clipboardAvailable() != clipEnabled || refresh || changed) {
                                announce(live,keys)
                                if(refresh)android.util.Log.i("TabletInbox","PRESENCE_REFRESH")
                            }
                        }
                        @Volatile private var available = ""
                        private fun connectedMessage() =
                            "设备证书和同步回执已验证，正在后台保持连接。" +
                                if(available.isEmpty()) "" else if(pc) "\n电脑公布的服务："+available+"（不等于已开启）" else "\n"+available
                        override fun received(message: ByteArray) {
                            if (message.firstOrNull()?.toInt() == 1 && s.synced.get() && clipEnabled) {
                                try {
                                    if(TextSync.live(id,s.link.get()))TextSync.accept(id,s.link.get(),message)
                                    else {
                                        if(continuousText())PcTextSync.offer(id,s.link.get(),message)
                                        if(remindersAllowed())s.slot.observe(message,SystemClock.elapsedRealtime())
                                        else s.slot.enable(false)
                                    }
                                } finally { message.fill(0) }
                                return
                            }
                            if (message.firstOrNull()?.toInt() != 0) return
                            val reply = LyraNetworking.respondToSync(message,target.type,
                                own.verifiedPeer(),credential.userId,announced)
                            if(mobilePresence!=null){
                                val caps=LyraNetworking.shareCapabilities(message,target.type,own.verifiedPeer(),
                                    credential.userId,mobilePresence,SystemClock.elapsedRealtime())
                                if(caps.isNotEmpty()&&caps!=available){
                                    available=caps
                                    if(target.type==1)android.util.Log.i("TabletInbox",when{
                                        caps.contains("文件通道")->"PHONE_SERVICE_READY"
                                        caps.contains("已公布小米互传")->"PHONE_SERVICE_LIST"
                                        else->"PHONE_SERVICE_IDLE"
                                    })
                                    if(s.synced.get())scope.launch{show(connectedMessage())}
                                }
                            }
                            if(pc){
                                val advertised=LyraNetworking.computerServices(message,target.type,
                                    own.verifiedPeer(),credential.userId)
                                if(advertised!=available && advertised.isNotEmpty()){
                                    available=advertised
                                    val summary=connectedMessage()
                                    if(s.synced.get())scope.launch {show(summary)}
                                }
                            }
                            if (reply != null) {
                                s.link.get()!!.send(reply)
                                return
                            }
                            if (!s.synced.get() && LyraNetworking.peerAccepted(message,target.type,
                                own.verifiedPeer(),credential.userId) && s.synced.compareAndSet(false,true)) {
                                scope.launch {
                                    if (sessions[id] === s && !s.revoked && PeerLinks.states[id]?.active == true) {
                                        PeerLinks.verified(target,own.verifiedPeer())
                                        AutoLinks.remember(this@PeerLinkService,target,own.verifiedPeer())
                                        TextSync.channels[id] = s.link.get()!!
                                        s.wantsReminders=(pc||target.type==2) && AutoLinks.fileReminders(this@PeerLinkService,id,
                                            target.type.toString()+":"+own.verifiedPeer())
                                        s.actions=pc&&AutoLinks.showPcActions(this@PeerLinkService,id,own.verifiedPeer())
                                        misses = 0
                                        show(connectedMessage())
                                        refresh()
                                    }
                                }
                            }
                        }
                    }
                    val channel = LyraChannel("00150323",ByteArray(0),listener,LyraAccountAuth(own),
                        own.discoveryId,name)
                    s.link.set(channel)
                    channel.use { if(!s.revoked)it.run(target.address,target.port) }
                }
            }
        }
        var reason = "对端已关闭连接。"
        try {
            val start = SystemClock.elapsedRealtime()
            while (!task.isCompleted) {
                delay(250)
                if(sessions[id]===s)PcTextSync.tick(this@PeerLinkService,target)
                if(sessions[id]===s && !s.revoked && s.wantsReminders){
                    val ch=s.link.get()
                    val item=s.slot.peek(SystemClock.elapsedRealtime())
                    if(PeerLinks.reminders[id]?.item!==item){
                        if(item!=null && ch!=null && TextSync.channels[id]===ch && !TextSync.live(id,ch))
                            PeerLinks.reminders[id]=PeerLinks.Reminder(ch,s.slot,item)
                        else PeerLinks.reminders.remove(id)
                        refresh()
                    }
                }
                val expired = if (s.synced.get()) s.link.get()?.idleExpired()==true
                    else SystemClock.elapsedRealtime() - start > 35000L
                if (expired) {
                    reason = if (s.synced.get()) "设备已离线。" else "验证超时，请检查对端是否需要确认。"
                    return
                }
            }
            task.await().getOrThrow()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reason = when (e) {
                is GeneralSecurityException -> "证书或账号验证失败，请确认两端登录了同一小米账号。"
                is LyraChannel.PeerClosedException -> "对端已关闭连接。"
                is IllegalArgumentException -> "未接受设备同步，或格式不兼容。"
                else -> "连接中断，请检查 WLAN 和互联开关。"
            }
            if (!s.synced.get()) reason += "\n上一步：" + status
        } finally {
            s.centerWorker?.cancel()
            s.slot.enable(false)
            if(sessions[id]===s)PeerLinks.reminders.remove(id)
            s.link.get()?.let { if (TextSync.channels.remove(id,it)) {
                PeerLinks.unbind(target)
                TextSync.end(id)
            } }
            task.cancel()
            s.link.get()?.close()
            if (sessions[id] === s) {
                sessions.remove(id)
                if (PeerLinks.states[id]?.active == true)
                    PeerLinks.states[id] = PeerLinks.View(target,reason,active=false)
                refresh()
                plan(if(s.synced.get()) 850L else minOf(120000L,4000L shl minOf(misses++,5)))
            }
        }
    }

    override fun onDestroy() {
        PhoneRelayWatch.stop()
        GlobalKeyboard.stop()
        GlobalKeyboard.refresh=null
        GlobalKeyboard.service=null
        QuickReceive.changed=null
        QuickReceive.cancel()
        PcTextSync.changed=null
        PcTextSync.stop()
        FindPad.stop()
        unregisterReceiver(powerMonitor)
        unregisterReceiver(screenOff)
        PeerLinks.onVisible = null
        PeerLinks.setActions=null
        PeerLinks.setReminders=null
        PeerLinks.reminders.clear()
        fileNotices.update(this)
        runCatching { net.unregisterNetworkCallback(callback) }
        retry?.cancel()
        discovery.stop()
        val old = sessions.values.toList()
        sessions.clear()
        old.forEach { PeerLinks.states.remove(it.target.id); it.end() }
        shareTargets.clear(this)
        scope.cancel()
        super.onDestroy()
    }
}
