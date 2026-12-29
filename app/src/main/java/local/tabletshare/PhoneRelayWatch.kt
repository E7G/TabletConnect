// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import local.tabletshare.lyra.*

/** No Activity in the lease. Only the foreground page has a UI delegate.
 * Parking never opens a new connection or touches the phone's screen. */
internal class PhoneRelayOwner(
    private val app:Context, val peer:LanDiscovery.Target, val route:PcSendRoute,
    pin:String, private val parent:LyraChannel, preset:String?
):DesktopSession.Listener {
    private val power=app.getSystemService(PowerManager::class.java)
    private val lock=app.getSystemService(KeyguardManager::class.java)
    private val main=Handler(Looper.getMainLooper())
    @Volatile var page:DesktopSession.Listener?=null
    private fun unlocked()=power.isInteractive&&!lock.isDeviceLocked&&TextSync.channels[peer.id]===parent
    private val lease=TabletDisplayLease.phone(route,route.token(),pin){unlocked()}
    val session=DesktopSession.phoneRelay(app,peer,this,lease,parent,preset)
    fun current()=unlocked() && PeerLinks.selectedSendPeer(route.token())===peer &&
        PeerLinks.shareRoute(peer)===route && !session.isClosed
    override fun status(text:String){page?.status(text)}
    override fun size(w:Int,h:Int){page?.size(w,h)}
    override fun ready(){page?.ready()}
    override fun relayChanged(){page?.relayChanged()}
    override fun ended(reason:String){
        main.post{
            val target=page
            if(target!=null)target.ended(reason) else PhoneRelayWatch.ended(this)
        }
    }
    fun close(){
        page=null
        // close() revokes input immediately. The authenticated child may
        // still drain the screen teardown for up to 1.2 s while unlocked.
        session.close()
    }
}

/** Main thread owns the single, voluntary watch. The existing connected-device
 * service owns the parent and revokes this watch when stopped or locked. */
internal object PhoneRelayWatch {
    private const val CHANNEL="phone_relay_wait"
    private const val CODE=74
    private val handler=Handler(Looper.getMainLooper())
    private var pending by mutableStateOf<Entry?>(null)
    fun clearOrphans(context:Context){
        if(pending==null)runCatching{context.getSystemService(NotificationManager::class.java).cancel("phone-wait",CODE)}
    }
    private class Entry(val app:Context,val owner:PhoneRelayOwner,val id:String,val counts:Boolean){
        val nm=app.getSystemService(NotificationManager::class.java)
        val tag="phone-wait"
        private val flags=PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT
        val open=PendingIntent.getActivity(app,CODE,Intent(app,PhoneRelayActivity::class.java)
            .setIdentifier(id),flags)
        val cancel=PendingIntent.getBroadcast(app,CODE,Intent(app,StopPhoneRelay::class.java)
            .setIdentifier(id),flags)
        var last:String?=null
        fun permitted()=nm.areNotificationsEnabled() &&
            (nm.getNotificationChannel(CHANNEL)?.importance?:0)>NotificationManager.IMPORTANCE_NONE
        fun update():Boolean {
            if(!owner.current()||!permitted())return false
            val hint=owner.session.relayHint(id)?:return false
            val label=listOfNotNull(
                when {hint.web->"有网页可接力";hint.app->"有应用可接力";else->null},
                if(counts && hint.count>0)"手机新通知 ${hint.count} 条" else null
            ).joinToString(" · ").ifEmpty { "正在等待手机接力" }
            if(last!=label){
                val note=Notification.Builder(app,CHANNEL)
                    .setSmallIcon(R.drawable.ic_connect_tile)
                    .setContentTitle(label)
                    .setContentText("点按回到接力页 · 锁屏或断连即停止")
                    .setContentIntent(open).setDeleteIntent(cancel)
                    .setVisibility(Notification.VISIBILITY_SECRET)
                    .setLocalOnly(true).setOngoing(true).setOnlyAlertOnce(true)
                    .setWhen(System.currentTimeMillis()+hint.remaining)
                    .setUsesChronometer(true).setChronometerCountDown(true)
                    .setTimeoutAfter(hint.remaining)
                    .addAction(Notification.Action.Builder(null,"停止等待",cancel).build()).build()
                nm.notify(tag,CODE,note)
                last=label
            }
            return true
        }
        fun remove(){
            open.cancel()
            cancel.cancel()
            runCatching{nm.cancel(tag,CODE)}
        }
    }
    private val tick=object:Runnable{
        override fun run(){
            val e=pending?:return
            if(runCatching{e.update()}.getOrDefault(false))handler.postDelayed(this,1000)
            else stop()
        }
    }
    fun park(context:Context,owner:PhoneRelayOwner,counts:Boolean):String? {
        if(pending!=null)return "已有手机在等待接力，请先停止"
        if(!owner.current())return "手机连接已结束"
        val app=context.applicationContext
        val nm=app.getSystemService(NotificationManager::class.java)
        val enabled=runCatching{
            nm.createNotificationChannel(NotificationChannel(CHANNEL,"手机应用接力",NotificationManager.IMPORTANCE_LOW))
            nm.areNotificationsEnabled() && (nm.getNotificationChannel(CHANNEL)?.importance?:0)>0
        }.getOrDefault(false)
        if(!enabled)return "请在系统设置中允许跨端智联的手机应用接力通知"
        val id=owner.session.parkRelay(counts)?:return "接力已变化，请重新连接"
        val e=runCatching{Entry(app,owner,id,counts)}.getOrNull()
        if(e==null||!runCatching{e.update()}.getOrDefault(false)){
            e?.remove()
            if(!owner.session.returnRelay(id,null))owner.close()
            return "未能显示后台提醒，等待未开启"
        }
        pending=e
        owner.page=null
        handler.postDelayed(tick,1000)
        return null
    }
    fun routeFor(id:String):String?=pending?.takeIf{it.id==id}?.owner?.route?.token()
    class Resumed(val owner:PhoneRelayOwner,val counts:Boolean)
    fun claim(token:String?,id:String?,shortcut:String?):Resumed? {
        val e=pending?:return null
        if(token!=e.owner.route.token()||id!=null&&id!=e.id)return null
        if(!e.owner.current()||!runCatching{e.permitted()}.getOrDefault(false)||!e.owner.session.returnRelay(e.id,shortcut)){
            stop();return null
        }
        remove(e)
        return Resumed(e.owner,shortcut==null&&e.counts)
    }
    private fun remove(e:Entry){
        pending=null;handler.removeCallbacks(tick);e.remove()
    }
    fun stop(){
        val e=pending?:return
        remove(e);e.owner.close()
    }
    fun stopIf(id:String){if(pending?.id==id)stop()}
    fun stopFor(token:String?){if(active(token))stop()}
    fun ended(owner:PhoneRelayOwner){if(pending?.owner===owner)stop()}
    fun waiting()=pending!=null
    fun active(token:String?)=token!=null&&pending?.owner?.route?.token()==token
}

class StopPhoneRelay:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){intent.identifier?.let{PhoneRelayWatch.stopIf(it)}}
}
