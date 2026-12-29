// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.LifecycleResumeEffect
import local.tabletshare.R
import local.tabletshare.lyra.LanDiscovery
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

fun mediaAvailable(context: Context): Boolean = nativeMediaAvailable(context) ||
    local.tabletshare.lyra.SurfaceAvc.supported()

fun nativeMediaAvailable(context: Context): Boolean {
    val name = if (android.os.Build.MANUFACTURER.equals("HUAWEI", true)) "mirror-jni-huawei" else "mirror-jni"
    return File(context.applicationInfo.nativeLibraryDir, "lib$name.so").isFile ||
        runCatching { java.util.zip.ZipFile(context.applicationInfo.sourceDir).use { it.getEntry("lib/arm64-v8a/lib$name.so") != null } }.getOrDefault(false)
}

// Sanitize the external share intent; do not forward components, flags or private paths.
class SendToDevice : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val directed=runCatching { intent.hasExtra(Intent.EXTRA_SHORTCUT_ID) }.getOrDefault(true)
        val route=if(directed) runCatching {
            PeerLinks.shareShortcut(intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID))
        }.getOrNull() else null
        if(directed && (route==null || getSystemService(KeyguardManager::class.java).isDeviceLocked)){
            Toast.makeText(this,"设备连接已变化，请解锁后重新选择接收方",Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val input = runCatching {
            ShareInput.read(intent, "$packageName.paste") { uri ->
                packageManager.resolveContentProvider(uri.authority!!, 0)?.applicationInfo?.uid != applicationInfo.uid &&
                    checkUriPermission(uri, android.os.Process.myPid(), applicationInfo.uid,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED
            }
        }.getOrNull()
        val shared = input?.text
        if (shared != null) {
            if (local.tabletshare.lyra.ContinuityText.canShare(shared))
                startActivity(Intent(this, ShareTextActivity::class.java).putExtra(Intent.EXTRA_TEXT,shared).apply {
                    if(route!=null)putExtra(TransferActivity.TARGET,route.token())
                })
            else Toast.makeText(this,"请选择 1–2047 字节的普通文字",Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val clips = input?.files
        if (clips == null) Toast.makeText(this, "请选择 1–256 个可读取的文件", Toast.LENGTH_LONG).show()
        else startActivity(Intent(this, TransferActivity::class.java).apply {
            if(route!=null)putExtra(TransferActivity.TARGET,route.token())
            clipData = clips
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
        finish()
    }
}

internal const val LAN = "android.permission.ACCESS_LOCAL_NETWORK"
internal fun Context.needsLan() = android.os.Build.VERSION.SDK_INT >= 37 &&
    checkSelfPermission(LAN) != PackageManager.PERMISSION_GRANTED

@Composable
fun DevicePanel(name: String, connected: Boolean, certificateReady: Boolean, accountChecked: Boolean, onAccount: () -> Unit, onPhone: () -> Unit, onSend: () -> Unit, onReceive: () -> Unit) {
    val context = LocalContext.current
    var chooseSource by remember { mutableStateOf(false) }
    var fromComputer by remember { mutableStateOf<PcReceiveChoice?>(null) }
    var fromReminder by remember { mutableStateOf(false) }
    var selectedPeer by remember { mutableStateOf<LanDiscovery.Target?>(null) }
    var startPage by remember { mutableStateOf(HubPage.HOME) }
    fun closePicker(){chooseSource=false;fromComputer=null;fromReminder=false}
    if (chooseSource) ReceiveSourceDialog(
        dismiss = { closePicker() },
        nearby = { closePicker(); onReceive() },
        mobile = { peer -> closePicker();startPage=HubPage.FILES;selectedPeer=peer },
        fromReminder = fromReminder,
        initial = fromComputer
    )
    selectedPeer?.let { peer ->
        val currentPeer = PeerLinks.states[peer.id]?.takeIf { it.active }?.target ?: peer
        LinkDialog(currentPeer, name, certificateReady, accountChecked, initial=if(currentPeer===peer)startPage else HubPage.HOME,
            account = { selectedPeer = null; onAccount() }, dismiss = { selectedPeer = null })
    }
    var refresh by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("正在查找附近设备…") }
    val peers = remember { mutableStateListOf<LanDiscovery.Target>() }
    val links = PeerLinks.states.values.toList()
    val savedPeers = AutoLinks.entries(context)
    // A suspended binding appears only as its saved alias, never as a fresh
    // discovery with an unverified name or a one-tap outbound route.
    val paused=savedPeers.filter { (id,v) -> AutoLinks.paused(context,id,v) }
    val devices = (links.filter { it.active }.map { it.target } + peers)
        .filterNot { it.id in paused }.distinctBy { it.id }
    val waiting = savedPeers.filterKeys { id -> devices.none { it.id == id } }
    val online = links.count { it.online }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }
    LifecycleResumeEffect(refresh) {
        val discovery = LanDiscovery(context)
        peers.clear()
        if (context.needsLan()) status = "需要本地网络权限"
        else discovery.watchOverview(object : LanDiscovery.Listener {
            override fun found(target: LanDiscovery.Target) {
                peers.removeAll { it.id == target.id }
                peers.add(target)
                PeerLinks.onVisible?.invoke(target)
            }
            override fun lost(target: LanDiscovery.Target) { peers.remove(target) }
            override fun status(text: String) { status = text }
        })
        onPauseOrDispose { discovery.stop() }
    }
    val colors=MaterialTheme.colorScheme
    val lan=context.needsLan()
    val auto=AutoLinks.enabled(context)
    val quick=QuickReceive.enabled(context)
    val power=localPower()
    val title=when{
        !accountChecked -> "正在准备互联…"
        !certificateReady -> "连接我的设备"
        connected -> "妙享桌面使用中"
        online>0 -> "已同步 $online 台设备"
        lan -> "允许访问局域网"
        devices.isNotEmpty() -> "发现 ${devices.size} 台设备"
        waiting.isNotEmpty() && waiting.size==paused.size -> "连接已暂停"
        waiting.isNotEmpty() -> if(auto)"等待设备上线" else "已记住的设备"
        else -> "查找附近设备"
    }
    val hint=when{
        !accountChecked -> "正在检查小米账号"
        !certificateReady -> "登录同一小米账号，连接手机、平板和电脑"
        lan -> "开启本地网络权限后才能查找设备"
        online>0 -> if(quick)"同账号自动收件已开启 · 在“接收文件”查看设备条件" else "自动收件已关闭"
        !auto -> "自动重连已关闭"
        devices.isNotEmpty() -> "选择设备，验证账号后使用协同功能"
        paused.isNotEmpty() && waiting.size==paused.size -> "点按恢复连接，无需重新配对"
        else -> status
    }
    val dark=isSystemInDarkTheme()
    val backdrop=if(dark)listOf(Color(0xff192c46),Color(0xff262545)) else listOf(Color(0xffe0f3ff),Color(0xffe1e6ff))
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(Brush.linearGradient(backdrop))
        .padding(horizontal=20.dp,vertical=18.dp),verticalAlignment=Alignment.CenterVertically){
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)){
            Text("本机 · "+name+(power?.let{"   "+it.label}?:""),color=colors.primary,fontSize=13.sp)
            Text(title,fontSize=23.sp,lineHeight=29.sp,fontWeight=FontWeight.SemiBold,color=colors.onSurface)
            Text(hint,fontSize=14.sp,lineHeight=20.sp,color=colors.onSurfaceVariant)
            if(accountChecked&&(!certificateReady||lan)){
                Button(onClick={if(!certificateReady)onAccount() else permission.launch(LAN)}){
                    Text(if(!certificateReady)"小米账号" else "允许访问")
                }
            }
        }
        Image(painterResource(R.drawable.devices_hero),null,Modifier.fillMaxWidth(.28f).heightIn(max=96.dp))
    }
    Surface(color=colors.surfaceContainerLow,shape=RoundedCornerShape(23.dp)){
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)){
            listOf(Triple("发送文件",R.drawable.nav_share,onSend),
                Triple("接收文件",R.drawable.tablet_receive,{chooseSource=true}),
                Triple("妙享桌面",R.drawable.phone_app_desktop,onPhone)).forEachIndexed{index,(label,art,action)->
                if(index>0)VerticalDivider(Modifier.padding(vertical=20.dp),color=colors.outlineVariant.copy(.42f))
                Column(Modifier.weight(1f).fillMaxHeight().clickable(onClick=action).padding(vertical=14.dp),
                    verticalArrangement=Arrangement.spacedBy(6.dp),horizontalAlignment=Alignment.CenterHorizontally){
                    if(index==0)Icon(painterResource(art),null,Modifier.size(30.dp),tint=colors.primary)
                    else Image(painterResource(art),null,Modifier.size(30.dp))
                    Text(label,fontSize=15.sp,fontWeight=FontWeight.Medium)
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text(if(savedPeers.isEmpty()&&online==0)"附近设备" else "我的设备",Modifier.weight(1f),fontWeight=FontWeight.SemiBold,fontSize=19.sp)
            TextButton(onClick={if(context.needsLan())permission.launch(LAN) else refresh++}){
                Icon(androidx.compose.material.icons.Icons.Rounded.Refresh,null,Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(if(lan)"允许访问" else "重新查找")
            }
        }
        if(devices.isEmpty()&&waiting.isEmpty()&&certificateReady&&!lan){
            Surface(Modifier.fillMaxWidth(),color=colors.surfaceContainerLow,shape=RoundedCornerShape(20.dp)){
                Text("请将设备连接到同一 WLAN，解锁并开启小米互联。",color=colors.onSurfaceVariant,modifier=Modifier.padding(18.dp))
            }
        }
        if(FindPad.playing)FilledTonalButton(onClick={FindPad.stop()}){Text("停止本机响铃")}
        PcTextSync.current?.let { PcTextStatus(it) }
        val pending=PeerLinks.reminders.size
        if(pending>0) {
            FilledTonalButton(onClick={ fromReminder=true;chooseSource=true },modifier=Modifier.fillMaxWidth().padding(vertical=6.dp)){
                Text(if(pending==1)"有剪贴板文件待确认 · 查看" else pending.toString()+" 台设备有剪贴板文件待确认 · 查看")
            }
        }
        BackgroundSendCard()
        AutoReceiveCard()
        RecentDeliveries()
        val relayAction=rememberPhoneRelayAction(devices,name,accountChecked,certificateReady,
            account=onAccount,permission={permission.launch(LAN)})
        DeviceCards(devices,waiting,relay=relayAction,open={peer,page->startPage=page;selectedPeer=peer},
            connect={ peer ->
                when {
                    !accountChecked -> {startPage=HubPage.HOME;selectedPeer=peer}
                    !certificateReady -> onAccount()
                    context.needsLan() -> permission.launch(LAN)
                    else -> PeerLinks.open(context,peer,name)
                }
            },
            receive={fromComputer=it;chooseSource=true})
    }
}

/** The automatic job is service-owned. Opening or closing a sheet only observes it. */
@Composable internal fun AutoReceiveCard(inDialog:Boolean=false){
    val context=LocalContext.current
    QuickReceive.message?.let { title ->
        val cancel=QuickReceive.cancelAction
        val progress=QuickReceive.percent
        OutlinedCard(Modifier.fillMaxWidth().padding(top=8.dp)){
            Column(Modifier.padding(horizontal=16.dp,vertical=10.dp)){
                if(inDialog)Text("小米互传 · 自动收件",color=MaterialTheme.colorScheme.primary,
                    style=MaterialTheme.typography.labelLarge,modifier=Modifier.padding(bottom=4.dp))
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
                    if(cancel!=null)TextButton(onClick={QuickReceive.stopIfCurrent(cancel)}){Text("取消收件")}
                    else if(!inDialog && QuickReceive.savedBatch){
                        val downloads=Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)
                        if(downloads.resolveActivity(context.packageManager)!=null)
                            TextButton(onClick={runCatching{context.startActivity(downloads)}.onFailure{
                                Toast.makeText(context,"请在文件管理中打开 Download",Toast.LENGTH_SHORT).show()
                            }}){Text("查看下载")}
                    }
                }
                if(QuickReceive.preparing)LinearProgressIndicator(Modifier.fillMaxWidth())
                else if(progress!=null){
                    if(progress<0)LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LinearProgressIndicator(progress={progress/100f},modifier=Modifier.fillMaxWidth())
                }
                if(QuickReceive.detail.isNotEmpty())Text(QuickReceive.detail,
                    modifier=Modifier.padding(top=6.dp),style=MaterialTheme.typography.bodySmall,
                    color=MaterialTheme.colorScheme.onSurfaceVariant)
                if(QuickReceive.savedBatch)TransferProofs(QuickReceive.proofs,received=true,previous=QuickReceive.previousReceipt)
            }
        }
    }
}

