// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import local.tabletshare.lyra.ContinuityText
import local.tabletshare.lyra.LyraChannel

/** Only a new, deliberate tap on a currently authenticated destination can send. */
class SelectedTextActivity : ShareTextActivity() {
    // No result data: the source editor must not replace or delete the selection.
    override fun onPause() {
        super.onPause()
        if (!isFinishing) finish()
    }
}

open class ShareTextActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val selection=this is SelectedTextActivity
        if(selection){
            setResult(RESULT_CANCELED)
            if(savedInstanceState!=null || !transferUnlocked()){finish();return}
        }
        val text=runCatching {
            if(selection) ShareInput.selection(intent) else intent.getStringExtra(Intent.EXTRA_TEXT)
        }.getOrNull()
        if(text==null || !ContinuityText.canShare(text)){
            if(selection) Toast.makeText(this,"请选择 1–2047 字节的普通文字",Toast.LENGTH_SHORT).show()
            finish();return
        }
        val directed=!selection && intent.hasExtra(TransferActivity.TARGET)
        val route=if(directed)intent.getStringExtra(TransferActivity.TARGET) else null
        if(!directed && !selection)AutoLinks.restore(this)
        setContent {
            MaterialTheme {
                val view=LocalView.current
                DisposableEffect(view) {
                    val old=view.filterTouchesWhenObscured
                    view.filterTouchesWhenObscured=true
                    onDispose { view.filterTouchesWhenObscured=old }
                }
                Surface(modifier=Modifier.fillMaxSize()) {
                    Box(Modifier.safeDrawingPadding(),contentAlignment=Alignment.Center) {
                        Column(Modifier.widthIn(max=525.dp).verticalScroll(rememberScrollState()).padding(28.dp),
                            verticalArrangement=Arrangement.spacedBy(12.dp)) {
                            Text("发送到小米剪贴板",style=MaterialTheme.typography.headlineSmall)
                            Text("仅发送以下选中文字，覆盖所选设备的剪贴板。不会开启接收。")
                            Surface(Modifier.fillMaxWidth().heightIn(max=150.dp),shape=MaterialTheme.shapes.medium,
                                color=MaterialTheme.colorScheme.surfaceContainer) {
                                Text(text,Modifier.verticalScroll(rememberScrollState()).padding(16.dp))
                            }
                            val peerChoice=if(directed)PeerLinks.selectedSendPeer(route) else null
                            val online = PeerLinks.states.values.filter { it.online && (!directed || it.target===peerChoice) }
                            var chosen by remember {
                                mutableStateOf(peerChoice?.let { p -> TextSync.channels[p.id]?.let { p.id to it } })
                            }
                            var sent by remember { mutableStateOf(false) }
                            if(online.isEmpty()) Text(if(directed)"原设备连接已结束，请重新分享。" else "未连接设备，请先在跨端智联中完成验证。")
                            for(state in online) {
                                val peer=state.target
                                val channel=TextSync.channels[peer.id] ?: continue
                                val selected=chosen?.first==peer.id && chosen?.second===channel
                                OutlinedButton(onClick={chosen=peer.id to channel},modifier=Modifier.fillMaxWidth()) {
                                    Text((if(selected)"已选 · " else "")+peer.kind+" · "+peer.name,
                                        maxLines=1,overflow=TextOverflow.Ellipsis)
                                }
                            }
                            val target=chosen
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End) {
                                TextButton(onClick={finish()}) { Text("取消") }
                                Button(enabled=!sent && target!=null && online.any {
                                    it.target.id==target.first && TextSync.channels[target.first]===target.second
                                },onClick={
                                    if(!sent && target!=null && hasWindowFocus() &&
                                        (!directed || PeerLinks.selectedSendPeer(route)===peerChoice && peerChoice!=null)){
                                        sent=TextSync.share(this@ShareTextActivity,target.first,target.second,text)
                                        Toast.makeText(this@ShareTextActivity,
                                            if(sent)"已发出，请在对端粘贴核对" else "设备连接已变化，请重新选择",
                                            Toast.LENGTH_SHORT).show()
                                        if(sent)finish() else chosen=null
                                    }
                                }) { Text("确认发送") }
                            }
                        }
                    }
                }
            }
        }
    }
}
