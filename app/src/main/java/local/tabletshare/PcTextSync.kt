// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.*
import android.content.*
import android.os.PersistableBundle
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import local.tabletshare.lyra.*
import java.util.UUID

/** Only the user's per-device choice persists. Each reconnect/unlock creates
 * a fresh, initially muted window. No background reads of the local clipboard. */
internal object PcTextSync {
    const val CHANNEL = "account_links"
    const val NOTIFICATION = 53
    const val STOP = "local.tabletshare.END_PC_TEXT."
    class Grant(val peer:LanDiscovery.Target, val full:String, val channel:LyraChannel, route:PcSendRoute) {
        val window=PcTextWindow(route,SystemClock.elapsedRealtime())
        var received by mutableIntStateOf(0)
        var ready by mutableStateOf(false)
        var out by mutableStateOf<RomClipboard.Session?>(null)
        var retryAfter=0L
    }
    class Group(context:Context) {
        val action = STOP + UUID.randomUUID()
        val stop = PendingIntent.getService(context,55,
            Intent(context,PeerLinkService::class.java).setAction(action),
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
        val members=mutableStateMapOf<String,Grant>()
        var checkedAt=-1000L
        var visible=false
    }
    var changed:(()->Unit)?=null
    var current by mutableStateOf<Group?>(null)
        private set
    private val workers=java.util.concurrent.ConcurrentHashMap<String,Grant>()
    private val latest=PcTextWindow.Latest()
    private val main=android.os.Handler(android.os.Looper.getMainLooper())
    private val scheduled=java.util.concurrent.atomic.AtomicBoolean()
    private var lastWrite=-250L
    private val echo=PcTextWindow.Echo()
    private val forgetEcho=Runnable { echo.clear() }
    private fun clearEcho(){
        main.removeCallbacks(forgetEcho)
        echo.clear()
    }
    fun reflected(text:String)=echo.matches(text,SystemClock.elapsedRealtime())

    fun notifications(context:Context):Boolean {
        val manager=context.getSystemService(NotificationManager::class.java)
        return manager.areNotificationsEnabled() &&
            (manager.getNotificationChannel(CHANNEL)?.importance ?: 0)>0
    }
    private fun awake(c:Context)=c.transferUnlocked()

    fun set(c:Context,peer:LanDiscovery.Target,route:PcSendRoute,full:String,on:Boolean):Boolean {
        if(PeerLinks.clipboardRoute(peer)!==route || PeerLinks.pinned(peer)!=full ||
            (on && (changed==null || TextSync.current!=null || !notifications(c) || !awake(c))) ||
            !AutoLinks.setBackgroundText(c,peer,full,on))return false
        if(!on)workers[peer.id]?.let { RomClipboard.close(it,true) }
        tick(c.applicationContext,peer)
        return true
    }
    private fun groupRevoke(group:Group) {
        group.members.values.toList().forEach { RomClipboard.close(it,true) }
    }
    fun disableAll(c:Context,expected:Group) {
        if(current!==expected)return
        groupRevoke(expected)
        AutoLinks.clearBackgroundText(c)
        stop()
    }
    fun detach(id:String,peer:LanDiscovery.Target?=null) {
        val group=current ?: return
        val g=group.members[id] ?: return
        if(peer!=null && g.peer!==peer)return
        RomClipboard.close(g)
        g.window.close()
        workers.remove(id,g)
        group.members.remove(id)
        if(group.members.isEmpty()){
            clearEcho()
            group.stop.cancel()
            current=null
            latest.clear()
        }
        changed?.invoke()
    }
    // Suspending a live session is not the same as switching off its preference.
    fun stop() {
        clearEcho()
        val group=current ?: return
        workers.values.forEach { RomClipboard.close(it); it.window.close() }
        workers.clear()
        latest.clear()
        group.members.clear()
        group.stop.cancel()
        current=null
        changed?.invoke()
    }

