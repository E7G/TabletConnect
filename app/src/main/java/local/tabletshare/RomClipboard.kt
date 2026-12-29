// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.Activity
import android.app.KeyguardManager
import android.content.*
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.*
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
import local.tabletshare.lyra.*

/** No local clipboard reads. Only a system-signed ROM service can supply authorized events. */
internal object RomClipboard {
    const val PKG="io.github.e7g.tabletconnect.clipaccess"
    private const val SERVER=PKG+".CopyService"
    const val APPROVE=PKG+".AllowActivity"
    fun systemUid(c:Context):Int?=runCatching{
        val pm=c.packageManager
        val info=pm.getApplicationInfo(PKG,0)
        val service=pm.getServiceInfo(ComponentName(PKG,SERVER),0)
        val activity=pm.getActivityInfo(ComponentName(PKG,APPROVE),0)
        info.uid.takeIf { uid->
            info.flags and ApplicationInfo.FLAG_SYSTEM!=0 && info.enabled &&
            service.exported && activity.exported && !service.directBootAware &&
            service.applicationInfo.uid==uid && activity.applicationInfo.uid==uid &&
            pm.checkSignatures("android",PKG)==PackageManager.SIGNATURE_MATCH &&
            pm.checkPermission("android.permission.READ_CLIPBOARD_IN_BACKGROUND",PKG)==0 &&
            pm.checkPermission("android.permission.SET_CLIP_SOURCE",PKG)==0 &&
            pm.checkPermission(android.Manifest.permission.INTERNET,PKG)!=0
        }
    }.getOrNull()
    fun binding(g:PcTextSync.Grant)=g.peer.type.toString()+":"+g.full
    private fun unlocked(c:Context)=c.getSystemService(PowerManager::class.java).isInteractive &&
        c.getSystemService(KeyguardManager::class.java).let{!it.isKeyguardLocked&&!it.isDeviceLocked}
    fun update(c:Context,g:PcTextSync.Grant){
        val token=AutoLinks.outgoing(c,g)
        val before=g.out
        if(before!=null && (before.token!=token || !g.ready || !unlocked(c))){
            close(g,token==null)
        }
        if(token==null || g.out!=null || !g.ready || !unlocked(c) ||
            SystemClock.elapsedRealtime()<g.retryAfter)return
        val uid=systemUid(c)
        if(uid==null){g.retryAfter=SystemClock.elapsedRealtime()+30000;return}
        val session=Session(c,g,token,uid)
        g.out=session
        PcTextSync.changed?.invoke()
        session.bind()
    }
    fun close(g:PcTextSync.Grant,revoke:Boolean=false){
        val session=g.out ?: return
        g.out=null
        session.close(revoke)
        PcTextSync.changed?.invoke()
    }
    class Session(private val c:Context,private val g:PcTextSync.Grant,val token:String,
                  private val uid:Int):ServiceConnection {
        var ready by mutableStateOf(false)
            private set
        var sent by mutableIntStateOf(0)
            private set
        private val handler=Handler(Looper.getMainLooper())
        private var bound=false
        private var service:Messenger?=null
        private val window=PcTextWindow.Outgoing(System.currentTimeMillis())
        private val timeout=Runnable { if(g.out===this&&!ready)fail() }
        private val reply=Messenger(Handler(Looper.getMainLooper()){ msg->
            if(msg.sendingUid==uid && g.out===this && service!=null){
                when(msg.what){
                    4 -> {ready=true;handler.removeCallbacks(timeout)}
                    5 -> if(ready)publish(msg.data)
                    6 -> {
                        if(AutoLinks.outgoing(c,g)==token)AutoLinks.setOutgoing(c,g,null)
                        RomClipboard.close(g)
                    }
                    7 -> fail() // system listener stopped; require a fresh binding
                }
            }
            true
        })
        private fun publish(data:Bundle){
            if(!unlocked(c)||!PcTextSync.outgoingReady(c,g)||AutoLinks.outgoing(c,g)!=token||
                uid!=systemUid(c))return
            val text=data.getString("text") ?: return
            val stamp=data.getLong("stamp")
            if(!window.accept(stamp,System.currentTimeMillis(),text)||PcTextSync.reflected(text))return
            PcTextSync.discardPending()
            if(TextSync.share(c,g.peer.id,g.channel,text,stamp))sent++
        }
        fun bind(){
            bound=runCatching { c.bindService(Intent().setClassName(PKG,SERVER),this,Context.BIND_AUTO_CREATE) }.getOrDefault(false)
            if(!bound)fail() else handler.postDelayed(timeout,5000)
        }
        private fun request(what:Int){
            val m=Message.obtain(null,what)
            m.replyTo=reply
            m.data.putString("peer",binding(g))
            m.data.putString("token",token)
            service?.send(m)
        }
        override fun onServiceConnected(name:ComponentName,binder:IBinder){
            if(g.out!==this)return
            if(name!=ComponentName(PKG,SERVER)||uid!=systemUid(c)){fail();return}
            service=Messenger(binder)
            begin()
        }
        // NotificationManager may publish the updated action/subtitle after onServiceConnected.
        // Never subscribe before it is visible. The original 5 s timeout still applies.
        private fun begin(){
            if(g.out!==this || service==null || ready)return
            if(!unlocked(c)||AutoLinks.outgoing(c,g)!=token){fail();return}
            if(!PcTextSync.outgoingReady(c,g)){
                handler.postDelayed({begin()},125)
                return
            }
            runCatching{request(1)}.onFailure{fail()}
        }
        override fun onServiceDisconnected(name:ComponentName)=fail()
        override fun onBindingDied(name:ComponentName)=fail()
        override fun onNullBinding(name:ComponentName)=fail()
        private fun fail(){
            if(g.out!==this)return
            g.retryAfter=SystemClock.elapsedRealtime()+10000
            RomClipboard.close(g)
        }
        fun close(revoke:Boolean){
            handler.removeCallbacksAndMessages(null)
            ready=false
            window.close()
            runCatching{request(if(revoke)3 else 2)}
            service=null
            if(bound)runCatching{c.unbindService(this)}
            bound=false
        }
    }
}

