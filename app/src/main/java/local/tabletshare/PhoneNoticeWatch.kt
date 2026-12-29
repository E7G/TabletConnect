// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import local.tabletshare.lyra.LanDiscovery
import local.tabletshare.lyra.PhoneTopic

/** Main-thread ownership of one visible, session-only count. Never keep an
 * Activity, notification content, package name or account in Android's note. */
internal object PhoneNoticeWatch {
    private const val CHANNEL="phone_notice_count"
    private const val TAG="phone-notice-count"
    private const val CODE=75
    private val handler=Handler(Looper.getMainLooper())
    private var current by mutableStateOf<Watch?>(null)

    internal data class Row(val app:String,val count:Int,val updates:Int)
    private class Watch(val app:Context,val target:LanDiscovery.Target,val grant:PhoneTopic) {
        val token=grant.watchId
        val manager=app.getSystemService(NotificationManager::class.java)
        val cancel=PendingIntent.getBroadcast(app,CODE,
            Intent(app,StopNoticeWatch::class.java).setIdentifier(token),
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
        val details=PendingIntent.getActivity(app,CODE,
            Intent(app,PhoneNoticeActivity::class.java).setIdentifier(token)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS),
            PendingIntent.FLAG_IMMUTABLE)
        var shown=-1
        var shownUpdates=-1
        var announced=false
        var label by mutableStateOf("")
        var rows by mutableStateOf<List<Row>>(emptyList())
        fun posted()=manager.activeNotifications.any { entry ->
            entry.tag==TAG && entry.id==CODE && entry.notification.contentIntent==details && entry.notification.actions?.any { it.actionIntent==cancel }==true
        }
        fun update():Boolean {
            if(PeerLinks.phoneNotices.get()!==grant||!available(app,target)||
                !manager.areNotificationsEnabled()||(manager.getNotificationChannel(CHANNEL)?.importance?:0)<=0)return false
            val left=grant.remaining(TextSync.channels[target.id],PeerLinks.pinned(target),SystemClock.elapsedRealtime())
            if(left<=0)return false
            val totals=grant.tallies()
            if(totals.isEmpty())return false
            rows=totals.map{Row(it.packageName,it.count,it.updates)}
            val count=rows.sumOf{it.count}
            val capped=rows.any{it.count==PhoneTopic.MAX_KEYS}
            // Don't silently recreate a dismissed watch, even if the
            // dismissal broadcast is delayed relative to an incoming post.
            if(shown>=0 && !posted())return false
            val updates=rows.sumOf{it.updates}.coerceAtMost(999)
            val ready=grant.announced()
            if(shown!=count || shownUpdates!=updates || announced!=ready){
                label=when{
                    count==0 -> if(ready)"正在等待手机通知" else "正在准备通知通道"
                    capped -> "手机新通知 · 至少 $count 条"
                    else -> "手机新通知 · $count 条"
                }
                if(updates>0)label+=" · 更新 "+(if(updates==999)"999+" else updates.toString())+" 次"
                val untilLock=grant.untilLock()
                val note=Notification.Builder(app,CHANNEL)
                    .setSmallIcon(R.drawable.ic_connect_tile)
                    .setContentTitle(label).setContentIntent(details)
                    .setContentText(if(untilLock)"点按查看分项 · 本次亮屏，断连即停" else "点按查看分项 · 锁屏或断连即停")
                    .setVisibility(Notification.VISIBILITY_SECRET).setLocalOnly(true)
                    .setOngoing(true).setOnlyAlertOnce(true)
                    .apply {
                        if(untilLock)setShowWhen(false)
                        else setWhen(System.currentTimeMillis()+left).setUsesChronometer(true)
                            .setChronometerCountDown(true).setTimeoutAfter(left)
                    }
                    .setDeleteIntent(cancel)
                    .addAction(Notification.Action.Builder(null,"停止提醒",cancel).build()).build()
                manager.notify(TAG,CODE,note)
                shown=count;shownUpdates=updates;announced=ready
            }
            return true
        }
        fun remove(){
            rows=emptyList()
            label=""
            runCatching{details.cancel()}
            runCatching{cancel.cancel()}
            runCatching{manager.cancel(TAG,CODE)}
        }
    }
    private fun available(app:Context,target:LanDiscovery.Target)=
        target.type==1&&app.transferUnlocked()&&PeerLinks.shareRoute(target)!=null

