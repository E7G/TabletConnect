// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.KeyguardManager
import android.os.Bundle
import android.os.PowerManager
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager.LayoutParams as WindowFlags
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import local.tabletshare.lyra.DesktopSession
import local.tabletshare.lyra.TabletDisplayLease

/** Foreground, view-only. Never request a screen from onCreate or onResume. */
class TabletDesktopActivity : ComponentActivity() {
    private var status by mutableStateOf("仅查看对端画面，不传触控。退出或锁屏即停止。")
    private var session by mutableStateOf<DesktopSession?>(null)
    private var aspect by mutableFloatStateOf(1f)
    private var probe by mutableStateOf(false)
    @Volatile private var resumedHere=false
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private val guard by lazy { getSystemService(KeyguardManager::class.java) }
    private val token by lazy { intent.getStringExtra("route") }

    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowFlags.FLAG_SECURE)
        WindowCompat.getInsetsController(window,window.decorView).apply {
            isAppearanceLightStatusBars=false
            isAppearanceLightNavigationBars=false
        }
        setContentView(ComposeView(this).apply {
            setContent { MaterialTheme(colorScheme=darkColorScheme()) { Viewer() } }
        })
    }

    override fun onResume(){super.onResume();resumedHere=true}
    override fun onPause(){
        resumedHere=false
        if(session!=null)stop("已离开，桌面连接已结束")
        super.onPause()
    }

    private fun stop(reason:String){
        val old=session
        session=null
        window.clearFlags(WindowFlags.FLAG_KEEP_SCREEN_ON)
        status=reason
        old?.close()
    }

    private fun start(checkOnly:Boolean){
        if(!resumedHere || session!=null)return
        val peer=PeerLinks.selectedSendPeer(token)?.takeIf{it.type==2}
        val parent=peer?.let { TextSync.channels[it.id] }
        val route=peer?.let { PeerLinks.shareRoute(it) }
        val pin=peer?.let { PeerLinks.pinned(it) }
        if(peer==null || parent==null || route==null || pin==null || route.token()!=token){
            stop("连接已更新，请返回设备中心重新选择平板")
            return
        }
        val lease=TabletDisplayLease(route,token,pin,checkOnly){
            resumedHere && TextSync.channels[peer.id]===parent && power.isInteractive && !guard.isDeviceLocked
        }
        lateinit var next:DesktopSession
        val events=object:DesktopSession.Listener {
            private fun post(update:()->Unit)=runOnUiThread {
                if(session===next && resumedHere)update()
            }
            override fun status(text:String)=post {status=text}
            override fun size(width:Int,height:Int)=post {
                if(width>0 && height>0)aspect=width.toFloat()/height
            }
            override fun ready()=post {window.addFlags(WindowFlags.FLAG_KEEP_SCREEN_ON)}
            override fun ended(reason:String)=post {stop(reason)}
        }
        next=DesktopSession(this,peer,null,events,lease,parent)
        aspect=1f
        probe=checkOnly
        status=if(probe)"检测中，不请求画面" else "正在准备显示区域…"
        session=next
        // The probe has no Surface. A display starts only on a fresh secure one.
        if(checkOnly)next.start()
    }

    @Composable private fun Viewer(){
        val peer=PeerLinks.selectedSendPeer(token)?.takeIf{it.type==2}
        val active=session
        Surface(modifier=Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(horizontal=16.dp,vertical=8.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    TextButton(onClick={stop("已退出");finish()}){Text("返回设备中心")}
                    Text("妙享桌面",style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
                    if(active!=null)TextButton(onClick={stop("已停止")}){Text("停止")}
                }
                Text(if(peer==null)"本次连接已失效，请重新选择设备" else status,
                    color=MaterialTheme.colorScheme.onSurfaceVariant)
                Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center){
                    if(active==null && peer!=null){
                        Column(horizontalAlignment=Alignment.CenterHorizontally){
                            Text(peer.name,style=MaterialTheme.typography.headlineSmall)
                            Spacer(Modifier.height(20.dp))
                            Button(onClick={start(false)}){Text("请求画面")}
                            TextButton(onClick={start(true)}){Text("只检测连接")}
                        }
                    }else if(active!=null && probe)CircularProgressIndicator()
                    else if(active!=null && peer!=null)key(active){
                        AndroidView(modifier=Modifier.aspectRatio(aspect).background(Color.Black),
                            factory={ctx -> SurfaceView(ctx).apply {
                                setSecure(true)
                                holder.addCallback(object:SurfaceHolder.Callback {
                                    override fun surfaceCreated(h:SurfaceHolder){
                                        if(session===active && resumedHere){
                                            active.mainSurface(h.surface)
                                            active.start()
                                        }
                                    }
                                    override fun surfaceChanged(h:SurfaceHolder,fmt:Int,w:Int,height:Int){}
                                    override fun surfaceDestroyed(h:SurfaceHolder){
                                        if(session===active)stop("显示区域已关闭")
                                    }
                                })
                            }})
                    }
                }
            }
        }
    }
}