    private fun matching(id:String,link:LyraChannel?)=workers[id]?.takeIf {
        it.channel===link && TextSync.channels[id]===link
    }
    fun live(id:String,link:LyraChannel?)=
        matching(id,link)?.window?.ready(SystemClock.elapsedRealtime())==true
    class Arrival(val window:PcTextWindow,val stamp:Long,val order:Long)
    fun arrival(id:String,link:LyraChannel?):Arrival? = synchronized(latest) {
        val g=matching(id,link) ?: return null
        val stamp=SystemClock.elapsedRealtime()
        if(!g.window.ready(stamp))return null
        Arrival(g.window,stamp,latest.begin())
    }
    fun offer(context:Context,id:String,link:LyraChannel?,frame:ByteArray,arrival:Arrival) {
        val g=matching(id,link) ?: return
        if(g.window!==arrival.window)return
        val age=SystemClock.elapsedRealtime()-arrival.stamp
        if(age !in 0L until PcTextWindow.MAX_PENDING_MS)return
        if(latest.offer(g.window,frame,arrival.stamp,arrival.order) &&
            scheduled.compareAndSet(false,true))main.post { flush(context) }
    }
    fun discardPending()=latest.clear()

    // Always revalidate the exact posted stop action before a write. Idle
    // watchdog checks are shared across devices to avoid polling per peer.
    private fun posted(c:Context,group:Group,now:Long,force:Boolean):Boolean {
        if(force || now-group.checkedAt>=1000L || !group.visible){
            group.visible=runCatching {
                notifications(c) && c.getSystemService(NotificationManager::class.java).activeNotifications.any { n ->
                    n.id==NOTIFICATION && n.notification.actions?.any { it.actionIntent==group.stop }==true
                }
            }.getOrDefault(false)
            group.checkedAt=now
        }
        return group.visible
    }

    // Called on the existing foreground service's main thread, including
    // when the device is unlocked or its authenticated channel is replaced.
    fun tick(c:Context,peer:LanDiscovery.Target) {
        val id=peer.id
        val full=PeerLinks.pinned(peer)
        val route=PeerLinks.clipboardRoute(peer)
        val link=TextSync.channels[id]
        val old=workers[id]
        if(old!=null && old.peer!==peer)return
        if(changed==null || full==null || link==null || route==null || TextSync.current?.test==true ||
            !AutoLinks.backgroundText(c,peer,full) || !awake(c)){
            if(old!=null)detach(id,peer)
            return
        }
        if(old!=null && (old.channel!==link || old.full!=full || !old.window.active(SystemClock.elapsedRealtime())))
            detach(id,peer)
        var g=workers[id]
        if(g==null){
            if(!notifications(c) || !route.live())return
            g=Grant(peer,full,link,route)
            val group=current ?: Group(c).also { current=it }
            group.members[id]=g
            workers[id]=g
            changed?.invoke()
        }
        val group=current ?: return
        val now=SystemClock.elapsedRealtime()
        if(!g.window.check(route,true,posted(c,group,now,false),now)){
            // Do not recreate a dismissed/blocked notification every 250 ms.
            if(!group.visible)disableAll(c,group) else detach(id,peer)
            return
        }
        g.ready=g.window.ready(now)
        RomClipboard.update(c,g)
    }
    const val BIDIRECTIONAL="双向剪贴板已授权"
    fun outgoingReady(c:Context,g:Grant):Boolean {
        val group=current ?: return false
        val now=SystemClock.elapsedRealtime()
        if(g.out==null || !g.ready || !awake(c) || TextSync.current?.test==true ||
            PeerLinks.pinned(g.peer)!=g.full || matching(g.peer.id,g.channel)!==g ||
            !g.window.check(PeerLinks.clipboardRoute(g.peer),true,true,now))return false
        return runCatching{
            notifications(c) && c.getSystemService(NotificationManager::class.java).activeNotifications.any {
                it.id==NOTIFICATION && it.notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)==BIDIRECTIONAL &&
                it.notification.actions?.any{action->action.actionIntent==group.stop}==true
            }
        }.getOrDefault(false)
    }
    private fun flush(c:Context){
        val wait=250L-(SystemClock.elapsedRealtime()-lastWrite)
        if(wait>0){main.postDelayed({flush(c)},wait);return}
        scheduled.set(false)
        val group=current ?: return
        if(TextSync.current?.test==true || !awake(c)){stop();return}
        if(!posted(c,group,SystemClock.elapsedRealtime(),true)){disableAll(c,group);return}
        for(g in group.members.values.toList()){
            val peer=g.peer
            if(matching(peer.id,g.channel)!==g || PeerLinks.pinned(peer)!=g.full ||
                !AutoLinks.backgroundText(c,peer,g.full) ||
                !g.window.check(PeerLinks.clipboardRoute(peer),awake(c),true,SystemClock.elapsedRealtime())){
                detach(peer.id,peer)
                continue
            }
            val item=latest.take(g.window,SystemClock.elapsedRealtime()) ?: continue
            val written=runCatching {
                val clip=ClipData.newPlainText("小米剪贴板",item.text)
                clip.description.extras=PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE,true)
                    putBoolean(ClipDescription.EXTRA_IS_REMOTE_DEVICE,true)
                }
                c.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
            }.isSuccess
            if(written){
                lastWrite=SystemClock.elapsedRealtime()
                clearEcho()
                if(group.members.values.any { it.out?.ready==true }){
                    echo.record(item.text,lastWrite)
                    main.postDelayed(forgetEcho,PcTextWindow.Echo.LIMIT_MS)
                }
                g.received++
                android.util.Log.i("TabletLink","CLIP_TEXT_WRITTEN")
            }else{
                AutoLinks.setBackgroundText(c,peer,g.full,false)
                detach(peer.id,peer)
                Toast.makeText(c,"无法写入剪贴板，已关闭这台设备的文字接收",Toast.LENGTH_SHORT).show()
            }
            return
        }
    }
}

