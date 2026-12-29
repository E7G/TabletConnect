// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import local.tabletshare.ui.ConfirmDialog
import local.tabletshare.ui.InterconnectivityTheme

/** A separate notification detail, never a second TransferActivity. */
class OutgoingProgressActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val token=intent.identifier
        val panel=OutgoingNotice.open(this,token)
        if(panel==null || savedInstanceState!=null){
            finish()
            return
        }
        setContent {
            InterconnectivityTheme {
                var frame by remember { mutableStateOf(panel.frame()) }
                var confirm by remember { mutableStateOf(false) }
                LaunchedEffect(panel){
                    while(!isFinishing){
                        if(!transferUnlocked()){finish(); break}
                        frame=panel.frame()
                        delay(350)
                    }
                }
                Surface(Modifier.fillMaxSize()){
                    Box(Modifier.safeDrawingPadding(),contentAlignment=Alignment.Center){
                        Column(Modifier.widthIn(max=560.dp).fillMaxWidth()
                            .verticalScroll(rememberScrollState()).padding(24.dp),
                            verticalArrangement=Arrangement.spacedBy(18.dp)){
                            Text("小米互传",style=MaterialTheme.typography.titleMedium,
                                color=MaterialTheme.colorScheme.primary)
                            Text(frame.title,style=MaterialTheme.typography.headlineSmall)
                            if(frame.active){
                                if(frame.percent<0) LinearProgressIndicator(Modifier.fillMaxWidth())
                                else LinearProgressIndicator(progress={frame.percent/100f},modifier=Modifier.fillMaxWidth())
                            }
                            Text(frame.body,style=MaterialTheme.typography.bodyLarge)
                            if(frame.active) Text("退出此页不会中断发送。",color=MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                                if(frame.active)OutlinedButton(onClick={confirm=true},modifier=Modifier.weight(1f)){
                                    Text("停止发送")
                                }
                                Button(onClick={finish()},modifier=Modifier.weight(1f)){
                                    Text(if(frame.active)"后台继续" else "完成")
                                }
                            }
                        }
                    }
                }
                if(frame.active && confirm)ConfirmDialog("停止本次发送？","不会删除对方已经保存的文件。",
                    "停止","继续发送",onDismiss={confirm=false},onConfirm={
                        confirm=false
                        if(OutgoingNotice.open(this@OutgoingProgressActivity,token)===panel)
                            OutgoingNotice.requestStop(this@OutgoingProgressActivity,token)
                        frame=panel.frame()
                    })
            }
        }
    }
    override fun onPause(){
        super.onPause()
        if(!isFinishing)finish()
    }
}
