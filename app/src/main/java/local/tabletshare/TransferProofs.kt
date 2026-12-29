// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import local.tabletshare.lyra.ExpressInbox.ScreenWindow.Delivery
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.ComposeView
import local.tabletshare.ui.InterconnectivityTheme
import local.tabletshare.lyra.TransferMeter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.tabletshare.lyra.TransferProof

@Composable private fun ReceivedItem(index:Int,item:TransferProof,valid:()->Boolean={true}){
    val context=LocalContext.current
    val host=LocalLifecycleOwner.current
    val scope=rememberCoroutineScope()
    var opening by remember(item){mutableStateOf(false)}
    var stale by remember(item){mutableStateOf(false)}
    val saved by produceState<ReceivedDownloads.Download?>(null,item,context){
        if(context.transferUnlocked())value=withContext(Dispatchers.IO){ReceivedDownloads.lookup(context,item)}
    }
    val row=saved.takeUnless{stale}
    Text((index+1).toString()+". \u2068"+(row?.name?:item.name)+"\u2069 · "+item.size+" 字节",
        color=deviceTextColor(),style=MaterialTheme.typography.titleSmall)
    if(row==null||row.name!=item.name)Text(when{
        stale -> "文件状态已变化，请在下载目录确认"
        row==null -> "清单名称 · 未确认当前文件名"
        else -> "清单名称：\u2068"+item.name+"\u2069"
    },style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    if(row?.type!=null)TextButton(enabled=!opening,onClick={
        opening=true
        scope.launch {
            try {
                val intent=withContext(Dispatchers.IO){ReceivedDownloads.chooser(context,item,row)}
                if(host.lifecycle.currentState!=Lifecycle.State.RESUMED||!context.transferUnlocked()||!valid())return@launch
                if(intent==null)stale=true
                else runCatching{context.startActivity(intent)}.onFailure{
                    android.widget.Toast.makeText(context,"请在下载目录打开",android.widget.Toast.LENGTH_SHORT).show()
                }
            }finally{opening=false}
        }
    }){Text("打开文件")}
}

/** Only a user tap on this batch's immutable notification opens this private screen.
 * Do not resolve an obsolete notification against the newest download. */
class BatchReceiptActivity:ComponentActivity(){
    private var items by mutableStateOf(emptyList<TransferProof>())
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if(savedInstanceState!=null){finish();return}
        setContentView(ComposeView(this).apply{
            setContent {
                InterconnectivityTheme {
                    val rows=items
                    if(rows.isNotEmpty())ReceiptPage(rows){finish()}
                }
            }
        })
    }
    override fun onResume(){
        super.onResume()
        if(isFinishing)return
        val rows=QuickReceive.receiptFor(this,intent.identifier)
        if(rows.isEmpty()){
            if(transferUnlocked())android.widget.Toast.makeText(this,"本次收件入口已失效，请在下载目录查看",android.widget.Toast.LENGTH_SHORT).show()
            finish()
        }else items=rows
    }
    override fun onPause(){
        items=emptyList()
        super.onPause()
        if(!isFinishing)finish()
    }
}

