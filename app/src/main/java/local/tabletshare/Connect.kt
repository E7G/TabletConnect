// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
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
        val shared = runCatching {
            if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain" &&
                !intent.hasExtra(Intent.EXTRA_STREAM) &&
                intent.clipData?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) != true) {
                intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            } else null
        }.getOrNull()
        if (shared != null) {
            if (local.tabletshare.lyra.ContinuityText.canShare(shared))
                startActivity(Intent(this, ShareTextActivity::class.java).putExtra(Intent.EXTRA_TEXT,shared).apply {
                    if(route!=null)putExtra(TransferActivity.TARGET,route.token())
                })
            else Toast.makeText(this,"请选择 1–2047 字节的普通文字",Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val clips = runCatching {
            val items = when (intent.action) {
                Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
                Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                else -> emptyList()
            }
            require(items.size in 1..256)
            val safe = items.distinct()
            for (uri in safe) {
                require(uri.scheme == "content" && !uri.authority.isNullOrBlank())
                require(packageManager.resolveContentProvider(uri.authority!!, 0)?.applicationInfo?.uid != applicationInfo.uid)
                require(checkUriPermission(uri, android.os.Process.myPid(), applicationInfo.uid,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED)
            }
            ClipData.newRawUri("分享文件", safe.first()).apply { safe.drop(1).forEach { addItem(ClipData.Item(it)) } }
        }.getOrNull()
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
    if (chooseSource) ReceiveSourceDialog(
        dismiss = { chooseSource = false; fromComputer = null },
        nearby = { chooseSource = false; fromComputer = null; onReceive() },
        initial = fromComputer
    )
    var selectedPeer by remember { mutableStateOf<LanDiscovery.Target?>(null) }
    selectedPeer?.let { peer ->
        val currentPeer = PeerLinks.states[peer.id]?.takeIf { it.active }?.target ?: peer
        LinkDialog(currentPeer, name, certificateReady, accountChecked,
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
    val dark = isSystemInDarkTheme()
    val colors = if (dark) listOf(Color(0xff182940),Color(0xff273151)) else listOf(Color(0xffe2f2ff),Color(0xffdce5ff))
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(30.dp)).background(Brush.linearGradient(colors)).padding(22.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val power=localPower()
                Text("本机 · $name"+(power?.let{"　"+it.label}?:""), fontSize = 14.sp,
                    color = deviceTextColor(MaterialTheme.colorScheme.primary))
                Spacer(Modifier.height(8.dp))
                Text(if (connected) "手机已连接" else if (online > 0) "已同步 $online 台设备" else if(waiting.isNotEmpty() && waiting.size==paused.size && devices.isEmpty()) "连接已暂停" else if(waiting.isNotEmpty() && !AutoLinks.enabled(context)) "已记住的设备" else if (waiting.isNotEmpty()) "等待设备上线" else if (devices.isEmpty()) "附近设备" else "发现 ${devices.size} 台设备", color = deviceTextColor(),
                    fontWeight = FontWeight.SemiBold, fontSize = 24.sp)
                Spacer(Modifier.height(4.dp))
                Text(if (connected) "妙享桌面" else if (online > 0) if (AutoLinks.enabled(context)) "自动重连已开启 · 点设备查看协同功能" else "正在保持连接 · 点设备可断开" else if(!AutoLinks.enabled(context)) "自动重连已关闭" else if(paused.isNotEmpty() && devices.isEmpty()) "点按恢复连接，无需重新配对" else if (peers.isEmpty()) status else "同一 WLAN · 发现不代表配对", color = deviceTextColor(),
                    maxLines = 2, fontSize = 14.sp)
            }
            Image(painterResource(R.drawable.devices_hero), null, Modifier.fillMaxWidth(0.32f).widthIn(max = 160.dp).height(110.dp))
        }
        if(FindPad.playing)FilledTonalButton(onClick={FindPad.stop()}){Text("停止本机响铃")}
        PcTextSync.current?.let { PcTextStatus(it) }
        val pending=PeerLinks.reminders.size
        if(pending>0) {
            FilledTonalButton(onClick={ chooseSource=true },modifier=Modifier.fillMaxWidth().padding(vertical=6.dp)){
                Text(if(pending==1)"有剪贴板文件待确认 · 查看" else pending.toString()+" 台设备有剪贴板文件待确认 · 查看")
            }
        }
        if(online>0 && QuickReceive.enabled(context)) {
            Text("同账号后台自动收件 · 亮屏解锁时保存到 Download", color=deviceTextColor(),
                fontSize=13.sp,modifier=Modifier.padding(top=10.dp))
        }
        QuickReceive.message?.let { title ->
            val cancel=QuickReceive.cancelAction
            val progress=QuickReceive.percent
            OutlinedCard(Modifier.fillMaxWidth().padding(top=8.dp)){
                Column(Modifier.padding(horizontal=16.dp,vertical=10.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
                        if(cancel!=null)TextButton(onClick={QuickReceive.stopIfCurrent(cancel)}){Text("取消收件")}
                        else if(QuickReceive.savedBatch){
                            val downloads=Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)
                            if(downloads.resolveActivity(context.packageManager)!=null)
                                TextButton(onClick={runCatching{context.startActivity(downloads)}.onFailure{
                                    Toast.makeText(context,"请在文件管理中打开 Download",Toast.LENGTH_SHORT).show()
                                }}){Text("查看下载")}
                        }
                    }
                    if(progress!=null){
                        if(progress<0)LinearProgressIndicator(Modifier.fillMaxWidth())
                        else LinearProgressIndicator(progress={progress/100f},modifier=Modifier.fillMaxWidth())
                    }
                    if(QuickReceive.detail.isNotEmpty())Text(QuickReceive.detail,
                        modifier=Modifier.padding(top=6.dp),style=MaterialTheme.typography.bodySmall,
                        color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        val relayAction=rememberPhoneRelayAction(devices,name,accountChecked,certificateReady,
            account=onAccount,permission={permission.launch(LAN)})
        DeviceCards(devices,waiting,relay=relayAction,open={selectedPeer=it},
            connect={ peer ->
                when {
                    !accountChecked -> selectedPeer=peer
                    !certificateReady -> onAccount()
                    context.needsLan() -> permission.launch(LAN)
                    else -> PeerLinks.open(context,peer,name)
                }
            },
            receive={fromComputer=it;chooseSource=true},send=onSend)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onPhone) { Text("妙享桌面") }
            TextButton(onClick = { if (context.needsLan()) permission.launch(LAN) else refresh++ }) {
                Text(if (context.needsLan()) "允许访问" else "重新查找")
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(Triple("发送文件", R.drawable.nav_share, onSend), Triple("接收文件", R.drawable.tablet_receive, { chooseSource = true })).forEach { (label, art, action) ->
            Surface(onClick = action, modifier = Modifier.weight(1f), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (art == R.drawable.nav_share) Icon(painterResource(art), null, Modifier.size(38.dp), tint = MaterialTheme.colorScheme.primary)
                    else Image(painterResource(art), null, Modifier.size(38.dp))
                    Text(label, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                    Text(if (art == R.drawable.nav_share) "选择照片或文件" else "已同步设备或附近设备", fontSize = 13.sp,
                        color = deviceTextColor(MaterialTheme.colorScheme.onSurfaceVariant))
                }
            }
        }
    }
}
