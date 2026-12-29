// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import local.tabletshare.lyra.ExpressInbox.ScreenWindow.Delivery
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Intent
import local.tabletshare.lyra.ExpressInbox.ScreenWindow.Receipt
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.*
import local.tabletshare.lyra.ExpressInbox
import local.tabletshare.lyra.TransferMeter
import local.tabletshare.lyra.TransferProof
import local.tabletshare.lyra.LanDiscovery
import local.tabletshare.lyra.DirectUpgrade
import local.tabletshare.lyra.ExpressInbox.ScreenWindow.Epoch

// Check both user and display. Do not cache this result across any transfer step.
internal fun transferUnlocked(power:PowerManager,guard:KeyguardManager):Boolean =
    ExpressInbox.ScreenWindow.unlocked(power.isInteractive,guard.isDeviceLocked,guard.isKeyguardLocked)
internal fun Context.transferUnlocked():Boolean =
    transferUnlocked(getSystemService(PowerManager::class.java),getSystemService(KeyguardManager::class.java))

/** Applies only to MiExpress pushes delivered on a verified Lyra child.
 * Nearby BLE/P2P offers and clipboard pulls are never routed through this gate.
 */
internal object QuickReceive {
    private class Ticket(val job:ExpressInbox,val count:Int,total:Long,val numbered:Boolean) {
        val stop=STOP_PREFIX+java.util.UUID.randomUUID()
        val meter=TransferMeter(total,SystemClock.elapsedRealtime())
        @Volatile var proofs=emptyList<TransferProof>()
    }
    private val window = ExpressInbox.ScreenWindow<Ticket>()
    fun epoch():Epoch=window.epoch()
    fun visit()=window.visit()
    private val radio = DirectUpgrade.Background()
    private val foregroundRadio=DirectUpgrade.Background()
    // An open picker is not a transfer. Claim it only from the explicit
    // fetch action, and keep it until the worker and its children are done.
    // Both this claim and background file admission are serialized on radio.
    private var clipboardPull:Any?=null
    // stopIntent() identifies a cancellable batch only after the manifest.
    // An accepted direct invite may already own the radio for many seconds.
    // Serialize the actual foreground route publication, not just the UI tap.
    private fun occupied()=clipboardPull!=null || radio.busy() || foregroundRadio.busy() || window.current()!=null
    internal fun manualBlocked()=synchronized(radio){ occupied() }
    internal fun tryManual(rearm:Boolean=false,publish:()->Unit):Boolean=synchronized(radio){
        if(occupied() || PeerLinks.lanInbox!=null || PeerLinks.receiving&&!rearm)return@synchronized false
        publish()
        true
    }
    internal fun reserveClipboardPull():AutoCloseable?=synchronized(radio){
        if(occupied() ||
            PeerLinks.receiving || PeerLinks.lanInbox!=null || PeerLinks.synergy!=null) return@synchronized null
        val token=Any()
        clipboardPull=token
        AutoCloseable { synchronized(radio){ if(clipboardPull===token)clipboardPull=null } }
    }
    internal fun reserveKeyboard(context:Context,live:()->Boolean)=reserveForeground(context,live)
    private fun reserveForeground(context:Context,live:()->Boolean):DirectUpgrade.Join?=synchronized(radio){
        if(clipboardPull!=null||radio.busy()||window.current()!=null||!live()||PcDirect.capabilities(context)==0)null
        else foregroundRadio.reserve({live()},{PcDirect(context,null,{}){live()}})
    }
    const val STOP_PREFIX="local.tabletshare.STOP_AUTO_TRANSFER."
    fun stopIntent():String?=window.current()?.stop?.takeIf{it==window.marker()}
    fun stopIfCurrent(action:String) {
        // Only close the batch named by this immutable notification.
        window.current()?.takeIf { it.stop==action }?.job?.close()
    }
    private val main = Handler(Looper.getMainLooper())
    private var revision by mutableIntStateOf(0)
    // A new verified negotiation is not yet a file batch. Keep its error
    // independent from the earlier receipt, even when the next child fails
    // just before the old receipt expires. No identifiers in the UI.
    private class Attempt(val after:String?)
    private class Preflight(val attempt:Attempt,val text:String,val waiting:Boolean)
    private val latest=java.util.concurrent.atomic.AtomicReference<Attempt?>()
    private var preflight by mutableStateOf<Preflight?>(null)
    private var batchMessage by mutableStateOf<String?>(null)
    val message:String? get()=preflight?.text?:batchMessage
    val preparing:Boolean get()=preflight?.waiting==true
    val inProgress:Boolean get()=preparing || cancelAction!=null
    val previousReceipt:Boolean get()=preflight!=null&&savedBatch
    val receiptLabel:String get()=if(previousReceipt)"上次收件" else "本次收件"
    var percent by mutableStateOf<Int?>(null)
        private set
    private var batchDetail by mutableStateOf("")
    val detail:String get()=when{
        previousReceipt -> "上次已保存 ${proofs.size} 个文件 · $batchDetail"
        preflight!=null -> ""
        else -> batchDetail
    }
    var cancelAction by mutableStateOf<String?>(null)
        private set
    var savedBatch by mutableStateOf(false)
        private set
    var proofs by mutableStateOf(emptyList<TransferProof>())
        private set
    // Main thread only. No receipt extras, names or URIs ever leave this process.
    // Rebuild from the worker-owned list, not a posted copy. A delayed UI
    // callback may arrive after the next batch, clear action or screen-off.
    var deliveries by mutableStateOf(emptyList<Delivery>())
        private set
    private val refreshRecent=object:Runnable{
        override fun run(){
            main.removeCallbacks(this)
            val now=SystemClock.elapsedRealtime()
            deliveries=window.recent(now)
            val oldest=deliveries.lastOrNull() ?: return
            main.postDelayed(this,Delivery.TTL_MS-(now-oldest.created))
        }
    }
    fun recentFiles(c:Context,row:Delivery)=
        window.details(row,c.transferUnlocked(),SystemClock.elapsedRealtime())
    fun clearRecent(){
        window.clearRecent()
        refreshRecent.run()
    }
    private var receipt:Receipt?=null
    private var tap:PendingIntent?=null
    private fun clearReceipt(){
        receipt=null
        tap?.cancel()
        tap=null
    }
    fun receiptFor(c:Context,id:String?):List<TransferProof> =
        receipt?.resolve(id,c.transferUnlocked(),SystemClock.elapsedRealtime()).orEmpty()
    fun receiptIntent(c:Context):PendingIntent? {
        val current=receipt ?: return null
        if(receiptFor(c,current.token).isEmpty())return null
        return tap ?: PendingIntent.getActivity(c,58,
            Intent(c,BatchReceiptActivity::class.java).setIdentifier(current.token)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS),
            PendingIntent.FLAG_IMMUTABLE).also { tap=it }
    }
    var changed: (() -> Unit)? = null
    private val expirePreflight=Runnable {
        preflight=null
        changed?.invoke()
    }
    private fun clearPreflight(){
        main.removeCallbacks(expirePreflight)
        preflight=null
    }
    private val expire = Runnable {
        clearReceipt()
        batchMessage=null;percent=null;savedBatch=false;batchDetail="";cancelAction=null
        proofs=emptyList()
        changed?.invoke()
    }
    private val stalled = Runnable {
        if(cancelAction!=null && cancelAction==stopIntent()){
            batchDetail="等待后续数据…"
            changed?.invoke()
        }
    }
    private fun prefs(context: Context) =
        context.getSharedPreferences("same_account_share",Context.MODE_PRIVATE)
    fun enabled(context: Context): Boolean {
        revision
        return prefs(context).getBoolean("enabled",false)
    }
    // Display only. The live automatic gate still checks all grants, screen
    // state and the authenticated parent again on the worker thread.
    fun pcAuto(context:Context,peer:LanDiscovery.Target):Boolean {
        val full=PeerLinks.pinned(peer)?:return false
        return enabled(context)&&PeerLinks.route(peer)!=null&&PcDirect.capabilities(context)!=0&&
            AutoLinks.rememberedComputer(context,peer.id,peer.type,full)
    }
    fun set(context: Context,value: Boolean) {
        prefs(context).edit().putBoolean("enabled",value).apply()
        revision++
        if (!value) cancel()
        changed?.invoke()
    }
    fun cancel() {
        val retiring=window.revoke()
        refreshRecent.run()
        latest.set(null)
        clearPreflight()
        clearReceipt()
        main.removeCallbacks(expire)
        main.removeCallbacks(stalled)
        proofs=emptyList();batchMessage=null;percent=null;savedBatch=false;batchDetail="";cancelAction=null
        retiring?.job?.close()
        radio.cancel()
    }
    private fun report(epoch:Epoch,job: ExpressInbox?, text: String, progress:Int?=null, saved:Boolean=false,
                       info:String="",receiving:Boolean=false,completed:String?=null,
                       evidence:List<TransferProof> = emptyList()) {
        val marker=completed?:window.marker()
        main.post {
            val ticket=window.current()
            if(ticket?.job !== job) return@post
            if(!window.accepts(epoch,marker))return@post
            // A prior delivery can race the next handshake. Keep the newer notice.
            if(job!=null||preflight?.attempt?.after!=marker)clearPreflight()
            main.removeCallbacks(expire)
            main.removeCallbacks(stalled)
            batchMessage = text
            percent=progress
            batchDetail=info
            cancelAction=ticket?.stop
            savedBatch=saved
            proofs=if(saved)evidence else emptyList()
            clearReceipt()
            if(saved&&job==null&&completed!=null)
                receipt=window.receipt(epoch,completed,proofs,SystemClock.elapsedRealtime())
            changed?.invoke()
            if(receiving)main.postDelayed(stalled,5000L)
            if(job==null) main.postDelayed(expire,Receipt.TTL_MS)
        }
    }
    fun gate(context: Context, epoch:Epoch,type:Int, trustedDirect: () -> Boolean, verified: () -> Boolean): ExpressInbox.Gate {
        val lock = context.getSystemService(KeyguardManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        val settings = prefs(context)
        return object : ExpressInbox.Gate {
            private var last = 0L
            // Each verified parent has a single MiExpress worker. A delayed
            // result must not cover a newer batch or another peer's attempt.
            private var attempt:Attempt?=null
            private fun missed(text:String)=showAttempt(text,0L)
            private fun showAttempt(text:String,waitingMs:Long){
                val current=attempt?:return
                if(waitingMs==0L)attempt=null
                if(!active())return
                main.post {
                    if(!window.accepts(epoch,current.after)||window.current()!=null||
                        latest.get()!==current||!transferUnlocked(power,lock))return@post
                    clearPreflight()
                    preflight=Preflight(current,text,waitingMs>0L)
                    main.postDelayed(expirePreflight,if(waitingMs>0L)waitingMs else Receipt.TTL_MS)
                    changed?.invoke()
                }
            }
            override fun active(): Boolean = window.valid(epoch) && verified() && settings.getBoolean("enabled",false) &&
                transferUnlocked(power,lock) && window.valid(epoch)
            private val kind=when(type){1->"手机";2->"平板";else->"电脑"}
            override fun handheld()=type==1 || type==2
            override fun directEnabled()=active() && trustedDirect() && PcDirect.permitted(context)
            private fun canReserve()=directEnabled() && window.current()==null &&
                PeerLinks.lanInbox==null && !PeerLinks.receiving && PeerLinks.synergy==null &&
                !TextSync.testing() && PcDirect.capabilities(context)!=0
            override fun direct():DirectUpgrade.Join? {
                // Only a protected medium-32 request reaches this method.
                // Do not ask for permissions, initiate WPS or launch an Activity.
                if(!canReserve())return null
                val lease=synchronized(radio){
                    if(clipboardPull!=null||foregroundRadio.busy()||PeerLinks.lanInbox!=null||
                        PeerLinks.receiving||window.current()!=null)null else radio.reserve({directEnabled()},{
                        PcDirect(context,null,{}) { directEnabled() }
                    })
                } ?: return null
                if(!canReserve()){lease.close();return null}
                android.util.Log.i("TabletInbox",when(type){
                    1 -> "BACKGROUND_PHONE_RESERVED"
                    2 -> "BACKGROUND_TABLET_RESERVED"
                    else -> "BACKGROUND_PC_RESERVED"
                })
                return lease
            }
            override fun storage(job:ExpressInbox)=ReceivedDownloads.pending(context){
                check(window.current()?.job===job && active())
            }
            override fun approve(job: ExpressInbox, from:String, items:List<ExpressInbox.Entry>, total:Long):Boolean {
                if (!active() || items.isEmpty() || total < 0)return false
                val ticket=Ticket(job,items.size,total,items.any { it.renamed() })
                synchronized(radio){
                    if(clipboardPull!=null||!verified()||!window.admit(epoch,ticket,ticket.stop))return false
                }
                last = 0L
                report(epoch,job,"正在接收 ${items.size} 个文件",if(total==0L)-1 else 0,info="共 "+TransferMeter.size(total))
                return active()
            }
            override fun progress(job:ExpressInbox,n:Long,total:Long) {
                val now = SystemClock.elapsedRealtime()
                if (now-last<600L && n!=total) return
                last=now
                val item=window.current()?.takeIf { it.job===job } ?: return
                if(total>0L) {
                    val pc=(n*100L/total).toInt().coerceIn(0,100)
                    report(epoch,job,"正在接收 ${item.count} 个文件 · $pc%",pc,
                        info=item.meter.sample(n,now),receiving=n<total)
                }
            }
            override fun saving(job: ExpressInbox) {
                val ticket=window.current()
                check(ticket!=null && ticket.job===job && active())
                last=SystemClock.elapsedRealtime()
                report(epoch,job,"正在校验 ${ticket.count} 个下载文件",-1)
            }
            override fun verifying(job:ExpressInbox,n:Long,total:Long){
                val now=SystemClock.elapsedRealtime()
                if(now-last<600L || total<=0L)return
                last=now
                val pc=(n*100L/total).coerceIn(0,100).toInt()
                report(epoch,job,"正在校验下载文件 · $pc%",pc)
            }
            override fun noOffer() {
                if (active() && window.current()==null) {
                    missed(if(handheld()&&!directEnabled())"${kind}未发来文件邀请，可在设备详情的「小米互传」中允许临时直连"
                        else "已验证发送方，但未收到文件邀请")
                }
            }
            override fun noLane(replied:Boolean) {
                if (active() && window.current()==null) {
                    missed(if(replied)"对方未连接文件端口，未收到文件" else
                        "已接受互传请求，但对方未建立文件通道")
                }
            }
            override fun allowRetryHello()=directEnabled()
            override fun directUnavailable() {
                if(active() && window.current()==null)
                    missed("与${kind}的临时直连未建成，未收到文件")
            }
            override fun status(message:String) = Unit
            override fun stage(stage:ExpressInbox.Stage) {
                // Fixed stage codes only: no identifiers, endpoints or transfer data.
                if(stage==ExpressInbox.Stage.VERIFIED){
                    attempt=synchronized(window){
                        if(window.valid(epoch)&&window.current()==null)
                            Attempt(window.marker()).also { latest.set(it) }
                        else null
                    }
                }else if(stage==ExpressInbox.Stage.DIRECT_WAIT_INVITE){
                    showAttempt("等待${kind}发来直连邀请 · 无需重发",30000L)
                }else if(stage==ExpressInbox.Stage.DIRECT_JOINING){
                    showAttempt("已收到邀请 · 正在加入${kind}的临时直连",45000L)
                }else if(stage==ExpressInbox.Stage.DIRECT_LINK_VERIFIED){
                    showAttempt("${kind}直连已验证 · 等待文件",30000L)
                }else if(stage==ExpressInbox.Stage.DIRECT_RETIRED){
                    // Never clear a later peer, a delivery or a failure notice.
                    val retiring=attempt
                    attempt=null
                    if(retiring!=null)main.post {
                        val shown=preflight
                        if(shown?.attempt===retiring&&shown.waiting){
                            clearPreflight()
                            changed?.invoke()
                        }
                    }
                }else if(stage==ExpressInbox.Stage.DIRECT_ENDED_BEFORE_OFFER){
                    missed("${kind}直连已结束，未收到文件")
                }
                android.util.Log.i("TabletInbox",stage.name)
            }
            override fun published(job:ExpressInbox,items:List<TransferProof>){
                val ticket=window.current()?:return
                if(ticket.job===job && ticket.count==items.size && window.accepts(epoch,ticket.stop))
                    ticket.proofs=items.toList()
            }
            override fun finished(job: ExpressInbox, status:String, saved:Boolean) {
                val ticket=window.current() ?: return
                if(ticket.job!==job)return
                val rows=if(saved&&transferUnlocked(power,lock))ticket.proofs else emptyList()
                if(window.finish(ticket,epoch,ticket.stop,rows,type,SystemClock.elapsedRealtime())) {
                    if(rows.isNotEmpty())main.post(refreshRecent)
                    report(epoch,null,when {
                        saved -> "已保存 ${ticket.count} 个文件 · 回读通过" + if(ticket.numbered)" · 同名已编号" else ""
                        job.publicationUnknown() -> status
                        status.startsWith("下载空间不足") -> "下载空间不足，请释放空间后重发"
                        status.startsWith("下载存储暂不可用") -> "下载存储暂不可用，请检查存储状态后重发"
                        else -> "本次自动收件已停止，未保存文件"
                    },saved=saved,info=if(saved)ticket.meter.saved(job.receiptPending()) else "",
                        completed=ticket.stop,evidence=if(saved)ticket.proofs else emptyList())
                }
            }
        }
    }
}
