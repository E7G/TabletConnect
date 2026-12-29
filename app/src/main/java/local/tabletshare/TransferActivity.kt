// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.Manifest
import android.app.Activity
import android.bluetooth.*
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import local.tabletshare.lyra.*
import local.tabletshare.ui.*
import org.json.JSONObject
import androidx.compose.material3.Text
import java.io.*
import java.util.Locale
import java.util.concurrent.*

class TransferActivity : ComponentActivity(), NearbyRadio.Listener {
    private val io = Executors.newCachedThreadPool()
    companion object {
        internal const val TARGET="verified_pc_session"
        fun forPeer(context:Context,peer:LanDiscovery.Target) {
            val session=PeerLinks.shareRoute(peer)
            if(session==null) {
                Toast.makeText(context,"设备连接已变化，请重新选择",Toast.LENGTH_SHORT).show()
                return
            }
            context.startActivity(Intent(context,TransferActivity::class.java)
                .putExtra("mode","send").putExtra(TARGET,session.token()))
        }
    }
    // Even an expired or malformed selection stays in directed mode. Never
    // turn a targeted transfer into a generic LAN/device search on recreation.
    private val directed by lazy { intent.hasExtra(TARGET) }
    private fun selectedPeer()=PeerLinks.selectedSendPeer(intent.getStringExtra(TARGET))
    private class Review(val target:LanDiscovery.Target,val ticket:PcSendRoute?,val files:List<Uri>)
    private var review by mutableStateOf<Review?>(null)
    private var proofs by mutableStateOf<List<TransferProof>>(emptyList())
    private val chosen = mutableListOf<Uri>()
    private val devices = mutableStateListOf<LanDiscovery.Target>()
    private lateinit var radio: NearbyRadio
    private lateinit var link: DirectLink
    private lateinit var discovery: LanDiscovery
    private var sender: LyraSender? = null
    private var sendNotice:OutgoingNotice?=null
    private var worker: Future<*>? = null
    @Volatile private var generation = 0
    @Volatile private var destroyed = false
    @Volatile private var busy = false
    private var receive = false
    private val presenceOwner = Any()
    @Volatile private var incomingPC: ExpressInbox? = null
    private var pcGate:ExpressInbox.Gate?=null
    private var pcVisit:ExpressInbox.ScreenWindow.Visit?=null
    private fun armPC():Boolean{
        val rearm=pcGate!=null&&PeerLinks.inbox===pcGate
        val armed=QuickReceive.tryManual(rearm){
            pcVisit?.stop()
            val visit=QuickReceive.visit()
            pcVisit=visit
            pcGate=newPcGate(visit)
            PeerLinks.inbox=pcGate
            PeerLinks.receiveMode(presenceOwner,true)
        }
        if(!armed){
            waiting=false
            radio.stop()
            fail("其他传输正在进行","未切换到附近接收，请在当前传输结束后再试。")
        }
        return armed
    }
    private fun newPcGate(visit:ExpressInbox.ScreenWindow.Visit):ExpressInbox.Gate=object: ExpressInbox.Gate {
        override fun active()= visit.live() && !destroyed && PeerLinks.inbox===this && PeerLinks.receiving &&
            transferUnlocked() && visit.live()
        override fun storage(transfer:ExpressInbox):PendingBatch.Store<Uri>{
            val task=generation
            return ReceivedDownloads.pending(this@TransferActivity){
                if(incomingPC!==transfer || !active() || generation!=task)throw IOException("电脑接收已停止")
            }
        }
        override fun approve(transfer:ExpressInbox,peer:String,items:List<ExpressInbox.Entry>,total:Long):Boolean {
            val done=CountDownLatch(1)
            var yes=false
            val task=generation
            post(task){
                if(!active() || busy || !waiting || incomingPC!=null) done.countDown()
                else {
                    incomingPC=transfer
                    waiting=false;busy=true;working=false;receivingReady=false
                    radio.stop()
                    stage("电脑发来文件","请核对设备与文件后选择接收或拒绝")
                    val invite=PcFileInvite(peer,items,total){ ok ->
                        if(incomingPC===transfer && done.count>0 && generation==task){
                            yes=ok&&active()
                            pcOffer=null
                            if(yes){working=true;stage("正在接收电脑文件…","通过已验证的小米互传连接")}
                            done.countDown()
                        }
                    }
                    // pcGate is only reached via the authenticated MiExpress child.
                    if(QuickReceive.enabled(this@TransferActivity)) invite.decide(true) else pcOffer=invite
                }
            }
            return try{done.await(30,TimeUnit.SECONDS)&&yes&&active()&&incomingPC===transfer&&task==generation}
                catch(_:InterruptedException){false}
        }
        override fun progress(transfer:ExpressInbox,n:Long,count:Long){
            if(incomingPC===transfer) this@TransferActivity.progress(generation,n,count)
        }
        override fun saving(transfer:ExpressInbox){
            if(incomingPC!==transfer||!active())throw IOException("电脑接收已停止")
            post(generation){stage("正在校验文件…","正在回读 Download 中新写入的文件。")}
        }
        override fun verifying(transfer:ExpressInbox,n:Long,count:Long){
            val now=SystemClock.elapsedRealtime()
            if(now-lastProgress<350)return
            lastProgress=now
            post(generation){
                if(incomingPC===transfer&&busy&&!terminal){
                    bytes=n;total=count;detail="已回读 ${size(n)} / ${size(count)}"
                }
            }
        }
        override fun published(transfer:ExpressInbox,result:List<TransferProof>){
            post(generation){if(incomingPC===transfer)proofs=result}
        }
        override fun status(message:String){
            post{if(active()&&waiting&&!busy)detail=message}
        }
        override fun finished(transfer:ExpressInbox,message:String,saved:Boolean){
            post{
                if(incomingPC===transfer){
                    incomingPC=null
                    cleanup()
                    if(saved)complete("接收完成",message)
                    else if(message=="已拒绝接收")complete(message,"未保存文件。")
                    else fail("接收未完成",message)
                }
            }
        }
    }
    private fun stopPC(){
        pcVisit?.stop();pcVisit=null
        if(PeerLinks.inbox===pcGate)PeerLinks.inbox=null
        pcGate=null
        pcOffer?.decide?.invoke(false);pcOffer=null
        val old=incomingPC;incomingPC=null;old?.close()
    }
    private var waiting = false
    private var scanning by mutableStateOf(false)
    private var terminal by mutableStateOf(false)
    private var nearbyRequested by mutableStateOf(false)
    private var nearbyFailed by mutableStateOf(false)
    private var picking = false
    private var permissionPending = false
    private var headline by mutableStateOf("")
    private var detail by mutableStateOf("")
    private var selectedCount by mutableIntStateOf(0)
    private var working by mutableStateOf(false)
    private var receivingReady by mutableStateOf(false)
    private var retryVisible by mutableStateOf(false)
    private var stopDialog by mutableStateOf(false)
    private var changeDialog by mutableStateOf(false)
    private var pcOffer by mutableStateOf<PcFileInvite?>(null)
    private var offer by mutableStateOf<FileTransfer.Offer?>(null)
    private var bytes by mutableLongStateOf(0)
    private var total by mutableLongStateOf(0)
    private var lastProgress = 0L
    private var answer: ((Boolean) -> Unit)? = null

