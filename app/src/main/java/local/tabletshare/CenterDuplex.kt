// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.*
import local.tabletshare.lyra.*
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

/** One controller per authenticated phone session, independent of file/CAST slots.
 * Only the channel worker writes to the wire. Never replay a user action after reconnect. */
internal class CenterDuplex(private val gate:CenterChannel,private val grant:()->Boolean,
    val cardOnly:Boolean=false,private val automatic:Boolean=false,
    private val powerVisible:()->Boolean={false}):LyraChannel.Listener {
    private val visit=cardOnly||automatic
    private class Command(val method:Int) {
        val result=CompletableDeferred<ByteArray>()
        val expires=SystemClock.elapsedRealtime()+8000
        var sent=false
    }
    private val pending=AtomicReference<Command?>()
    private val firstPower=CompletableDeferred<ByteArray>()
    private val exchange=gate.exchange()
    var locateHint by mutableStateOf("正在连接手机设备中心…")
        private set
    var visitSeconds by mutableStateOf(0)
        private set
    @Volatile private var cancelled=false
    fun endWait(){
        if(visit&&visitSeconds>0)cancelled=true
    }
    private lateinit var link:LyraChannel
    @Volatile private var open=false
    private var openedAt=0L
    private var releaseAt=Long.MAX_VALUE
    private var drainUntil=0L
    private fun usable()=open&&grant()
    suspend fun request(method:Int):ByteArray {
        check(!cardOnly){"正在等手机查询此平板"}
        // A foreground refresh can race the automatic first read. Join
        // that read even during setup; don't consume another phone slot.
        if(method==CenterChannel.POWER&&!automatic&&!firstPower.isCompleted){
            check(grant())
            val value=withTimeoutOrNull(8000){firstPower.await()}?:throw java.net.SocketTimeoutException()
            check(grant())
            return value.clone()
        }
        val task=Command(method)
        synchronized(this){
            check(usable()&&pending.compareAndSet(null,task))
        }
        try{
            return withTimeoutOrNull(8000){task.result.await()}?:error("no reply")
        }finally{
            pending.compareAndSet(task,null)
            task.result.cancel()
        }
    }
    override fun state(message:String){}
    override fun center()=gate
    override fun opened(){
        check(grant())
        Log.i("TabletCenter","PHONE_CHANNEL_READY")
        val now=SystemClock.elapsedRealtime()
        if(visit){
            check(if(automatic)exchange.welcomePhone(now) else exchange.listenForCard(now))
            openedAt=now
            open=true
            visitSeconds=exchange.visitSeconds(now)
            locateHint=if(automatic)"手机设备中心已连接，可直接在手机上打开本平板卡片。"
                else "请在 90 秒内从手机融合设备中心打开本平板卡片。"
            Log.i("TabletCenter",if(automatic)"PHONE_AUTO_LISTEN" else "PHONE_CARD_LISTEN")
            return
        }
        exchange.tick(now)?.let{
            check(grant())
            link.send(it)
            Log.i("TabletCenter","PHONE_POWER_QUERY")
        }
        openedAt=now
        open=true
    }
    // Neither a late reply nor a waiting UI may keep an expired tablet
    // slot alive. Ring STOP and the last outgoing cable update have their
    // own deadlines; cancelling a POWER read must not suppress either.
    private fun command(now:Long):Command? {
        val task=pending.get()?:return null
        if(task.method!=CenterChannel.POWER)return task
        if(now<task.expires && !gate.hasInbound() &&
            (!automatic || !cancelled && exchange.awaitingCard(now)))return task
        if(pending.compareAndSet(task,null))
            task.result.completeExceptionally(IllegalStateException("手机电量查询已结束"))
        return null
    }
    override fun pollTransfer(){
        if(!usable())return
        val now=SystemClock.elapsedRealtime()
        val task=synchronized(this){
            if(visit&&cancelled)exchange.cancelVisit()
            val queued=command(now)
            val waiting=if(visit){
                val seconds=exchange.visitSeconds(now)
                visitSeconds=if(exchange.visitPlaying())0 else seconds
                // The short final battery reply is not a new card visit.
                // Close normally as soon as it has drained.
                seconds>0 || automatic && exchange.finishingPower(now)
            }else exchange.awaitingCard(now)
            if(queued==null&&!waiting&&!exchange.holdingLocate(now)&&
                (visit||now>=releaseAt||now-openedAt>=8000||gate.hasInbound())){
                // A manual visit can outlive the ten-second battery timer.
                // Start draining from the final reply, not from channel open.
                if(drainUntil==0L)drainUntil=if(visit)now+2000 else openedAt+10000
                if(link.profileDrained()||now>=drainUntil){
                    open=false
                    Log.i("TabletCenter","PHONE_LOCAL_RELEASE")
                    link.close()
                    return
                }
            }
            queued
        }
        if(task!=null&&!task.sent&&task.result.isActive&&now<task.expires){
            if(task.method==CenterChannel.POWER&&exchange.pendingPower(now)){
                task.sent=true
                return
            }
            val wire=when{
                automatic -> exchange.visitRequest(task.method,now,System.currentTimeMillis())
                task.method==CenterChannel.POWER -> exchange.refreshPower(now)
                else -> CenterChannel.request(task.method,System.currentTimeMillis())
            }
            if(wire==null){
                task.result.completeExceptionally(IllegalStateException("手机通道已释放"))
                return
            }
            task.sent=true
            link.send(wire)
            return
        }
        if(automatic&&task==null&&!cancelled){
            exchange.idlePhoneSnapshot(now)?.let{
                if(usable()&&!cancelled&&exchange.awaitingCard(SystemClock.elapsedRealtime())){
                    link.send(it)
                    Log.i("TabletCenter","PHONE_POWER_SNAPSHOT_QUEUED")
                }
            }
        }
        if(automatic&&task==null&&visitSeconds in 1..3&&powerVisible()){
            exchange.tailPower(now)?.let{
                link.send(it)
                Log.i("TabletCenter","PHONE_AUTO_POWER_QUERY")
            }
        }
        if(task==null||exchange.holdingLocate(now))exchange.tick(now)?.let{
            link.send(it)
            if(it[0].toInt()==6){
                releaseAt=now+2000
                if(visit)locateHint=if(exchange.visitPlaying())"平板正在响铃，可在手机或本机停止。"
                    else if(automatic)"本次查找已结束，正在释放设备状态通道。"
                    else "本次查找已结束。倒计时内可继续使用原连接。"
            }
            else Log.i("TabletCenter",if(it[0].toInt()==5)"PHONE_POWER_PUBLISHED" else "PHONE_POWER_QUERY")
        }
    }
    override fun received(data:ByteArray){
        // Keep the child until the reciprocal reply has left the parent's
        // queue. A battery reply must not terminate a pending locate command.
        try{
            check(usable())
            if(visit&&cancelled)exchange.cancelVisit()
            val now=SystemClock.elapsedRealtime()
            val task=command(now)
            val answering=exchange.pendingPower(now)&&CenterChannel.response(CenterChannel.POWER,data)>=0
            val reply=exchange.receive(data,now,System.currentTimeMillis())
            // The automatic tail response can arrive after the tap but before
            // pollTransfer sees the command. Complete only on an accepted read.
            val fresh=answering&&exchange.powerAcceptedAt(now)&&usable()
            if(task!=null && now<task.expires && (if(task.method==CenterChannel.POWER)
                    fresh else task.sent&&CenterChannel.response(task.method,data)>=0))
                task.result.complete(data.clone())
            if(fresh&&!visit&&!firstPower.isCompleted){
                releaseAt=now+750
                val waiting=exchange.offerLocate(now)
                if(waiting)locateHint="连接已就绪，请在 90 秒内打开手机融合设备中心，点此平板卡片。"
                Log.i("TabletCenter",if(waiting)"PHONE_CARD_WAIT" else "PHONE_POWER_ONLY")
                firstPower.complete(data.clone())
            }
            if(reply!=null&&usable()){
                link.send(reply)
                if(visit&&reply[0].toInt()==6&&reply[2].toInt()==CenterChannel.START&&
                    CenterChannel.response(CenterChannel.START,reply)!=0){
                    locateHint=if(FindPad.cooldownSeconds()>0)"两次请求间隔过短，未重复播放。"
                        else "本次未能响铃，请检查声音设置和响铃权限。"
                }
                if(reply[0].toInt()==6&&reply[2].toInt()==CenterChannel.STATUS){
                    locateHint=when(CenterChannel.response(CenterChannel.STATUS,reply)){
                        CenterChannel.IDLE -> "已回复手机查询，请在手机上点「响铃查找」。"
                        CenterChannel.RINGING -> "平板正在响铃"
                        else -> "未允许这台手机查找平板"
                    }
                }
                if(releaseAt!=Long.MAX_VALUE)releaseAt=now+750
                Log.i("TabletCenter",if(reply[0].toInt()==5)"PHONE_POWER_REPLIED" else "PHONE_FIND_REPLIED")
            }
        }finally{
            data.fill(0)
        }
    }
    suspend fun run(c:Context,target:LanDiscovery.Target,full:String,parent:LyraChannel){
        try{
            runInterruptible(Dispatchers.IO){
                check(grant()&&target.type==1)
                val identity=computerIdentity(c,target,full)
                link=LyraChannel(CenterChannel.SERVICE,centerIdentity(c),this,
                    LyraAccountAuth(identity),identity.discoveryId,Build.MODEL)
                // Some phones accept a single proxy query. When the phone initiates
                // QuickConnect, the independent inbound path serves both ways.
                link.use{it.runCenter(parent){grant()}}
            }
        }finally{
            val task=synchronized(this){open=false;pending.getAndSet(null)}
            firstPower.completeExceptionally(IllegalStateException("offline"))
            task?.result?.completeExceptionally(IllegalStateException("offline"))
        }
    }
}

internal fun centerIdentity(c:Context):ByteArray{
    val signer=c.packageManager.getPackageInfo(c.packageName,
        PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!.apkContentsSigners.first()
    val digest=MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()).joinToString(""){"%02X".format(it.toInt() and 255)}
    return LyraProtocol.channelUserInfo(c.packageName,digest)
}
