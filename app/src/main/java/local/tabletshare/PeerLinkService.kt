// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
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
    // The visible phone card or its explicit notification watch owns the
    // only local notification grant. It is
    // never restored when another device or a replacement channel appears.
    val phoneNotices=AtomicReference<PhoneTopic?>()
    fun endNotices(grant:PhoneTopic){
        phoneNotices.compareAndSet(grant,null)
        grant.close()
    }
    data class View(val target: LanDiscovery.Target, val message: String,
                    val online: Boolean = false, val active: Boolean = true)
    val states = mutableStateMapOf<String, View>()
    class Reminder(val channel: LyraChannel, val slot: FileReminder, val item: ContinuityText.Item) {
        val token=java.util.UUID.randomUUID().toString()
    }
    val reminders = mutableStateMapOf<String,Reminder>()
    var reminderSlot: ((LanDiscovery.Target,LyraChannel)->FileReminder?)? = null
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
        PhoneNoticeWatch.tokenFor(target)?.let{PhoneNoticeWatch.stopIf(it)}
        FindPad.release(target)
        CenterPanelState.remove(target)
        if(bindings[target.id]?.first === target){
            PcTextSync.detach(target.id,target)
            routes.remove(target.id)?.revoke()
            dismissRequest(target.id)
            bindings.remove(target.id)
        }
    }
    fun route(target:LanDiscovery.Target):PcSendRoute? =
        if(target.type==4 || target.type==14 || target.type==21) shareRoute(target) else null
    // Clipboard scope is distinct from PC-only projection and input.
    // This selector does not grant writes, content requests or subscriptions.
    fun clipboardRoute(target:LanDiscovery.Target):PcSendRoute? =
        if(ContinuityText.supportsPeer(target.type))shareRoute(target) else null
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
        PcTextSync.detach(id)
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
        @Volatile var centerWorker:Job?=null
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
    private var checkRestore = true
    private val reconnectPolicy=ReconnectPolicy.Discovery()
    private val screenPower by lazy { getSystemService(android.os.PowerManager::class.java) }
    @Volatile private var wifi: Network? = null
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            scope.launch {
                if(wifi!=network){
                    reconnectPolicy.reset()
                    checkRestore=true
                }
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
            if(intent.action==Intent.ACTION_SCREEN_ON || intent.action==Intent.ACTION_USER_PRESENT){
                misses=0
                if(missing().isNotEmpty())plan(100)
                return
            }
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                PhoneNoticeWatch.stop()
                PeerLinks.phoneNotices.get()?.let{PeerLinks.endNotices(it)}
                PhoneRelayWatch.stop()
                GlobalKeyboard.stop()
                PcTextSync.stop()
                TextSync.current?.let { TextSync.end(it.id) }
                QuickReceive.cancel()
                sessions.values.forEach { it.slot.enable(false) }
                PeerLinks.reminders.clear()
                PeerLinks.requests.keys.toList().forEach(PeerLinks::dismissRequest)
                discovery.stop()
                plan(500)
                refresh()
            }
        }
    }
    override fun onCreate() {
        super.onCreate()
        powerMonitor.register(this)
        PhoneRelayWatch.clearOrphans(this)
        PhoneNoticeWatch.clearOrphans(this)
        registerReceiver(screenOff,android.content.IntentFilter(Intent.ACTION_SCREEN_OFF).apply{
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        },Context.RECEIVER_NOT_EXPORTED)
        PcTextSync.changed = ::refreshNotification
        // Do not republish share shortcuts and clipboard prompts on every chunk.
        QuickReceive.changed = ::refreshNotification
        GlobalKeyboard.service=scope
        GlobalKeyboard.refresh=::refreshNotification
        PeerLinks.onVisible = ::resumeKnown
        PeerLinks.reminderSlot={peer,ch ->
            sessions[peer.id]?.takeIf { it.target===peer && it.link.get()===ch &&
                it.synced.get() && !it.revoked }?.slot
        }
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
        if (!binding.startsWith(t.type.toString()+":")||
            !reconnectPolicy.due(binding,SystemClock.elapsedRealtime())) return
        start(t,ShareDeviceSettings.load(this).name,binding.substringAfter(':'))
        if(missing().isEmpty()){discovery.stop();retry?.cancel()}
        refresh()
    }
    private fun plan(wait: Long) {
        retry?.cancel()
        if (destroying || wifi == null || !AutoLinks.enabled(this) || missing().isEmpty()) {
            discovery.stop()
            return
        }
        retry = scope.launch {
            delay(wait)
            while(isActive && !destroying){
                discovery.stop()
                if(needsLan()||wifi==null)return@launch
                val known=AutoLinks.automatic(this@PeerLinkService)
                reconnectPolicy.retain(known.values)
                val absent=known.filterKeys{!sessions.containsKey(it)}
                if(absent.isEmpty())return@launch
                val now=SystemClock.elapsedRealtime()
                val awake=screenPower.isInteractive
                val eligible=absent.filterValues{reconnectPolicy.due(it,now)}
                if(eligible.isNotEmpty()){
                    if(eligible.values.any { it.startsWith("1:") })
                        android.util.Log.i("TabletLink","PHONE_DISCOVERY_WAIT")
                    if(eligible.values.any { it.startsWith("2:") })
                        android.util.Log.i("TabletLink","TABLET_DISCOVERY_WAIT")
                    if(eligible.values.any { it.startsWith("4:") || it.startsWith("21:") })
                        android.util.Log.i("TabletLink","COMPUTER_DISCOVERY_WAIT")
                    val listener=object:LanDiscovery.Listener{
                        override fun boundType(serviceName:String):Int =
                            eligible[serviceName]?.substringBefore(':')?.toIntOrNull() ?: -1
                        // Fixed phase names only. Never log the service name, address,
                        // device ID, endpoint or TXT record.
                        override fun progress(key:String,step:LanDiscovery.Listener.Step){
                            val kind=when(boundType(key)){
                                1 -> "PHONE"
                                2 -> "TABLET"
                                4,14,21 -> "COMPUTER"
                                else -> return
                            }
                            android.util.Log.i("TabletLink",kind+"_DISCOVERY_"+step.name)
                        }
                        override fun interested(serviceName:String):Boolean{
                            val id=serviceName.uppercase(java.util.Locale.ROOT)
                            val expected=eligible[id]?:return false
                            return !destroying&&wifi!=null&&!sessions.containsKey(id)&&
                                missing()[id]==expected&&reconnectPolicy.due(expected,SystemClock.elapsedRealtime())
                        }
                        override fun allowLateRefresh(serviceName:String,type:Int):Boolean =
                            awake && screenPower.isInteractive && !needsLan() &&
                                eligible[serviceName]?.startsWith("$type:")==true && interested(serviceName)
                        override fun found(t:LanDiscovery.Target)=resumeKnown(t)
                        override fun status(text:String)=Unit
                        override fun interrupted(){
                            if(!destroying){
                                android.util.Log.i("TabletLink","DISCOVERY_INTERRUPTED")
                                plan(4000)
                            }
                        }
                    }
                    if(awake && checkRestore && transferUnlocked()){
                        checkRestore=false
                        discovery.watchAfterRestore(listener,eligible.keys){
                            !destroying && transferUnlocked() && !needsLan()
                        }
                    }else if(awake)discovery.watchOverview(listener) else discovery.startOverview(listener)
                }
                delay(reconnectPolicy.next(absent.values,now,awake,misses))
                if(!awake)misses=minOf(5,misses+1)
            }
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
        if(intent?.action==AutoLinks.VISIBLE_RESTORE){
            // This start comes from the resumed UI, not a boot receiver.
            // Never replay a previously refused remote request.
            locateHint=false
            FindPad.clearFailure(this)
        }
        val id = intent?.getStringExtra("id")
        if(intent?.action?.startsWith(FindPad.STOP)==true){
            FindPad.stopIf(intent.action)
        } else if (intent?.action?.startsWith(GlobalKeyboard.ACTION)==true) {
            GlobalKeyboard.action(intent.action)
        } else if (intent?.action?.startsWith(QuickReceive.STOP_PREFIX) == true) {
            intent.action?.let { QuickReceive.stopIfCurrent(it) }
        } else if (intent?.action?.startsWith(PcTextSync.STOP) == true) {
            PcTextSync.current?.takeIf { it.action == intent.action }?.let { PcTextSync.disableAll(this,it) }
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
    private var destroying=false
    private var locatePlayback=false
    private var locateHint=Build.VERSION.SDK_INT>=37
    // Existing user-visible link service only. Do not start a playback
    // service at boot, on discovery, or in response to a status query.
    internal fun locateMode(on:Boolean) {
        check(android.os.Looper.myLooper()===android.os.Looper.getMainLooper())
        if(on)check(!destroying&&sessions.isNotEmpty())
        if(locatePlayback==on)return
        locatePlayback=on
        if(destroying)return
        try{refreshNotification()}catch(e:RuntimeException){
            locatePlayback=false
            throw e
        }
    }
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
        val label = if(keys!=null) when{
                keys.displaying->keys.status
                keys.deciding->"正在识别电脑协同请求"
                else->"全局键鼠 · "+keys.status
            }
            else if(QuickReceive.message!=null) QuickReceive.message.orEmpty()
            else if(PeerLinks.reminders.isNotEmpty()) "有文件待确认 · 点按打开设备中心"
            else if(PeerLinks.requests.values.any{it.pending()}) "电脑请求键鼠协同 · 打开设备中心确认"
            else if(locateHint&&!locatePlayback&&AutoLinks.hasLocateGrant(this)) "点按打开跨端智联，恢复后台响铃查找"
            else if (sessions.isEmpty()) "等待已验证设备上线" else if (count == 0) "正在验证附近设备…" else "已同步 " + count + " 台设备" +
                (if(pcAuto)" · 电脑自动收件已开启" else if(sessions.values.any { it.wantsReminders }) " · 文件提醒已开启" else "")
        val builder = Notification.Builder(this,channel)
            .setSmallIcon(R.drawable.ic_connect_tile).setContentTitle("跨端智联")
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentText(if(grant==null)label else "文字接收 · "+grant.members.size+" 台 · "+label).setContentIntent(open).setOnlyAlertOnce(true).setOngoing(true)
        if(keys!=null){
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentTitle((if(keys.displaying)"电脑投屏" else if(keys.deciding)"电脑协同" else "键鼠共享")+" · "+keys.peer.name)
                .addAction(Notification.Action.Builder(null,if(keys.displaying)"结束投屏" else "停止共享",keys.stopIntent).build())
            if(keys.displaying){
                keys.projection?.takeUnless{it.attached()}?.let{
                    builder.setContentIntent(it.open)
                        .addAction(Notification.Action.Builder(null,"显示画面",it.open).build())
                }
            }else if(!keys.deciding)builder.addAction(Notification.Action.Builder(null,"移回电脑",keys.backIntent).build())
        }
        if (grant != null) {
            if(grant.members.values.any{it.out!=null})builder.setSubText(PcTextSync.BIDIRECTIONAL)
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(Notification.Action.Builder(null,"关闭全部剪贴板",grant.stop).build())
        } else if(keys==null)builder.addAction(Notification.Action.Builder(null,"管理连接",manage).build())
        QuickReceive.stopIntent()?.let { action ->
            val stop=PendingIntent.getService(this, 56, Intent(this,PeerLinkService::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
            builder.addAction(Notification.Action.Builder(null,"取消收件",stop).build())
        }
        if(keys==null) {
            if(QuickReceive.message!=null&&QuickReceive.detail.isNotEmpty()){
                builder.setStyle(Notification.BigTextStyle().bigText((if(grant==null)"" else "正在接收文字 · ")+label+"\n"+QuickReceive.detail))
            }
            QuickReceive.percent?.let { builder.setProgress(100,it.coerceAtLeast(0),it<0) }
            if(QuickReceive.savedBatch) {
                QuickReceive.receiptIntent(this)?.let { tap ->
                    // On failure, only the labelled action opens the previous batch.
                    if(!QuickReceive.previousReceipt)builder.setContentIntent(tap)
                    builder.addAction(Notification.Action.Builder(null,QuickReceive.receiptLabel,tap).build())
                }
                val downloads=Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if(downloads.resolveActivity(packageManager)!=null){
                    val view=PendingIntent.getActivity(this,57,downloads,PendingIntent.FLAG_IMMUTABLE)
                    builder.addAction(Notification.Action.Builder(null,"查看下载",view).build())
                }
            }
        }
        val type=ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
            (if(locatePlayback) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)
        startForeground(PcTextSync.NOTIFICATION,builder.build(),type)
    }

    private suspend fun runLink(s: Session,name: String) {
        val target = s.target
        val id = target.id
        var status = "正在检查设备证书"
        val phonePresence=if(target.type==1)LyraNetworking.SharePresence() else null
        fun show(msg: String) {
            if (sessions[id] !== s || PeerLinks.states[id]?.active != true) return
            status = msg
            val online=s.synced.get()
            PeerLinks.states[id] = PeerLinks.View(target,msg,online)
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
                    val clipboardPeer=ContinuityText.supportsPeer(target.type)
                    fun remindersAllowed(unlocked:Boolean) = unlocked && clipboardPeer && s.wantsReminders &&
                        !s.revoked && s.synced.get() && TextSync.channels[id]===s.link.get() &&
                        s.link.get()?.lanEndpoint()!=null
                    val invitation=object:SynergyProtocol.Invitation{
                        override fun afterDisplay()=pc&&PcProjection.exits.quiet(own.verifiedPeer(),SystemClock.elapsedRealtime())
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
                            return (s.actions||foreground()!=null)&&transferUnlocked(power,lock)&&
                                link.lanEndpoint()!=null
                        }
                        override fun pending(request:SynergyProtocol.Request){
                            scope.launch{
                                if(sessions[id]!==s||!active()||!s.actions||!request.pending()||afterDisplay()||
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
                    fun fileGate(epoch:ExpressInbox.ScreenWindow.Epoch)=QuickReceive.gate(applicationContext,epoch,type=target.type, trustedDirect={
                        handheldDirect() || (pc && s.synced.get() && !s.revoked &&
                            AutoLinks.rememberedComputer(applicationContext,id,target.type,own.verifiedPeer()))
                    }) {
                        val link=s.link.get()
                        !s.revoked && s.synced.get() && link!=null &&
                            TextSync.channels[id]===link && link.lanEndpoint()!=null &&
                            (!pc || !PeerLinks.receiving && PeerLinks.lanInbox?.first!==link)
                    }
                    val mobilePresence = phonePresence ?: if(handheld) LyraNetworking.SharePresence() else null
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
                        override fun powerPanelVisible()=CenterPanelState.visible(target)
                        override fun desktop()=pc
                        override fun phoneRequestVerified(){
                            scope.launch {
                                if(sessions[id]===s&&target.type==1&&live())CenterPanelState.clearRefusal(target)
                            }
                        }
                        override fun observed(percent:Int,plug:Int){
                            scope.launch {
                                if(sessions[id]===s&&live()){
                                    CenterPanelState.record(target,percent,plug)
                                    if(target.type==1)android.util.Log.i("TabletCenter","PHONE_POWER_RECEIVED")
                                }
                            }
                        }
                        override fun allowsRing()=live() && AutoLinks.ringAllowed(applicationContext,target,own.verifiedPeer())
                        override fun sounding()=FindPad.soundingFor(target)
                        @Volatile private var acceptedTone:LocateTone.Playback?=null
                        override fun playback()=acceptedTone
                        override fun ring(method:Int)=FindPad.handle(this@PeerLinkService,target,method,
                            {AutoLinks.alarmAllowed(applicationContext,target,own.verifiedPeer())},
                            {acceptedTone=it}){allowsRing()}
                    })
                    val listener = object : LyraChannel.Listener {
                        // Do not use the PC service profile for tablets. Only their physical
                        // Networking transport is shared (KCP over the current WLAN).
                        // Cheap selector only. CenterChannel rechecks the exact live
                        // binding before accepting a child and every command.
                        override fun center()=if(s.synced.get()&&!s.revoked)centerGate else null
                        private var centerPublished=false
                        // One foreground visit, not a recurring background poll.
                        // Tell a missing locate grant apart from a peer refusal.
                        private val probe=CenterChannel.Probe()
                        private val welcome=CenterChannel.Welcome()
                        private var locateGrant:Boolean?=null
                        private var nextGrantCheck=0L
                        private var nextManualCard=0L
                        private fun ensurePower(explicit:Boolean=false){
                            if(target.type!=1)return
                            val service=mobilePresence?:return
                            val parent=s.link.get()?:return
                            val seen=CenterPanelState.visible(target)
                            val now=SystemClock.elapsedRealtime()
                            val online=service.centerAvailable()&&centerGate.active()
                            val inbound=centerGate.hasInbound()
                            if(!explicit&&now>=nextGrantCheck&&online){
                                nextGrantCheck=now+1500
                                val allowed=AutoLinks.ringAllowed(applicationContext,target,own.verifiedPeer())
                                if(allowed!=locateGrant){
                                    locateGrant=allowed
                                    android.util.Log.i("TabletCenter",if(allowed)"PHONE_GRANT_ON" else "PHONE_GRANT_OFF")
                                }
                            }
                            val automatic=!explicit&&welcome.ready(now,online,locateGrant==true,inbound)
                            val powerOnly=!automatic&&!explicit
                            if(!explicit&&s.centerWorker?.isActive==true)return
                            if(powerOnly&&!probe.schedule(now,seen,seen&&online&&!inbound&&
                                    (locateGrant!=true||welcome.consumed())))return
                            scope.launch {
                                if(sessions[id]!==s||s.revoked||s.centerWorker?.isActive==true){
                                    if(powerOnly)probe.finished()
                                    return@launch
                                }
                                val worker=launch(start=CoroutineStart.LAZY) worker@{
                                    fun current()=service.centerAvailable()&&TextSync.channels[id]===parent&&centerGate.active()
                                    if(powerOnly)delay(1500)
                                    if(!current()||(!automatic&&!CenterPanelState.visible(target))||centerGate.hasInbound()||
                                        CenterPanelState.manualBusy(target))return@worker
                                    if(explicit||automatic){
                                        if(!AutoLinks.ringAllowed(applicationContext,target,own.verifiedPeer()))return@worker
                                        val first=welcome.claim()
                                        if(automatic&&(!first||CenterPanelState.refusal(target)!=null))return@worker
                                        probe.covered(SystemClock.elapsedRealtime())
                                        android.util.Log.i("TabletCenter",if(automatic)"PHONE_AUTO_REQUESTED" else "PHONE_CARD_REQUESTED")
                                    }else if(CenterPanelState.recent(target)||
                                        !welcome.consumed()&&AutoLinks.ringAllowed(applicationContext,target,own.verifiedPeer())||
                                        CenterPanelState.refusal(target)!=null||
                                        !probe.beginAttempt(SystemClock.elapsedRealtime()))return@worker
                                    val client=CenterDuplex(centerGate,::current,explicit,automatic){
                                        CenterPanelState.visible(target)&&!CenterPanelState.recent(target)
                                    }
                                    CenterPanelState.clients[target]=client
                                    try{
                                        client.run(applicationContext,target,own.verifiedPeer(),parent)
                                    }catch(e:CancellationException){throw e}
                                    catch(e:LyraChannel.ProfileDeclinedException){
                                        if(sessions[id]===s&&current()&&!centerGate.hasInbound()){
                                            if(automatic)welcome.declined(e.status,SystemClock.elapsedRealtime())
                                            CenterPanelState.declined(target,e.status)
                                        }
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
                                    if(powerOnly)probe.finished()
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
                        // The link worker owns these references. Rebind just the
                        // file receiver on revocation, not the verified parent
                        // or the independent keyboard invitation.
                        private var fileEpoch=QuickReceive.epoch()
                        private var automatic=fileGate(fileEpoch)
                        private var combined=LyraChannel.Services(automatic,invitation)
                        override fun receiver(): LyraChannel.Receiver? {
                            val parent=s.link.get() ?: return null
                            if(!s.synced.get() || s.revoked || TextSync.channels[id]!==parent)return null
                            val epoch=QuickReceive.epoch()
                            if(fileEpoch!==epoch){
                                fileEpoch=epoch
                                automatic=fileGate(epoch)
                                combined=LyraChannel.Services(automatic,invitation)
                            }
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
                        private var noticePublished:PhoneTopic?=null
                        private fun localNotices():PhoneTopic? {
                            if(target.type!=1)return null
                            val ch=s.link.get()?:return null
                            val grant=PeerLinks.phoneNotices.get()?.takeIf{it.owns(ch)}?:return null
                            if(s.revoked || !s.synced.get() || TextSync.channels[id]!==ch ||
                                !transferUnlocked(power,lock) || ch.lanEndpoint()==null ||
                                !grant.live(ch,own.verifiedPeer(),SystemClock.elapsedRealtime())){
                                PeerLinks.endNotices(grant)
                                return null
                            }
                            return grant
                        }
                        private var published = false
                        private var keysPublished = false
                        private var handheldFast=false
                        private var pcFast=false
                        private var pcCheckAt=0L
                        private var announced: ByteArray? = null
                        private fun continuousText() = clipboardPeer && !s.revoked && s.synced.get() &&
                            PcTextSync.live(id,s.link.get()) && transferUnlocked(power,lock) &&
                            s.link.get()?.lanEndpoint()!=null
                        private fun clipboardAvailable():Boolean {
                            val unlocked=transferUnlocked(power,lock)
                            val live=unlocked && TextSync.live(id,s.link.get())
                            val watch=remindersAllowed(unlocked)
                            // Route each publication once, but keep the opted-in slot armed.
                            // A picker can close between two service updates.
                            s.slot.enable(watch)
                            return s.synced.get() && (live || watch || continuousText())
                        }
                        private fun announce(on: Boolean,keys:Boolean=false) {
                            clipEnabled = clipboardAvailable()
                            noticePublished=localNotices()
                            val fast=(pc||on)&&wifiCapabilities()!=0
                            // The phone checks shared_channel while constructing the
                            // card. Include it on the first certified reconnect, not
                            // only on a later service change. Requests still require
                            // full sync, a live parent and the per-device grant.
                            val boundPhone=target.type==1 && !s.revoked &&
                                own.verifiedPeer()?.let { full ->
                                    (s.synced.get() || s.pin==full) &&
                                        AutoLinks.centerBound(applicationContext,target,full)
                                }==true
                            val centerOn=centerGate.active() || boundPhone
                            val outgoing = LyraNetworking.announce(own.installationId,
                                credential.userId,name,Build.MODEL,own,phoneRelay,on,PeerLinks.nextStateVersion(this@PeerLinkService),clipEnabled,pc,
                                if(s.synced.get() && (on||keys)) s.link.get()?.lanEndpoint() else null,keys,fast,centerOn,
                                noticePublished!=null)
                            if(boundPhone&&!centerPublished)
                                android.util.Log.i("TabletCenter","PHONE_CENTER_PUBLISHED")
                            val nextFast=handheld&&fast
                            val parent=s.link.get()!!
                            parent.send(outgoing)
                            noticePublished?.announced(parent,own.verifiedPeer(),SystemClock.elapsedRealtime())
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
                            // Sync is acknowledged on the worker; the exact PC binding
                            // and session are published together on the main thread.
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
                                clipboardAvailable() != clipEnabled || refresh || changed || localNotices()!==noticePublished) {
                                announce(live,keys)
                                if(refresh)android.util.Log.i("TabletInbox","PRESENCE_REFRESH")
                            }
                            noticePublished?.let { grant ->
                                val ch=s.link.get()
                                if(ch!=null && grant===localNotices())
                                    grant.dispatch(ch,own.verifiedPeer(),SystemClock.elapsedRealtime(),ch::send)
                            }
                        }
                        @Volatile private var available = ""
                        private fun connectedMessage() =
                            "设备证书和同步回执已验证，正在后台保持连接。" +
                                if(available.isEmpty()) "" else if(pc) "\n电脑公布的服务："+available+"（不等于已开启）" else "\n"+available
                        override fun received(message: ByteArray) {
                            if (message.firstOrNull()?.toInt() == 1 && s.synced.get()) {
                                try {
                                    val arrival=if(clipEnabled)PcTextSync.arrival(id,s.link.get()) else null
                                    val grant=localNotices()
                                    if(grant!=null&&grant===noticePublished){
                                        grant.receive(s.link.get(),own.verifiedPeer(),own.installationId,
                                            message,SystemClock.elapsedRealtime())
                                    }
                                    if(!clipEnabled)return
                                    if(arrival!=null&&continuousText())PcTextSync.offer(applicationContext,id,s.link.get(),message,arrival)
                                    val unlocked=transferUnlocked(power,lock)
                                    TextSync.dispatch(id,s.link.get(),s.slot,message,
                                        unlocked && !s.revoked,remindersAllowed(unlocked))
                                } finally { message.fill(0) }
                                return
                            }
                            if (message.firstOrNull()?.toInt() != 0) return
                            val reply = LyraNetworking.respondToSync(message,target.type,
                                own.verifiedPeer(),credential.userId,announced)
                            if(mobilePresence!=null){
                                val previous=mobilePresence.centerRestartedAfter()
                                val caps=LyraNetworking.shareCapabilities(message,target.type,own.verifiedPeer(),
                                    credential.userId,mobilePresence,SystemClock.elapsedRealtime())
                                val withdrawn=mobilePresence.centerRestartedAfter()
                                if(target.type==1&&withdrawn>=0&&withdrawn!=previous)scope.launch {
                                    if(sessions[id]===s&&!s.revoked&&mobilePresence.centerAvailable()&&
                                        mobilePresence.centerRestartedAfter()==withdrawn&&centerGate.active()&&
                                        !centerGate.hasInbound()&&s.centerWorker?.isActive!=true&&
                                        !CenterPanelState.manualBusy(target)&&CenterPanelState.refusal(target)==1&&
                                        AutoLinks.ringAllowed(applicationContext,target,own.verifiedPeer())&&
                                        welcome.restarted(withdrawn,SystemClock.elapsedRealtime())){
                                        CenterPanelState.clearRefusal(target)
                                        android.util.Log.i("TabletCenter","PHONE_SERVICE_RESTORED")
                                    }
                                }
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
                                        reconnectPolicy.connected(target.type.toString()+":"+own.verifiedPeer())
                                        android.util.Log.i("TabletLink",when(target.type){
                                            1->"PHONE_SYNCED";2->"TABLET_SYNCED";else->"COMPUTER_SYNCED"
                                        })
                                        // The action belongs to this exact authenticated parent.
                                        // A tap opens one duplex child, never a sound request.
                                        if(target.type==1)CenterPanelState.reconnect[target]={
                                            when{
                                                sessions[id]!==s||s.revoked||!centerGate.active()||
                                                    !AutoLinks.ringAllowed(applicationContext,target,own.verifiedPeer()) -> "请先同步并允许这台手机查找平板"
                                                mobilePresence?.centerAvailable()!=true -> "手机的设备中心服务暂未上线"
                                                centerGate.hasInbound() -> "手机已建立连接，请重新打开平板卡片"
                                                s.centerWorker?.isActive==true||CenterPanelState.manualBusy(target) -> "正在同步，请稍候"
                                                SystemClock.elapsedRealtime()<nextManualCard -> "请求已发出，请间隔 10 秒后再试"
                                                else -> {
                                                    nextManualCard=SystemClock.elapsedRealtime()+10000
                                                    ensurePower(true)
                                                    ""
                                                }
                                            }
                                        }
                                        s.wantsReminders=clipboardPeer && AutoLinks.fileReminders(this@PeerLinkService,id,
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
                if(sessions[id]===s && s.synced.get() && !s.revoked)PcTextSync.tick(applicationContext,target)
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
            if(target.type==2 && !s.revoked && s.pin!=null && !s.synced.get())
                android.util.Log.i("TabletLink",when(e){
                    is GeneralSecurityException -> "TABLET_SYNC_VERIFY_FAILED"
                    is LyraChannel.PeerClosedException -> "TABLET_SYNC_PEER_CLOSED"
                    is IllegalArgumentException -> "TABLET_SYNC_FORMAT_FAILED"
                    else -> "TABLET_SYNC_INTERRUPTED"
                })
        } finally {
            s.centerWorker?.cancel()
            PeerLinks.phoneNotices.get()?.takeIf{it.owns(s.link.get())}?.let{PeerLinks.endNotices(it)}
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
                val binding=AutoLinks.automatic(this@PeerLinkService)[id]
                if(s.pin==null||binding==target.type.toString()+":"+s.pin)
                    reconnectPolicy.disconnected(binding,s.synced.get(),SystemClock.elapsedRealtime())
                plan(150)
            }
        }
    }

    override fun onDestroy() {
        destroying=true
        PhoneNoticeWatch.stop()
        PeerLinks.phoneNotices.get()?.let{PeerLinks.endNotices(it)}
        PhoneRelayWatch.stop()
        GlobalKeyboard.stop()
        GlobalKeyboard.refresh=null
        GlobalKeyboard.service=null
        QuickReceive.changed=null
        QuickReceive.cancel()
        PcTextSync.changed=null
        PcTextSync.stop()
        FindPad.shutdown()
        unregisterReceiver(powerMonitor)
        unregisterReceiver(screenOff)
        PeerLinks.onVisible = null
        PeerLinks.setActions=null
        PeerLinks.reminderSlot=null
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