    private val network = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        permissionPending = false
        if (!allowed) fail("本地网络权限未开启", "允许本地网络访问后重试")
        else if (receive) startReceiving() else search(nearbyRequested)
    }
    private fun ensureNetwork(): Boolean {
        if (permissionPending) return false
        if (!needsLan()) return true
        permissionPending = true
        network.launch(LAN)
        return false
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        permissionPending = false
        if (result.isNotEmpty() && result.values.all { it }) startReceiving() else fail("接收需要附近设备权限", "请在系统设置中允许附近设备后重试。")
    }
    private val enableBluetooth = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        picking = false
        if (result.resultCode == RESULT_OK) startReceiving() else fail("蓝牙尚未开启", "开启蓝牙后可以接收文件。")
    }
    private val filePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        picking = false
        if (result.resultCode == RESULT_OK) result.data?.let { data ->
            val picked = linkedSetOf<Uri>()
            data.clipData?.let { clip ->
                if(clip.itemCount>256 || (0 until clip.itemCount).any { clip.getItemAt(it).uri==null }){
                    toast("请选择不超过 256 个可读取的文件")
                    return@registerForActivityResult
                }
                repeat(clip.itemCount) { picked.add(clip.getItemAt(it).uri) }
            } ?: data.data?.let(picked::add)
            if (picked.isNotEmpty()) {
                if (picked.size > 256 || picked.any { it.scheme!=ContentResolver.SCHEME_CONTENT }) {
                    toast("请选择不超过 256 个可读取的文件")
                    return@let
                }
                chosen.clear(); chosen.addAll(picked); selectedCount = chosen.size
                search()
                // One explicit send decision for a targeted pick. Never present
                // a new review from onResume or fall back to another session.
                if (directed && !receive) selectedPeer()?.let(::reviewPeer)
            }
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        receive = intent.getStringExtra("mode") == "receive"
        radio = NearbyRadio(this, this); link = DirectLink(this); discovery = LanDiscovery(this)
        savedInstanceState?.getStringArrayList("selection")?.forEach { chosen.add(Uri.parse(it)) }
        if (!receive && savedInstanceState == null && (!directed || selectedPeer()!=null)) {
            intent.clipData?.let { items ->
                if(items.itemCount>256 || (0 until items.itemCount).any {
                    items.getItemAt(it).uri?.scheme!=ContentResolver.SCHEME_CONTENT
                }) {
                    toast("文件清单不完整或超过 256 项，请重新选择")
                    finish()
                    return
                }
                chosen.addAll((0 until items.itemCount).mapNotNull { items.getItemAt(it).uri }.distinct())
            }
        }
        selectedCount = chosen.size
        headline = if (receive) "正在开启接收…" else "选择要发送的文件"
        detail = if (receive) "请保持蓝牙和 Wi-Fi 开启。" else "可一次选择多个照片、视频或文件。"
        // A system direct-share choice only opens review. Never send automatically,
        // perform discovery or preselect a new link if the chosen session expires.
        if(directed && !receive && chosen.isNotEmpty() && savedInstanceState==null)
            selectedPeer()?.let(::reviewPeer)
        setContent { InterconnectivityTheme { Screen() } }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (busy) stopDialog = true else if(directed) returnToCenter() else finish() }
        })
    }
    private fun returnToCenter() {
        if (busy || isFinishing) return
        // The tile can move MainActivity above this task and Back can then
        // remove it. finish() alone would return to an unrelated launcher.
        startActivity(centerLaunch(this))
        finish()
    }
    private fun post(task: Int = generation, action: () -> Unit) { runOnUiThread { if (!destroyed && task == generation) action() } }
    private fun toast(message: String) { runOnUiThread { if (!destroyed) Toast.makeText(this, message, Toast.LENGTH_SHORT).show() } }
    private fun stage(title: String, summary: String) { headline = title; detail = summary }
    private fun fail(title: String, summary: String) { stopPC();PeerLinks.receiveMode(presenceOwner,false); terminal = true; receivingReady = false; working = false; retryVisible = true; stage(title, summary) }
    private fun complete(title: String, summary: String) { terminal = true; receivingReady = false; working = false; retryVisible = true; stage(title, summary) }
    private fun startReceiving() {
        if (destroyed || busy || waiting || permissionPending || picking) return
        if(QuickReceive.manualBlocked()){
            fail("其他传输正在进行","请在当前传输结束后再开启附近接收。")
            return
        }
        proofs=emptyList()
        terminal = false; retryVisible = false
        if (!ensureNetwork()) return
        val missing = arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) { permissionPending = true; permissions.launch(missing.toTypedArray()); return }
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null) { fail("此设备无法使用蓝牙", "请检查设备是否支持蓝牙互传。"); return }
        if (!adapter.isEnabled) { picking = true; enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)); return }
        waiting = true; working = true; stage("正在开启接收…", "请稍候。")
        radio.startReceive()
    }
    private fun chooseFiles(gallery: Boolean) {
        if (busy) return
        picking = true
        runCatching {
            val intent = if (gallery) galleryIntent() else Intent(Intent.ACTION_OPEN_DOCUMENT)
                .setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            filePicker.launch(intent)
        }.onFailure {
            picking = false
            toast(if (gallery) "未找到可用的图库，请从文件 App 选择照片或视频。" else "未找到可用的文件选择器。")
        }
    }
    private fun galleryIntent(): Intent {
        // Avoid AndroidX's document-picker fallback on devices without Photo Picker.
        if (ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(this)) {
            return ActivityResultContracts.PickMultipleVisualMedia().createIntent(
                this, PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
        }
        // Resolve actual galleries with a concrete media type first. A wildcard PICK
        // does not resolve on some OEMs, but their explicit gallery accepts both types.
        val galleries = listOf("image/*", "video/*").flatMap { type ->
            packageManager.queryIntentActivities(Intent(Intent.ACTION_PICK).setType(type), PackageManager.MATCH_DEFAULT_ONLY)
        }.distinctBy { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
        val intents = galleries.map { match ->
            Intent(Intent.ACTION_PICK).setComponent(ComponentName(match.activityInfo.packageName, match.activityInfo.name))
                .setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (intents.isEmpty()) throw ActivityNotFoundException("No gallery picker")
        return if (intents.size == 1) intents.single() else Intent.createChooser(intents.first(), "选择图库")
            .putExtra(Intent.EXTRA_INITIAL_INTENTS, intents.drop(1).toTypedArray())
    }
    private fun search(explicit:Boolean=false) {
        if (destroyed || busy || chosen.isEmpty()) return
        sendNotice?.hide()
        sendNotice=null
        proofs=emptyList()
        discovery.stop()
        devices.clear()
        terminal=false; retryVisible=false; working=false; scanning=false
        nearbyRequested=false; nearbyFailed=false
        if (directed) return
        val connected=PeerLinks.states.values.any { it.online && PeerLinks.shareRoute(it.target)!=null }
        if (!SendPicker.discover(directed,chosen.isNotEmpty(),connected,explicit)) return
        nearbyRequested=true
        if(!ensureNetwork())return
        scanning=true
        discovery.start(object : LanDiscovery.Listener {
            override fun found(target: LanDiscovery.Target) {
                if (destroyed || busy || devices.any { it.id == target.id }) return
                devices.add(target)
            }
            override fun lost(target: LanDiscovery.Target) {
                if (destroyed || busy) return
                devices.remove(target)
            }
            override fun status(text: String) {
                if (destroyed || busy) return
                if (text.contains("未找到") || text.contains("失败") || text.contains("搜索结束")) {
                    scanning=false
                    nearbyFailed=text.contains("失败")
                }
            }
            override fun interrupted() {
                if (destroyed || busy) return
                scanning=false; nearbyFailed=true; devices.clear()
            }
        })
    }
    private fun currentChoice(target:LanDiscovery.Target,ticket:PcSendRoute?):Boolean {
        val nearby=ticket==null && devices.any { it===target } &&
            SendPicker.nearby(target.type,directed,target.id in AutoLinks.entries(this),PeerLinks.states[target.id]?.online==true)
        return SendPicker.valid(ticket,PeerLinks.shareRoute(target),directed,
            directed && selectedPeer()===target,nearby)
    }
    private fun selectRecipient(target:LanDiscovery.Target,ticket:PcSendRoute?) {
        if(busy || picking || terminal || isFinishing || review!=null) return
        if(!currentChoice(target,ticket)){
            toast("设备连接已变化，请重新选择")
            return
        }
        if(chosen.isEmpty()){
            if(ticket==null || directed)return
            startActivity(Intent(this,TransferActivity::class.java)
                .putExtra("mode","send").putExtra(TARGET,ticket.token()))
            finish()
        }else review=Review(target,ticket,chosen.toList())
    }
    private fun reviewPeer(target:LanDiscovery.Target) {
        if(busy || chosen.isEmpty() || directed && selectedPeer()!==target)return
        val ticket=PeerLinks.shareRoute(target) ?: return
        review=Review(target,ticket,chosen.toList())
    }
    @Composable private fun ReviewDialog(item:Review){
        var sources by remember(item){mutableStateOf<List<FileTransfer.Source>?>(null)}
        var error by remember(item){mutableStateOf<String?>(null)}
        var renamed by remember(item){mutableStateOf(false)}
        val target=item.target
        val phone=item.ticket==null && target.type==1
        val online=currentChoice(target,item.ticket)
        LaunchedEffect(item,online) {
            sources=null;error=null;renamed=false
            if(!online)return@LaunchedEffect
            val loaded=withContext(Dispatchers.IO){runCatching {loadSources(item.files)}.getOrNull()}
            if(loaded==null || loaded.isEmpty() || loaded.any{it.size<0 || it.size>16L*1024*1024*1024} ||
                loaded.sumOf{it.size}>16L*1024*1024*1024)error="无法核对文件大小或总量超过 16 GB，请重新选择。"
            else if (item.ticket!=null) {
                try {
                    val prepared=withContext(Dispatchers.Default){PcFileBatch.prepare(loaded)}
                    renamed=prepared.indices.any { prepared[it].name!=loaded[it].name }
                    sources=prepared
                }catch(e:IOException){ error=e.message?.replace("电脑",target.kind)?:"无法准备文件清单" }
            } else sources=loaded
        }
        AlertDialog(onDismissRequest={review=null},title={Text("发送给 "+target.name+"？")},
            text={
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement=Arrangement.spacedBy(8.dp)){
                    val files=sources
                    when{
                        !online -> Text("设备已离开或原连接已结束，请重新选择接收方。")
                        error!=null -> Text(error.orEmpty())
                        files==null -> Text("正在读取文件信息…")
                        else -> {
                            if(phone)Text("附近手机通过局域网发现，未核验同账号身份。请确认接收方。")
                            else Text("已同步 · "+target.kind)
                            Text("小米互传 · "+files.size+" 个文件 · "+size(files.sumOf { it.size }))
                            if(renamed)Text("同名文件已加编号。下方是发给对方的文件名，原文件不变。")
                            files.forEach { file ->
                                Text("\u2068"+file.name+"\u2069 · "+size(file.size))
                            }
                        }
                    }
                }
            },
            confirmButton={TextButton(enabled=online && error==null && sources!=null,onClick={
                val files=sources
                if(files!=null && review===item && chosen==item.files){
                    review=null
                    send(target,item.ticket,files)
                }
            }){Text("确认发送")}},
            dismissButton={TextButton(onClick={review=null}){Text("取消")}})
    }
    private fun send(target: LanDiscovery.Target,ticket:PcSendRoute?,approved:List<FileTransfer.Source>) {
        if (busy || chosen.isEmpty() || directed && selectedPeer()!==target) return
        val trusted=ticket!=null
        val parent=TextSync.channels[target.id]
        if(!transferUnlocked() ||
            (trusted && parent==null) || !currentChoice(target,ticket)){
            toast("原连接已结束或设备已锁定，请重新确认")
            return
        }
        val binding=if(trusted) PeerLinks.pinned(target) ?: return else null
        discovery.stop(); scanning = false; busy = true; terminal = false; working = true; retryVisible = false; bytes = 0; total = 0
        val task = ++generation
        val selection = chosen.toList()
        stage("正在发送给 ${target.name}", "正在准备文件…")
        val meter=TransferMeter.Sending(selection.size,approved.sumOf{it.size},SystemClock.elapsedRealtime())
        sendNotice?.hide()
        sendNotice=if(trusted)OutgoingNotice(this,target.kind,selection.size,meter) else null
        val active = AndroidSender.create(this) { message ->
            if (message.contains("文件邀请")) post(task) { meter.invited();detail=meter.status() }
        }
        if(ticket!=null && parent!=null)active.requireSession {
            ticket.live() && TextSync.channels[target.id]===parent && parent.lanEndpoint()!=null
        }
        sender = active
        active.progress { n, count ->
            val now=SystemClock.elapsedRealtime()
            post(task){
                if(busy&&!terminal){
                    bytes=n;total=count
                    meter.update(n,now).takeIf{it.isNotEmpty()}?.let{detail=it}
                }
            }
        }
        active.onStreamConfirmed { index ->
            post(task){
                if(busy&&!terminal)meter.streamConfirmed(index).takeIf{it.isNotEmpty()}?.let{detail=it}
            }
        }
        worker = io.submit {
            val sources = approved
            try {
                if(target.type==1 && binding!=null)android.util.Log.i("TabletInbox","PHONE_SEND_BEGIN")
                if(binding!=null) active.sendVerified(target,sources,computerIdentity(this,target,binding))
                else active.send(target, sources)
                val sent=active.proofs()
                if(target.type==1 && binding!=null)android.util.Log.i("TabletInbox","PHONE_SEND_ACK")
                post(task) { cleanup(); proofs=sent; complete("发送完成", "${selection.size} 个文件已发送给 ${target.name}") } }
            catch (_: Exception) {
                if(target.type==1 && binding!=null)android.util.Log.i("TabletInbox","PHONE_SEND_STOPPED")
                post(task) {
                    cleanup()
                    when(active.delivery()){
                        LyraSender.Delivery.CONFIRMED -> {
                            proofs=active.proofs()
                            complete("发送完成","对方已确认接收全部文件。")
                        }
                        LyraSender.Delivery.DECLINED -> fail("对方未接受邀请","未发送文件内容。")
                        LyraSender.Delivery.AWAITING_RECEIPT -> deliveryUncertain()
                        LyraSender.Delivery.SENDING -> fail("发送未完成", if(trusted) "中断于："+active.computerStep().replace("电脑",target.kind)+"，未收到完整回执。" else "请检查手机是否允许接收，再重试。")
                    }
                }
            }
            finally { active.close() }
        }
    }
    private fun loadSources(selection: List<Uri>): List<FileTransfer.Source> = selection.map { uri ->
        var name = "file"; var size = -1L
        val mime = contentResolver.getType(uri)
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor -> if (cursor.moveToFirst()) { name = cursor.getString(0) ?: "file"; size = if (cursor.isNull(1)) -1 else cursor.getLong(1) } }
        if (size < 0) contentResolver.openAssetFileDescriptor(uri, "r")?.use { size = if (it.length >= 0) it.length else it.parcelFileDescriptor.statSize }
        FileTransfer.Source(name, mime, size) { contentResolver.openInputStream(uri) ?: throw IOException("无法读取文件") }
    }
    override fun incoming(data: JSONObject) {
        if (destroyed || busy || !receive || !waiting) return
        stopPC()
        PeerLinks.receiveMode(presenceOwner,false)
        busy = true; waiting = false; receivingReady = false; terminal = false; radio.stop(); working = true; retryVisible = false
        val task = ++generation
        stage("正在连接手机…", "连接后会显示文件接收邀请。")
        link.join(data, { group ->
            if (task != generation || destroyed) return@join
            worker = io.submit {
                var staging: File? = null
                try {
                    // Legacy hand-offs need a private staging directory. The ROM
                    // may reject provisioning Android/data even with free space.
                    val root = File(cacheDir, "Incoming").apply { if (!isDirectory && !mkdirs()) throw IOException("无法创建接收目录") }
                    val dest = java.nio.file.Files.createTempDirectory(root.toPath(), "transfer-").toFile()
                    staging = dest
                    val saved = FileTransfer.receive(group.local, group.owner, data.getInt("port"), null, data.optString("id", ""), null, true, dest, { invite ->
                        // Budget for both the staged copy and the pending download.
                        val free=minOf(root.usableSpace,ReceivedDownloads.primaryAvailable(this))
                        if(free<16777216L || invite.size<0 || invite.size>(free-16777216L)/2)
                            throw IOException("接收存储空间不足或不可用")
                        confirm(task, invite)
                    }, { n, count -> progress(task, n, count) }, true, { files ->
                        post(task) { stage("正在保存文件…", "正在保存到 Download 文件夹。") }
                        val rows=ReceivedDownloads.publishChecked(this,files) {
                            if(destroyed || generation!=task)throw IOException("接收已停止")
                        }
                        post(task){proofs=rows.map { it.proof }}
                    })
                    post(task) { cleanup(); complete("已接收 ${saved.size} 个文件", "已保存到 Download 文件夹。") }
                } catch (_: FileTransfer.FilesSavedButUnconfirmedException) { post(task) { cleanup(); complete("文件已保存到 Download", "手机尚未确认完成，请勿重复接收。") } }
                catch (_: PendingBatch.PublicationUnknown) { post(task) { cleanup(); fail("保存结果待确认", "请先查看 Download，避免重复接收。") } }
                catch (_: ReceivedDownloads.SaveException) { post(task) { cleanup(); fail("文件保存或校验失败", "请检查设备剩余空间，再重新接收。") } }
                catch (_: FileTransfer.RejectedException) { post(task) { cleanup(); complete("已拒绝接收", "没有向这台平板传输文件。") } }
                catch (_: Exception) { post(task) { cleanup(); fail("接收未完成", "请在手机上重新发送。") } }
                finally { staging?.deleteRecursively() } // Only this task's generated staging directory.
            }
        }, { post(task) { cleanup(); fail("连接未成功", "请在手机上重新选择这台平板。") } })
    }
    private fun confirm(task: Int, invite: FileTransfer.Offer): Boolean {
        val latch = CountDownLatch(1); var accepted = false
        post(task) { offer = invite; answer = { yes -> accepted = yes; offer = null; answer = null; latch.countDown() } }
        val completed = try { latch.await(20, TimeUnit.SECONDS) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); false }
        post(task) { if (offer === invite) { offer = null; answer = null } }
        return completed && accepted && task == generation && !destroyed
    }
    private fun progress(task: Int, n: Long, count: Long) {
        val now = SystemClock.elapsedRealtime(); if (now-lastProgress < 250 && n != count) return; lastProgress = now
        post(task) { if (busy && !terminal) { bytes = n; total = count; detail = "${size(n)} / ${size(count)}"; if (receive) headline = "正在接收文件" } }
    }
    override fun status(message: String) {
        if (destroyed || terminal) return
        if (!busy && receive && waiting && message.startsWith("等待接收：")) {
            if(!receivingReady&&!armPC())return
            waiting = true; receivingReady = true; working = false; stage("等待接收…", "请保持此页打开，在对端的小米互传中选择这台平板。") }
        else if (!busy && receive && listOf("disabled", "unavailable", "denied", "failed").any(message::contains)) { waiting = false; fail("接收暂时不可用", "请确认蓝牙和 Wi-Fi已开启，再重试。") }
    }
    override fun peer(device: BluetoothDevice, name: String, five: Boolean) = Unit
    private fun deliveryUncertain() = fail("接收结果待确认","对方已确认全部文件流，但未收到最终回执。请先在对方设备查看文件，避免重复发送。")
    private fun stopTransfer(){
        if(!busy)return
        val sending=sender
        if(sending?.delivery()==LyraSender.Delivery.CONFIRMED)return
        cleanup(cancelled=true)
        when(sending?.delivery()){
            LyraSender.Delivery.AWAITING_RECEIPT -> deliveryUncertain()
            LyraSender.Delivery.CONFIRMED -> {
                proofs=sending.proofs()
                complete("发送完成","对方已确认接收全部文件。")
            }
            else -> fail("传输已停止", "可以重新选择文件或接收。")
        }
    }
    private fun cleanup(cancelled:Boolean=false) {
        stopDialog=false
        stopPC()
        PeerLinks.receiveMode(presenceOwner,false)
        generation++
        sender?.let { active ->
            active.close()
            sendNotice?.finish(active.delivery(),cancelled)
        }
        sender = null; discovery.stop(); radio.stop(); link.close()
        if (!destroyed) link = DirectLink(this)
        worker?.cancel(true); worker = null; answer?.invoke(false); offer = null; answer = null
        busy = false; waiting = false; scanning = false; receivingReady = false; working = false
    }
    override fun onStart(){
        super.onStart()
        sendNotice?.hide()
    }
    override fun onResume() {
        super.onResume()
        if(!::radio.isInitialized || busy || terminal || picking)return
        if(receive && waiting && receivingReady && pcVisit?.live()==false && PeerLinks.inbox===pcGate)
            armPC()
        else if(receive && !waiting && !permissionPending)startReceiving()
        else if(!receive && chosen.isNotEmpty() && !scanning && !permissionPending)search(nearbyRequested)
    }
    override fun onStop() { super.onStop()
        review=null
        val active=sender
        if(active!=null && busy && !terminal && !isFinishing && !isChangingConfigurations){
            val task=generation
            sendNotice?.background {
                if(!destroyed && generation==task && sender===active)stopTransfer()
            }
        }
        if(incomingPC!=null){cleanup();fail("已停止电脑收件","请在前台接收并确认文件。")}else stopPC()
        PeerLinks.receiveMode(presenceOwner,false); receivingReady = false; if (!busy && !picking && !permissionPending) { if (waiting) { radio.stop(); waiting = false }; if (scanning) { discovery.stop(); scanning = false; working = false } } }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putStringArrayList("selection", ArrayList(chosen.map(Uri::toString))) }
    override fun onDestroy() { destroyed = true; cleanup(); io.shutdownNow(); super.onDestroy() }
    private fun size(n: Long) = if (n < 0) "大小未知" else if (n < 1024) "$n B" else if (n < 1_048_576) String.format(Locale.ROOT, "%.1f KB", n/1024.0) else String.format(Locale.ROOT, "%.1f MB", n/1_048_576.0)

    @Composable private fun Screen() {
        val selected=if(directed)selectedPeer() else null
        val expired=directed && selected==null && !busy && !terminal
        Column(Modifier.fillMaxSize().background(androidx.compose.material3.MaterialTheme.colorScheme.surface)) {
            PageTitle(if (receive) "接收文件" else "发送文件", back = { if (busy) stopDialog = true else if(directed) returnToCenter() else finish() }, actions = {
                if (!receive && selectedCount > 0 && !expired) ChooseFilesButton(enabled = !busy, onClick = { changeDialog = true })
            })
            if(!receive && !working && !busy && !terminal && !expired) {
                SendPanel(selected,selectedCount,devices.toList(),nearbyRequested,scanning,nearbyFailed,
                    choose=::chooseFiles,select=::selectRecipient,findNearby={search(true)})
            } else PageContent {
                    Card(insideMargin = PaddingValues(24.dp)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if(selected!=null && !busy && !terminal) Text("接收方 · "+selected.name, color=androidx.compose.material3.MaterialTheme.colorScheme.primary)
                            Text(if(expired)"原设备连接已结束" else headline, fontSize = 23.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
                            Note(if(expired)"未发送文件，请返回设备中心重新选择设备。" else detail)
                            if (receive && !terminal && receivingReady) {
                                ReceiveAnimation(receivingReady)
                                Text(ShareDeviceSettings.load(this@TransferActivity).name, fontSize = 18.sp, fontWeight = FontWeight.Medium)
                                Note(if (PeerLinks.states.values.any { it.online }) "附近设备可见 · 同账号通道已连接" else "蓝牙互传已开启 · 返回后停止接收")
                                Note("所有文件保存到 Download 文件夹")
                            } else if (selectedCount > 0) Note("已选择 $selectedCount 个文件")
                            if (terminal) TransferProofs(proofs,received=receive)
                            if (working && (total<=0 || bytes>=total)) androidx.compose.material3.CircularProgressIndicator()
                            if (busy && total > 0) androidx.compose.material3.LinearProgressIndicator(progress = { (bytes.toFloat()/total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                    if (expired) ActionButton("返回设备中心",true,modifier=Modifier.fillMaxWidth()){returnToCenter()}
                    if (directed && retryVisible) ActionButton("返回设备中心",true,modifier=Modifier.fillMaxWidth()){returnToCenter()}
                    if (!directed && retryVisible) ActionButton(if (receive) "继续接收" else "重新选择接收方", modifier = Modifier.fillMaxWidth()) { if (receive) startReceiving() else search() }
                    if (busy) ActionButton("停止传输", modifier = Modifier.fillMaxWidth()) { stopDialog = true }
            }
        }
        review?.let { ReviewDialog(it) }
        if (changeDialog) SourceDialog(onDismiss = { changeDialog = false }, gallery = { changeDialog = false; chooseFiles(true) }, files = { changeDialog = false; chooseFiles(false) })
        if (stopDialog && busy) ConfirmDialog("停止当前传输？", "停止不会删除对方已经保存的文件。", "停止", "继续传输", onDismiss = { stopDialog = false }, onConfirm = {
            stopDialog=false
            stopTransfer()
        })
        pcOffer?.let { PcFileDialog(it) }
        offer?.let { invite -> ConfirmDialog("接收文件？", "${invite.displayName} 想发送给你\n\n${invite.name}\n${invite.count} 个文件 · ${size(invite.size)}", "接收", "拒绝", onDismiss = { answer?.invoke(false) }, onConfirm = { answer?.invoke(true) }) }
    }
}
