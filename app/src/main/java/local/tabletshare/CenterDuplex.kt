// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.*
import local.tabletshare.lyra.*
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

/** One controller per authenticated phone session, independent of file/CAST slots.
 * Only the channel worker writes to the wire. Never replay a user action after reconnect. */
internal class CenterDuplex(private val gate:CenterChannel,private val grant:()->Boolean):LyraChannel.Listener {
    private class Command(val method:Int) {
        val result=CompletableDeferred<ByteArray>()
        val expires=SystemClock.elapsedRealtime()+8000
        var sent=false
    }
    private val pending=AtomicReference<Command?>()
    private val exchange=gate.exchange()
    private lateinit var link:LyraChannel
    @Volatile private var open=false
    private var openedAt=0L
    private var releaseAt=Long.MAX_VALUE
    private fun usable()=open&&grant()
    suspend fun request(method:Int):ByteArray {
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
        exchange.tick(now)?.let{
            check(grant())
            link.send(it)
            Log.i("TabletCenter","PHONE_POWER_QUERY")
        }
        openedAt=now
        open=true
    }
    override fun pollTransfer(){
        if(!usable())return
        val now=SystemClock.elapsedRealtime()
        val task=synchronized(this){
            val queued=pending.get()
            if(queued==null&&(now>=releaseAt||now-openedAt>=8000||gate.hasInbound())&&
                (link.profileDrained()||now-openedAt>=10000)){
                open=false
                link.close()
                return
            }
            queued
        }
        if(task!=null&&!task.sent&&task.result.isActive&&now<task.expires){
            task.sent=true
            link.send(CenterChannel.request(task.method,System.currentTimeMillis()))
            return
        }
        if(task==null)exchange.tick(now)?.let{
            link.send(it)
            Log.i("TabletCenter",if(it[0].toInt()==5)"PHONE_POWER_PUBLISHED" else "PHONE_POWER_QUERY")
        }
    }
    override fun received(data:ByteArray){
        // Keep the child until the reciprocal reply has left the parent's
        // queue. A battery reply must not terminate a pending locate command.
        try{
            check(usable())
            val task=pending.get()
            val now=SystemClock.elapsedRealtime()
            if(task!=null&&task.sent&&now<task.expires&&CenterChannel.response(task.method,data)>=0)
                task.result.complete(data.clone())
            if(CenterChannel.response(CenterChannel.POWER,data)>=0)releaseAt=now+750
            val reply=exchange.receive(data,now,System.currentTimeMillis())
            if(reply!=null&&usable()){
                link.send(reply)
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
