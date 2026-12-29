// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import local.tabletshare.lyra.LyraSender.Delivery
import local.tabletshare.lyra.TransferMeter
import java.util.UUID

/** Presentation only. One approved sender owns its worker and URI grants.
 * Never start/replay a transfer from a broadcast, a notification or a timer. */
internal class OutgoingNotice(context:Context,private val kind:String,private val count:Int,
                              private val meter:TransferMeter.Sending) {
    data class Summary(val key:String,val frame:Panel.Frame,val details:String?)
    companion object {
        private const val CHANNEL="verified_send"
        private const val CODE=81
        // Main thread only. A fresh action for each trip to the background.
        private val stops=mutableMapOf<String,()->Unit>()
        private val panels=mutableMapOf<String,Panel>()
        // Main-thread snapshots for the hub, separate from system notification
        // actions. No URI, name, sender, cancel callback or Activity in this map.
        private class Background(val panel:Panel,var token:String?=null)
        private val transfers=mutableMapOf<String,Background>()
        private var recent:Summary?=null
        private var finishedAt=0L
        private val changes=androidx.compose.runtime.mutableIntStateOf(0)
        val revision get()=changes.intValue
        private fun changed(){ changes.intValue++ }
        fun summary(c:Context):Summary? {
            if(!c.transferUnlocked())return null
            if(transfers.size>1)return Summary("",Panel.Frame("正在后台发送 "+transfers.size+" 批文件",
                "各批次独立传输，请在对应发送页查看详情。",-1,true),null)
            transfers.entries.singleOrNull()?.let { (key,batch) ->
                return Summary(key,batch.panel.frame(),batch.token)
            }
            if(SystemClock.elapsedRealtime()-finishedAt !in 0L until 30000L)recent=null
            return recent
        }
        fun dismiss(key:String){
            if(recent?.key==key){recent=null;changed()}
        }
        fun open(c:Context,id:String?)=if(id==null||!c.transferUnlocked())null else panels[id]
        fun requestStop(c:Context,id:String?) {
            if(id!=null && c.transferUnlocked())stops.remove(id)?.invoke()
        }
    }
    // Already-open detail views can see the outcome after retirement. They
    // never keep the Activity, worker, filenames, URIs or action callback.
    class Panel(val heading:String,private val meter:TransferMeter.Sending) {
        data class Frame(val title:String,val body:String,val percent:Int,val active:Boolean)
        private var final:Frame?=null
        fun frame()=final ?: Frame(heading,meter.status(),meter.percent(),true)
        fun end(title:String,body:String){
            if(final==null)final=Frame(title,body,-1,false)
        }
    }
    init { if(recent!=null){recent=null;changed()} }
    private val app=context.applicationContext
    private val manager=app.getSystemService(NotificationManager::class.java)
    private val handler=Handler(Looper.getMainLooper())
    private val tag="transfer-"+UUID.randomUUID()
    private var action:String?=null
    private var stop:PendingIntent?=null
    private var details:PendingIntent?=null
    private var previous=""
    private var last=0L
    private var ended=false
    private var displayed=false
    private val refresh=object:Runnable {
        override fun run(){
            if(ended || action==null)return
            if(runCatching { progress() }.getOrDefault(false))handler.postDelayed(this,1000)
            else hideNotification()
        }
    }

    fun background(cancel:()->Unit) {
        if(ended || transfers.containsKey(tag))return
        val heading="正在发送给"+kind+" · "+count+" 个文件"
        val batch=Background(Panel(heading,meter))
        transfers[tag]=batch
        recent=null
        changed()
        runCatching {
            if(!manager.areNotificationsEnabled())return
            manager.createNotificationChannel(NotificationChannel(CHANNEL,"小米互传发送进度",NotificationManager.IMPORTANCE_LOW))
            if(!enabled())return
            val token=UUID.randomUUID().toString()
            // Consume in requestStop after the final unlock check, not on
            // dispatch: the screen can lock again before onReceive runs.
            stop=PendingIntent.getBroadcast(app,CODE,Intent(app,StopOutgoing::class.java).setIdentifier(token),
                PendingIntent.FLAG_IMMUTABLE)
            details=PendingIntent.getActivity(app,CODE,Intent(app,OutgoingProgressActivity::class.java)
                .setIdentifier(token).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS),
                PendingIntent.FLAG_IMMUTABLE)
            panels[token]=Panel(heading,meter)
            batch.token=token
            action=token
            stops[token]=cancel
            refresh.run()
        }.onFailure{hideNotification()}
    }
    private fun enabled()=manager.areNotificationsEnabled() &&
        (manager.getNotificationChannel(CHANNEL)?.importance?:0)>0
    private fun present()=manager.activeNotifications.any {
        it.id==CODE && it.tag==tag && it.notification.actions?.any { a -> a.actionIntent==stop }==true
    }
    private fun builder()=Notification.Builder(app,CHANNEL)
        .setSmallIcon(R.drawable.ic_connect_tile)
        .setVisibility(Notification.VISIBILITY_SECRET)
        .setLocalOnly(true).setOnlyAlertOnce(true).setShowWhen(false)
    private fun progress():Boolean {
        // Do not bring back a dismissed notification. Dismissal hides it;
        // only the explicit action below requests cancellation.
        if(!enabled() || displayed && !present())return false
        val now=SystemClock.elapsedRealtime()
        val state=meter.status()
        if(displayed && previous==state && now-last<45000L)return true
        val percent=meter.percent()
        val note=builder().setContentTitle("小米互传 · 正在发送给"+kind+" · "+count+" 个文件")
            .setContentText(state).setStyle(Notification.BigTextStyle().bigText(state))
            .setContentIntent(checkNotNull(details))
            .setProgress(100,percent.coerceAtLeast(0),percent<0)
            .setOngoing(true).setTimeoutAfter(120000L)
            .addAction(Notification.Action.Builder(null,"停止发送",checkNotNull(stop))
                .setAuthenticationRequired(true).build()).build()
        manager.notify(tag,CODE,note)
        displayed=true
        previous=state
        last=now
        return true
    }
    private fun retire(){
        action?.let {
            stops.remove(it)
            panels.remove(it)?.end("进度入口已关闭","请回到原发送页查看本次传输。")
        }
        action=null
        handler.removeCallbacks(refresh)
        runCatching{stop?.cancel()}
        stop=null
        runCatching{details?.cancel()}
        details=null
    }
    fun hide(){
        if(transfers.remove(tag)!=null)changed()
        hideNotification()
    }
    private fun hideNotification(){
        transfers[tag]?.let { if(it.token!=null){it.token=null;changed()} }
        retire()
        if(displayed)runCatching{manager.cancel(tag,CODE)}
        displayed=false
    }
    fun finish(delivery:Delivery,cancelled:Boolean) {
        if(ended)return
        ended=true
        val show=displayed && runCatching {enabled() && present()}.getOrDefault(false)
        val (title,body)=when(delivery){
            Delivery.CONFIRMED -> "发送完成" to (kind+"已确认接收整批 "+count+" 个文件")
            Delivery.AWAITING_RECEIPT -> "接收结果待确认" to ("未收到整批回执，请先在"+kind+"查看，避免重复发送")
            Delivery.DECLINED -> "对方未接受" to "未发送文件内容"
            Delivery.SENDING -> if(cancelled)"发送已停止" to "已停止本次发送，请在对方设备核对已接收的文件"
                else "发送未完成" to "请在对方设备核对，确认后再重试"
        }
        if(transfers.remove(tag)!=null){
            finishedAt=SystemClock.elapsedRealtime()
            val result=if(delivery==Delivery.CONFIRMED)body else kind+" · "+count+" 个文件 · "+body
            recent=Summary(tag,Panel.Frame(title,result,-1,false),null)
            changed()
        }
        action?.let{panels[it]?.end(title,body)}
        retire()
        if(!show){hide();return}
        runCatching {
            val note=builder().setContentTitle("小米互传 · "+title).setContentText(body)
                .setStyle(Notification.BigTextStyle().bigText(body))
                .setTimeoutAfter(30000L).build()
            manager.notify(tag,CODE,note)
        }.onFailure { hide() }
    }
}

class StopOutgoing:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        OutgoingNotice.requestStop(context,intent.identifier)
    }
}