@Composable internal fun OutgoingSetting(g:PcTextSync.Grant){
    val c=LocalContext.current
    val available=remember(g){RomClipboard.systemUid(c)!=null}
    val token=AutoLinks.outgoing(c,g)
    val peer=g.peer
    val key=RomClipboard.binding(g)
    val out=g.out
    var pending by remember(g){mutableStateOf(false)}
    val launcher=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){ result->
        val data=result.data
        val value=data?.getStringExtra("token")
        if(pending && result.resultCode==Activity.RESULT_OK){
            if(data?.getStringExtra("peer")==key && value!=null && RomClipboard.systemUid(c)!=null &&
                !c.getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
                PcTextSync.current?.members?.get(peer.id)===g && g.ready &&
                AutoLinks.setOutgoing(c,g,value)){
                g.retryAfter=0L
                RomClipboard.update(c.applicationContext,g)
            }else Toast.makeText(c,"连接已变化，请重新授权",Toast.LENGTH_SHORT).show()
        }
        pending=false
    }
    Row(Modifier.fillMaxWidth().padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
        Column(Modifier.weight(1f).padding(end=8.dp)){
            Text("双向同步文字",style=MaterialTheme.typography.titleSmall)
            Text(when{
                !available->"本机 ROM 未集成剪贴板授权组件，目前仅支持后台接收"
                token==null->"仅从系统授权的应用发送新复制的普通文字。锁屏或断线暂停，不同步历史。请避开含敏感内容的应用。"
                out?.ready!=true->"等待系统授权服务"
                else->"已启用 · 本次从平板发出 ${out.sent} 条"
            },style=MaterialTheme.typography.bodySmall)
        }
        Switch(checked=token!=null,enabled=token!=null || (available && g.ready && !pending),
            onCheckedChange={on->
                if(on){
                    pending=true
                    runCatching{
                        launcher.launch(Intent().setClassName(RomClipboard.PKG,RomClipboard.APPROVE)
                            .putExtra("peer",key).putExtra("name",peer.name))
                    }.onFailure{pending=false;Toast.makeText(c,"系统授权不可用",Toast.LENGTH_SHORT).show()}
                }else if(AutoLinks.setOutgoing(c,g,null))RomClipboard.close(g,true)
            })
    }
}