    private val tick=object:Runnable {
        override fun run(){
            val watch=current?:return
            if(runCatching{watch.update()}.getOrDefault(false))handler.postDelayed(this,1000)
            else stop()
        }
    }
    fun start(context:Context,target:LanDiscovery.Target,grant:PhoneTopic,untilLock:Boolean):Boolean {
        val app=context.applicationContext
        if(current!=null||PeerLinks.phoneNotices.get()!==grant||!available(app,target))return false
        val watch=runCatching {
            val nm=app.getSystemService(NotificationManager::class.java)
            if(!nm.areNotificationsEnabled())return false
            nm.createNotificationChannel(NotificationChannel(CHANNEL,"手机通知计数",NotificationManager.IMPORTANCE_LOW))
            if((nm.getNotificationChannel(CHANNEL)?.importance?:0)<=0)return false
            Watch(app,target,grant)
        }.getOrNull()?:return false
        if(!grant.park(TextSync.channels[target.id],PeerLinks.pinned(target),SystemClock.elapsedRealtime(),untilLock)){
            watch.remove()
            return false
        }
        current=watch
        tick.run()
        return current===watch
    }
    // The notification carries only its random identifier. Resolve the route,
    // selected apps and current counts again on each tap. No fallback phone.
    internal data class Detail(val route:String,val rows:List<Row>,val remaining:Long)
    fun detail(token:String):Detail?{
        val w=current?:return null
        if(token!=w.token || PeerLinks.phoneNotices.get()!==w.grant ||
            !available(w.app,w.target) || !runCatching{w.posted()}.getOrDefault(false))return null
        val route=PeerLinks.shareRoute(w.target)?.token()?:return null
        if(PeerLinks.selectedSendPeer(route)!==w.target)return null
        val parent=TextSync.channels[w.target.id]?:return null
        val peer=PeerLinks.pinned(w.target)?:return null
        val now=SystemClock.elapsedRealtime()
        val rows=w.grant.review(token,parent,peer,now,w.app.transferUnlocked())
        val left=w.grant.remaining(parent,peer,now)
        if(rows.isEmpty()||left<=0)return null
        return Detail(route,rows.map{Row(it.packageName,it.count,it.updates)},left)
    }
    // Package labels stay in unlocked app UI, not in system notifications.
    fun breakdown(target:LanDiscovery.Target,token:String):List<Row> {
        val watch=current?:return emptyList()
        if(watch.target!==target || watch.token!=token || PeerLinks.phoneNotices.get()!==watch.grant ||
            !available(watch.app,target))return emptyList()
        return watch.rows
    }
    fun summary(target:LanDiscovery.Target)=current?.takeIf{it.target===target}?.let {
        it.label + if(it.grant.untilLock())" · 本次亮屏" else " · 限时"
    }
    fun tokenFor(target:LanDiscovery.Target)=current?.takeIf{it.target===target}?.token
    fun stopIf(token:String){if(current?.token==token)stop()}
    fun stop(){
        val watch=current?:return
        current=null
        handler.removeCallbacks(tick)
        PeerLinks.endNotices(watch.grant)
        watch.remove()
    }
    fun clearOrphans(context:Context){
        if(current==null)runCatching{context.getSystemService(NotificationManager::class.java).cancel(TAG,CODE)}
    }
}

class StopNoticeWatch:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        intent.identifier?.let{PhoneNoticeWatch.stopIf(it)}
    }
}