@Composable private fun ReceiptPage(items:List<TransferProof>,valid:()->Boolean={true},done:()->Unit){
    val total=remember(items){TransferMeter.size(items.sumOf { it.size })}
    Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.surface){
        Box(Modifier.safeDrawingPadding(),contentAlignment=Alignment.TopCenter){
            Column(Modifier.widthIn(max=760.dp).fillMaxSize().padding(horizontal=20.dp)){
                Row(Modifier.fillMaxWidth().padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text("已保存的收件",style=MaterialTheme.typography.headlineSmall)
                        Text("${items.size} 个文件 · $total · 已保存到 Download",
                            color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodyMedium)
                    }
                    TextButton(onClick=done){Text("完成")}
                }
                LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(12.dp),
                    contentPadding=PaddingValues(bottom=24.dp)){
                    itemsIndexed(items){ index,item ->
                        var expanded by remember(item){mutableStateOf(false)}
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth().padding(16.dp)){
                                ReceivedItem(index,item,valid)
                                TextButton(onClick={expanded=!expanded}){
                                    Text(if(expanded)"收起校验信息" else "查看收件时 SHA-256")
                                }
                                if(expanded)DigestDetails(item,true)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun DigestDetails(item:TransferProof,received:Boolean){
    if(received)Text(if(item.senderMatched)"与发送清单 SHA-256 一致"
        else "仅本地回读 · 无可比对的发送方摘要",
        color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
    SelectionContainer {
        Text(item.sha256,fontFamily=FontFamily.Monospace,
            style=MaterialTheme.typography.bodySmall,color=deviceTextColor())
    }
}

/** A short-lived selector for this unlocked session, independent of the
 * single-use notification. Never resolve a batch by visual position. */
@Composable internal fun RecentDeliveries(){
    val rows=QuickReceive.deliveries
    if(rows.isEmpty())return
    val context=LocalContext.current
    var open by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Delivery?>(null) }
    fun dismiss(){open=false;selected=null}
    LifecycleResumeEffect(Unit){onPauseOrDispose{dismiss()}}
    FilledTonalButton(modifier=Modifier.fillMaxWidth().padding(top=6.dp),
        onClick={if(context.transferUnlocked())open=true}){
        Text("最近收件 · ${rows.size} 批")
    }
    if(!open)return
    var now by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit){
        while(open){
            if(!context.transferUnlocked()){dismiss();break}
            now=android.os.SystemClock.elapsedRealtime()
            kotlinx.coroutines.delay(1000)
        }
    }
    val row=selected
    if(row!=null){
        val files=if(row in rows && now-row.created<Delivery.TTL_MS)
            QuickReceive.recentFiles(context,row) else emptyList()
        if(files.isEmpty()){
            LaunchedEffect(row){selected=null}
            return
        }
        key(row){
            androidx.compose.ui.window.Dialog(onDismissRequest={selected=null},
                properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn,usePlatformDefaultWidth=false)){
                ReceiptPage(files,valid={QuickReceive.recentFiles(context,row).isNotEmpty()}){selected=null}
            }
        }
        return
    }
    AlertDialog(
        properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn),
        onDismissRequest={dismiss()},
        title={Text("最近收件")},
        text={
            Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
                Text("只显示 5 分钟内自动收到的最近 5 批，熄屏即清空。清空列表不会删除下载的文件。",
                    style=MaterialTheme.typography.bodyMedium)
                LazyColumn(Modifier.weight(1f,fill=false),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    itemsIndexed(rows){index,entry ->
                        val kind=when(entry.source){1->"手机";2->"平板";else->"电脑"}
                        val age=(now-entry.created).coerceAtLeast(0L)/1000
                        val time=when{age<5 -> "刚刚";age<60 -> "${age} 秒前";else -> "${age/60} 分钟前"}
                        Card(onClick={
                            if(QuickReceive.recentFiles(context,entry).isNotEmpty())selected=entry
                        },modifier=Modifier.fillMaxWidth()){
                            Column(Modifier.padding(14.dp)){
                                Text(if(index==0)"最新 · $kind · $time" else "$kind · $time",
                                    style=MaterialTheme.typography.titleSmall)
                                Text("${entry.count} 个文件 · ${TransferMeter.size(entry.bytes)}",
                                    color=MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        },dismissButton={TextButton(onClick={QuickReceive.clearRecent();dismiss()}){Text("清空列表")}},
        confirmButton={TextButton(onClick={dismiss()}){Text("完成")}}
    )
}

/** Never persist a receipt or copy one to notifications or the clipboard. */
@Composable internal fun TransferProofs(items: List<TransferProof>, received: Boolean, previous:Boolean=false) {
    if (items.isEmpty()) return
    var show by remember(items) { mutableStateOf(false) }
    LifecycleResumeEffect(items){onPauseOrDispose{show=false}}
    TextButton(onClick={ show=true }) { Text((if(previous)"上次收件 · " else if(received)"本次收件 · " else "查看 SHA-256 · ")+items.size+" 个文件") }
    if (show) AlertDialog(
        properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn),
        onDismissRequest={show=false},
        title={Text(if(previous)"上次收件 · 保存校验通过" else if(received)"保存校验通过" else "发送文件摘要")},
        text={
            Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text(if(received)"保存时已逐个回读 Download。以下 SHA-256 为收件时的摘要，打开文件将由你选择应用。"
                     else "以下摘要来自本次实际发送的内容。对端已回执，但未核验对端保存的文件。")
                LazyColumn(Modifier.heightIn(max=320.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(items) { index,item ->
                        key(item){ Column {
                            if(received)ReceivedItem(index,item)
                            else Text((index+1).toString()+". \u2068"+item.name+"\u2069 · "+item.size+" 字节",
                                color=deviceTextColor(),style=MaterialTheme.typography.titleSmall)
                            DigestDetails(item,received)
                        }}
                    }
                }
            }
        },
        confirmButton={TextButton(onClick={show=false}){Text("完成")}}
    )
}