// The launcher can open MainActivity above a sender that is still alive.
// Show its status without routing the user through another send confirmation.
@Composable private fun BackgroundSendCard(){
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var state by remember { mutableStateOf<OutgoingNotice.Summary?>(null) }
    LifecycleResumeEffect(OutgoingNotice.revision){
        val job=scope.launch {
            do {
                val next=OutgoingNotice.summary(context)
                state=next
                if(next==null)break
                delay(500)
            } while(true)
        }
        onPauseOrDispose { job.cancel();state=null }
    }
    val item=state ?: return
    val frame=item.frame
    Surface(Modifier.fillMaxWidth().padding(bottom=10.dp),shape=RoundedCornerShape(20.dp),
        color=MaterialTheme.colorScheme.surfaceContainerHigh){
        Column(Modifier.padding(horizontal=16.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(frame.title,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                val id=item.details
                if(!frame.active)TextButton(onClick={OutgoingNotice.dismiss(item.key)}){Text("知道了")}
                else if(id!=null)TextButton(onClick={
                    if(OutgoingNotice.summary(context)?.details==id && OutgoingNotice.open(context,id)!=null){
                        context.startActivity(Intent(context,OutgoingProgressActivity::class.java)
                            .setIdentifier(id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
                    }
                }){Text("查看进度")}
            }
            Text(frame.body,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(frame.active){
                if(frame.percent<0)LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress={frame.percent/100f},modifier=Modifier.fillMaxWidth())
            }
        }
    }
}