@Composable internal fun PcTextStatus(group:PcTextSync.Group) {
    val context=LocalContext.current
    Row(Modifier.fillMaxWidth().padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
        Text("跨设备剪贴板 · "+group.members.values.count{it.ready}+" 台接收 · "+group.members.values.count{it.out?.ready==true}+" 台双向",
            modifier=Modifier.weight(1f),color=deviceTextColor())
        TextButton(onClick={PcTextSync.disableAll(context,group)}) { Text("全部关闭") }
    }
}

@Composable internal fun PcTextSetting(peer:LanDiscovery.Target) {
    val context=LocalContext.current
    val route=PeerLinks.clipboardRoute(peer) ?: return
    val full=PeerLinks.pinned(peer) ?: return
    val enabled=AutoLinks.backgroundText(context,peer,full)
    val saved=AutoLinks.automatic(context)[peer.id]==peer.type.toString()+":"+full
    val grant=PcTextSync.current?.members?.get(peer.id)
    var review by remember(route){mutableStateOf(false)}
    var denied by remember(route){mutableStateOf(false)}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){ ok ->
        denied=!ok
        if(ok)review=true
    }
    LifecycleResumeEffect(route){onPauseOrDispose{review=false}}
    fun set(on:Boolean){
        review=false
        if(!PcTextSync.set(context,peer,route,full,on))
            Toast.makeText(context,"连接或通知已变化，请重新选择设备",Toast.LENGTH_SHORT).show()
    }
    Row(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
        Column(Modifier.weight(1f).padding(end=12.dp)){
            Text("后台接收文字",style=MaterialTheme.typography.titleSmall)
            Text(when{
                !saved->"请先开启自动重连并记住这台设备"
                !enabled->"在这台${peer.kind}上复制，直接在平板粘贴"
                !PcTextSync.notifications(context)->"需要允许跨端智联通知"
                grant?.ready!=true->"正在准备接收"
                else->"已开启 · 本次已接收 ${grant.received} 条 · 解锁后自动恢复"
            },style=MaterialTheme.typography.bodySmall)
        }
        Switch(checked=enabled,enabled=saved||enabled,onCheckedChange={if(it)review=true else set(false)})
    }
    if(grant!=null && enabled)key(grant){OutgoingSetting(grant)}
    if(!review)return
    val notify=PcTextSync.notifications(context)
    val ask=!denied && context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=
        android.content.pm.PackageManager.PERMISSION_GRANTED
    AlertDialog(onDismissRequest={review=false},
        title={Text("后台接收「"+peer.name+"」复制的文字？")},
        text={Text("亮屏解锁时，新文字会覆盖平板剪贴板，可能包括验证码和密码。锁屏或断线暂停，解锁并验证连接后自动恢复，不补发之前的内容。\n\n仅接收最多 2047 字节的纯文字。此开关不会允许自动外发或下载文件。可在这里单独关闭，或从通知关闭所有设备的文字接收。"+
            if(notify)"" else "\n\n请先允许通知，以便随时停止。")},
        confirmButton={TextButton(onClick={
            review=false
            when{
                notify->set(true)
                ask->permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                else->runCatching {
                    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE,context.packageName))
                }.onFailure{Toast.makeText(context,"请在系统设置中开启通知",Toast.LENGTH_SHORT).show()}
            }
        }){Text(when{notify->"开启";ask->"允许通知";else->"通知设置"})}},
        dismissButton={TextButton(onClick={review=false}){Text("取消")}})
}
