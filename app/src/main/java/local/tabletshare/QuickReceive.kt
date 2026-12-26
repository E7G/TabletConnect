// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.KeyguardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.*
import local.tabletshare.lyra.ExpressInbox
import local.tabletshare.lyra.TransferMeter
import local.tabletshare.lyra.LanDiscovery
import local.tabletshare.lyra.DirectUpgrade
import java.util.concurrent.atomic.AtomicReference

/** Applies only to MiExpress pushes delivered on a verified Lyra child.
 * Nearby BLE/P2P offers and clipboard pulls are never routed through this gate.
 */
internal object QuickReceive {
    private class Ticket(val job:ExpressInbox,val count:Int,total:Long) {
        val stop=STOP_PREFIX+java.util.UUID.randomUUID()
        val meter=TransferMeter(total,SystemClock.elapsedRealtime())
    }
    private val current = AtomicReference<Ticket?>()
    private val radio = DirectUpgrade.Background()
    private val keysRadio=DirectUpgrade.Background()
    internal fun reserveKeyboard(context:Context,live:()->Boolean):DirectUpgrade.Join?=synchronized(radio){
        if(radio.busy()||current.get()!=null||!live()||PcDirect.capabilities(context)==0)null
        else keysRadio.reserve({live()},{PcDirect(context,null,{}){live()}})
    }
    const val STOP_PREFIX="local.tabletshare.STOP_AUTO_TRANSFER."
    fun stopIntent():String?=current.get()?.stop
    fun stopIfCurrent(action:String) {
        // Only close the batch named by this immutable notification.
        current.get()?.takeIf { it.stop==action }?.job?.close()
    }
    private val main = Handler(Looper.getMainLooper())
    private var revision by mutableIntStateOf(0)
    var message by mutableStateOf<String?>(null)
        private set
    var percent by mutableStateOf<Int?>(null)
        private set
    var detail by mutableStateOf("")
        private set
    var cancelAction by mutableStateOf<String?>(null)
        private set
    var savedBatch by mutableStateOf(false)
        private set
    var changed: (() -> Unit)? = null
    private val expire = Runnable {
        message=null;percent=null;savedBatch=false;detail="";cancelAction=null
        changed?.invoke()
    }
    private val stalled = Runnable {
        if(cancelAction!=null && cancelAction==stopIntent()){
            detail="等待后续数据…"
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
        current.get()?.job?.close()
        radio.cancel()
    }
    private fun report(job: ExpressInbox?, text: String, progress:Int?=null, saved:Boolean=false,
                       info:String="",receiving:Boolean=false) {
        main.post {
            val ticket=current.get()
            if(ticket?.job !== job) return@post
            main.removeCallbacks(expire)
            main.removeCallbacks(stalled)
            message = text
            percent=progress
            detail=info
            cancelAction=ticket?.stop
            savedBatch=saved
            changed?.invoke()
            if(receiving)main.postDelayed(stalled,5000L)
            if(job==null) main.postDelayed(expire,30000L)
        }
    }
    fun gate(context: Context, type:Int, trustedDirect: () -> Boolean, verified: () -> Boolean): ExpressInbox.Gate {
        val lock = context.getSystemService(KeyguardManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        val settings = prefs(context)
        return object : ExpressInbox.Gate {
            private var last = 0L
            override fun active(): Boolean = verified() && settings.getBoolean("enabled",false) &&
                power.isInteractive && !lock.isDeviceLocked
            private val kind=when(type){1->"手机";2->"平板";else->"电脑"}
            override fun handheld()=type==1 || type==2
            override fun directEnabled()=active() && trustedDirect() && PcDirect.permitted(context)
            private fun canReserve()=directEnabled() && current.get()==null &&
                PeerLinks.lanInbox==null && !PeerLinks.receiving && PeerLinks.synergy==null &&
                TextSync.current==null && PcDirect.capabilities(context)!=0
            override fun direct():DirectUpgrade.Join? {
                // Only a protected medium-32 request reaches this method.
                // Do not ask for permissions, initiate WPS or launch an Activity.
                if(!canReserve())return null
                val lease=synchronized(radio){
                    if(keysRadio.busy())null else radio.reserve({directEnabled()},{
                        PcDirect(context,null,{}) { directEnabled() }
                    })
                } ?: return null
                if(!canReserve()){lease.close();return null}
                android.util.Log.i("TabletInbox",when(type){
                    1 -> "BACKGROUND_PHONE_RESERVED"
                    2 -> "BACKGROUND_TABLET_RESERVED"
                    else -> "BACKGROUND_PC_RESERVED"
                })
                report(null,"同账号${kind}正在建立临时直连")
                return lease
            }
            override fun storage(job:ExpressInbox)=ReceivedDownloads.pending(context){
                check(current.get()?.job===job && active())
            }
            override fun approve(job: ExpressInbox, from:String, items:List<ExpressInbox.Entry>, total:Long):Boolean {
                if (!active() || items.isEmpty() || total < 0 || !current.compareAndSet(null,Ticket(job,items.size,total))) return false
                last = 0L
                report(job,"正在接收 ${items.size} 个文件",if(total==0L)-1 else 0,info="共 "+TransferMeter.size(total))
                return active()
            }
            override fun progress(job:ExpressInbox,n:Long,total:Long) {
                val now = SystemClock.elapsedRealtime()
                if (now-last<600L && n!=total) return
                last=now
                val item=current.get()?.takeIf { it.job===job } ?: return
                if(total>0L) {
                    val pc=(n*100L/total).toInt().coerceIn(0,100)
                    report(job,"正在接收 ${item.count} 个文件 · $pc%",pc,
                        info=item.meter.sample(n,now),receiving=n<total)
                }
            }
            override fun saving(job: ExpressInbox) {
                val ticket=current.get()
                check(ticket!=null && ticket.job===job && active())
                last=SystemClock.elapsedRealtime()
                report(job,"正在校验 ${ticket.count} 个下载文件",-1)
            }
            override fun verifying(job:ExpressInbox,n:Long,total:Long){
                val now=SystemClock.elapsedRealtime()
                if(now-last<600L || total<=0L)return
                last=now
                val pc=(n*100L/total).coerceIn(0,100).toInt()
                report(job,"正在校验下载文件 · $pc%",pc)
            }
            override fun noOffer() {
                if (active() && current.get()==null) {
                    report(null, if(handheld()&&!directEnabled())"${kind}未发来文件邀请，可在设备详情的「小米互传」中允许临时直连"
                        else "已验证发送方，但未收到文件邀请")
                }
            }
            override fun noLane(replied:Boolean) {
                if (active() && current.get()==null) {
                    report(null,if(replied)"对方未连接文件端口，未收到文件" else
                        "已接受互传请求，但对方未建立文件通道")
                }
            }
            override fun status(message:String) = Unit
            override fun stage(stage:ExpressInbox.Stage) {
                // Fixed stage codes only: no identifiers, endpoints or transfer data.
                android.util.Log.i("TabletInbox",stage.name)
            }
            override fun finished(job: ExpressInbox, status:String, saved:Boolean) {
                val ticket=current.get() ?: return
                if(ticket.job===job && current.compareAndSet(ticket,null)) {
                    report(null,when {
                        saved -> "已保存 ${ticket.count} 个文件 · 校验通过"
                        status.startsWith("下载空间不足") -> "下载空间不足，请释放空间后重发"
                        status.startsWith("下载存储暂不可用") -> "下载存储暂不可用，请检查存储状态后重发"
                        else -> "本次自动收件已停止，未保存文件"
                    },saved=saved,info=if(saved)ticket.meter.saved(job.receiptPending()) else "")
                }
            }
        }
    }
}

