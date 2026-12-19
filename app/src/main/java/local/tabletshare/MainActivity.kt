// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.content.Intent
import android.content.ComponentName
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import local.tabletshare.account.*
import local.tabletshare.ui.*
import local.tabletshare.lyra.DesktopSession
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog

class MainActivity : ComponentActivity() {
    private val hasMedia by lazy { mediaAvailable(this) }
    private var selected by mutableIntStateOf(0)
    private var entryRevision by mutableIntStateOf(0)
    private var credential by mutableStateOf<MiCredential?>(null)
    private var accountChecked by mutableStateOf(false)
    private var mirrorReady by mutableStateOf(false)
    private var profile by mutableStateOf<ShareDeviceProfile?>(null)
    private var editProfile by mutableStateOf(false)
    private lateinit var navigation: GlassNavigation
    private var accountJob: Job? = null
    private var desktopOwner by mutableStateOf<DesktopConnectionService?>(null)
    private var appsTick by mutableIntStateOf(0)
    private data class PhoneChoice(val label:String,val token:String)
    private data class PhoneRequest(val app:String?,val choices:List<PhoneChoice>)
    private var phoneRequest by mutableStateOf<PhoneRequest?>(null)
    private var appsBound = false
    private val presetChanges = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> appsTick++ }
    private val appEvents = object : DesktopSession.Listener {
        override fun status(text: String) = Unit
        override fun size(w: Int, h: Int) = Unit
        override fun ready() { appsTick++ }
        override fun ended(reason: String) { appsTick++ }
        override fun appScreen(id: Int, app: String, name: String, w: Int, h: Int) { appsTick++ }
        override fun appReady(id: Int) { appsTick++ }
        override fun appClosed(id: Int, reason: String) { appsTick++ }
        override fun notice(text: String) { Toast.makeText(this@MainActivity, text, Toast.LENGTH_LONG).show() }
    }
    private val appBinding = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            desktopOwner = (binder as DesktopConnectionService.LocalBinder).owner()
            desktopOwner?.observe(appEvents)
        }
        override fun onServiceDisconnected(name: ComponentName) { desktopOwner = null; appsTick++ }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selected = savedInstanceState?.getInt("tab") ?: intent.getIntExtra("tab", 0).coerceIn(0, 2)
        profile = ShareDeviceSettings.load(this)
        val root = FrameLayout(this).apply { clipChildren = false; clipToPadding = false }
        val content = ComposeView(this).apply { setContent { InterconnectivityTheme { Home() } } }
        root.addView(content, FrameLayout.LayoutParams(-1, -1))
        navigation = GlassNavigation(this) { tab -> selected = tab }
        val dock = FrameLayout(this).apply { clipChildren = false; clipToPadding = false }
        dock.addView(navigation, FrameLayout.LayoutParams(Ui.dp(this, 368), Ui.dp(this, 66), Gravity.CENTER))
        root.addView(dock, FrameLayout.LayoutParams(-1, Ui.dp(this, 94), Gravity.BOTTOM))
        dock.addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
            val lp = navigation.layoutParams as FrameLayout.LayoutParams
            val width = minOf(r - l - Ui.dp(this, 32), Ui.dp(this, 368))
            if (lp.width != width) { lp.width = width; navigation.layoutParams = lp }
        }
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            (dock.layoutParams as FrameLayout.LayoutParams).also { it.bottomMargin = bars.bottom; dock.layoutParams = it }
            insets
        }
        setContentView(root)
        navigation.select(selected, false)
        navigation.backdrop(content)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (selected != 0) { selected = 0; navigation.select(0, true) } else { isEnabled = false; onBackPressedDispatcher.onBackPressed() } }
        })
    }
    override fun onResume() {
        super.onResume()
        appsTick++
        profile = ShareDeviceSettings.load(this)
        accountJob?.cancel()
        accountJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { val value = CredentialStore(this@MainActivity).load(); value to DeviceCertificates.hasValidCertificate(this@MainActivity, value) }.getOrElse { null to false } }
            credential = result.first; mirrorReady = result.second; accountChecked = true
            if (mirrorReady) AutoLinks.restore(this@MainActivity)
        }
    }
    override fun onStart() {
        super.onStart()
        getSharedPreferences(PhoneAppEntries.PREFS, MODE_PRIVATE).registerOnSharedPreferenceChangeListener(presetChanges)
        appsBound = bindService(Intent(this, DesktopConnectionService::class.java), appBinding, BIND_AUTO_CREATE)
    }
    override fun onStop() {
        phoneRequest=null
        getSharedPreferences(PhoneAppEntries.PREFS, MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(presetChanges)
        desktopOwner?.forget(appEvents); desktopOwner = null
        if (appsBound) { unbindService(appBinding); appsBound = false }
        super.onStop()
    }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putInt("tab", selected) }
    override fun onPostResume() {
        super.onPostResume()
        if(intent.action!=Intent.ACTION_VIEW || !intent.hasExtra(Intent.EXTRA_SHORTCUT_ID))return
        val id=intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID)
        intent.removeExtra(Intent.EXTRA_SHORTCUT_ID)
        val ticket=PeerLinks.shareShortcut(id)
        val peer=PeerLinks.selectedSendPeer(ticket?.token())
        if(peer==null)Toast.makeText(this,"连接已更新，请在设备中心重新选择",Toast.LENGTH_SHORT).show()
        else TransferActivity.forPeer(this,peer)
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        phoneRequest=null
        setIntent(intent)
        if (!intent.hasExtra("tab")) return
        selected=intent.getIntExtra("tab",0).coerceIn(0,2)
        editProfile=false
        // A repeated system entry should reveal the top of the page, not
        // a retained settings dialog or a scrolled-off device list.
        entryRevision++
        navigation.select(selected,false)
    }
    private fun transfer(mode: String) { startActivity(Intent(this, TransferActivity::class.java).putExtra("mode", mode)) }
    private fun account() { startActivity(Intent(this, MirrorActivity::class.java)) }
    private fun desktop(launchApp: String? = null) {
        val next = if (mirrorReady && mediaAvailable(this)) Intent(this, DesktopActivity::class.java)
            else Intent(this, MirrorActivity::class.java).putExtra("openDesktop", true)
        if(desktopOwner?.session()==null){
            PeerLinks.states.values.filter{it.online&&it.target.type==1}.singleOrNull()?.let{
                PeerLinks.shareRoute(it.target)?.let{route->next.putExtra("phoneRoute",route.token())}
            }
        }
        startActivity(next.putExtra("launchApp", launchApp))
    }
    private fun openPhoneApp(id: String,choices:List<PhoneChoice>,displayed:DesktopSession?) {
        if (PhoneAppEntries.presetName(this,id)==null) return
        val owner = desktopOwner
        if(owner?.session()!==displayed){
            Toast.makeText(this,"手机连接已变化，请重新选择",Toast.LENGTH_SHORT).show();return
        }
        if (owner?.session()==null) { phoneRelay(id,choices); return }
        if (owner.session()?.let{it.ready(it.mainScreen())}!=true) {
            Toast.makeText(this,"妙享桌面正在连接，请稍后重试",Toast.LENGTH_SHORT).show();return
        }
        if (!owner.openApp(id, 8)) Toast.makeText(this, "应用暂未打开，请稍后重试。", Toast.LENGTH_SHORT).show()
    }
    private fun phones()=PeerLinks.states.values.mapNotNull { state ->
        if(!state.online||state.target.type!=1)return@mapNotNull null
        PeerLinks.shareRoute(state.target)?.let{PhoneChoice(state.target.name,it.token())}
    }
    private fun phoneRelay(id:String?,choices:List<PhoneChoice>){
        if(choices.size==1) openSelectedPhone(choices.single(),id)
        else phoneRequest=PhoneRequest(id,choices)
    }
    private fun openSelectedPhone(choice:PhoneChoice,id:String?){
        phoneRequest=null
        if(PeerLinks.selectedSendPeer(choice.token)?.type!=1||desktopOwner?.session()!=null){
            Toast.makeText(this,"手机连接已变化，请重新选择",Toast.LENGTH_SHORT).show();return
        }
        val target=Intent(this,PhoneRelayActivity::class.java).putExtra("phoneRoute",choice.token)
        if(id!=null)target.putExtra("phonePreset",id)
        startActivity(target)
    }
    @Composable private fun SelectPhone(request:PhoneRequest){
        if(request.choices.isEmpty()){
            ConfirmDialog("尚无已同步的手机",
                "先在设备中心连接手机，即可只打开所选应用。也可改用妙享桌面，连接后会先请求整个手机屏幕。",
                "连接妙享桌面",negative="返回设备中心",
                onDismiss={phoneRequest=null;selected=0;navigation.select(0,true)},
                onConfirm={
                    phoneRequest=null
                    if(phones().isEmpty()&&desktopOwner?.session()==null)desktop(request.app)
                    else Toast.makeText(this,"手机连接已变化，请重新选择",Toast.LENGTH_SHORT).show()
                })
            return
        }
        AlertDialog(onDismissRequest={phoneRequest=null},title={Text("选择已同步的手机")},
            text={Column(Modifier.verticalScroll(rememberScrollState())){
                request.choices.forEach{choice->
                    TextButton(enabled=PeerLinks.selectedSendPeer(choice.token)?.type==1,
                        onClick={openSelectedPhone(choice,request.app)},modifier=Modifier.fillMaxWidth()){
                        Text(choice.label)
                    }
                }
            }},confirmButton={TextButton(onClick={phoneRequest=null}){Text("取消")}})
    }

    @Composable private fun Home() {
        appsTick
        val desktopArt = painterResource(drawable("devices_hero"))

        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
            PageTitle(arrayOf("跨端智联", "妙享桌面", "互联设置")[selected], back = { finish() })
            key(entryRevision) { RetainedTabPages(selected) { tab -> when (tab) {
                0 -> PageContent(bottom = 112) {
                    if (selected == 0) DevicePanel(profile?.name.orEmpty(), desktopOwner?.session()?.let { it.ready(it.mainScreen()) } == true,
                        certificateReady = mirrorReady, accountChecked = accountChecked, onAccount = { account() },
                        onPhone = { selected = 1; navigation.select(1, true) },
                        onSend = { transfer("send") }, onReceive = { transfer("receive") })
                    if (hasMedia) PhoneAppsSection()
                    ActionRow("小米账号", when { !accountChecked -> "检查中"; mirrorReady -> "设备证书就绪"; credential != null -> "已登录 · 设备证书未就绪"; else -> "扫码登录" }, leading = { Avatar(credential) }) { account() }

                }
                1 -> PageContent(bottom = 112) {
                    Card(insideMargin = PaddingValues(24.dp)) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Image(desktopArt, null, Modifier.widthIn(max = 320.dp).height(168.dp)) }
                        Text("在平板上使用手机", fontSize = 23.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(10.dp))
                        Note(when {
                            !hasMedia -> "未找到可用的视频解码器"
                            nativeMediaAvailable(this@MainActivity) -> "手机桌面 · 独立应用窗口"
                            else -> "系统解码 · 支持兼容的 H.264 画面和触控，暂不传输声音。"
                        })
                        Spacer(Modifier.height(24.dp))
                        ActionButton(if (!accountChecked) "正在检查账号…" else if (credential == null) "扫码登录小米账号" else if (!hasMedia) "账号与设备证书" else "连接手机", primary = true, enabled = accountChecked, modifier = Modifier.fillMaxWidth()) {
                            if (hasMedia) desktop() else account()
                        }
                    }
                    if (hasMedia) PhoneAppsSection()
                    Note(if (credential == null) "首次使用，请扫码登录与手机相同的小米账号。" else "手机和平板保持同一个 WLAN，连接时在手机上允许。")
                }
                2 -> PageContent(bottom = 112) {
                    ActionRow(credential?.displayName?.ifBlank { "小米账号" } ?: "登录小米账号", credential?.let { "${it.maskedUser()} · 已登录" } ?: "登录后使用妙享桌面", leading = { Avatar(credential) }) { account() }
                    Spacer(Modifier.height(8.dp)); Note("此设备")
                    val saved = AutoLinks.entries(this@MainActivity)
                    val auto = AutoLinks.enabled(this@MainActivity)
                    ConnectPermissions(this@MainActivity)
                    TileSetting(this@MainActivity)
                    val receiveOn = QuickReceive.enabled(this@MainActivity)
                    ActionRow("小米互传","仅同账号设备 · "+if(receiveOn)"亮屏解锁时后台自动收件" else "自动收件已关闭",
                        trailing={ androidx.compose.material3.Switch(checked=receiveOn,onCheckedChange=null) }) {
                        QuickReceive.set(this@MainActivity,!receiveOn)
                    }
                    Note("同账号已验证设备可直接发送，不用打开收件页。手机和平板可在设备详情中单独允许临时直连，传完即断。文件保存到 Download，不自动打开。熄屏停止收件，普通附近设备仍需确认。")
                    var disable by remember { mutableStateOf(false) }
                    var forget by remember { mutableStateOf<Pair<String,String>?>(null) }
                    ActionRow("自动重连", if (auto) "已开启 · 记住 " + saved.size + " 台设备" else "已关闭 · 保留 " + saved.size + " 台设备") {
                        if(auto)disable=true else AutoLinks.toggle(this@MainActivity)
                    }
                    if(selected==2 && disable)ConfirmDialog("关闭自动重连？",
                        "会停止当前连接，保留已配对设备和置顶。重新开启后会再次验证身份，已暂停的设备不会自动连接。",
                        "关闭并保留",onDismiss={disable=false},onConfirm={
                            disable=false
                            if(AutoLinks.enabled(this@MainActivity))AutoLinks.toggle(this@MainActivity)
                        })
                    saved.forEach { (id,binding) ->
                        val online=PeerLinks.states[id]?.online==true
                        ActionRow(AutoLinks.alias(this@MainActivity,id),
                            (when {online->"已连接";AutoLinks.paused(this@MainActivity,id,binding)->"已暂停";auto->"等待上线";else->"已记住"})+" · 忘记设备") {
                            forget=id to binding
                        }
                    }
                    forget?.let { (id,binding) ->
                        if(selected==2 && saved[id]==binding)ConfirmDialog("断开并忘记设备？",
                            "将停止与 "+AutoLinks.alias(this@MainActivity,id)+" 的连接，移除自动重连、置顶和提醒设置。",
                            "断开并忘记",onDismiss={forget=null},onConfirm={
                                forget=null
                                if(AutoLinks.entries(this@MainActivity)[id]==binding)
                                    PeerLinks.disconnect(this@MainActivity,id)
                            })
                    }
                    ActionRow("互传设备资料", profile?.name.orEmpty()) { editProfile = true }
                    Note("应用")
                    ActionRow("关于互联服务", "TabletConnect") { startActivity(Intent(this@MainActivity, AboutActivity::class.java)) }
                    ActionRow("连接帮助", "网络与权限") { startActivity(Intent(this@MainActivity, AboutActivity::class.java).putExtra("help", true)) }
                }
            } } }
        }
        phoneRequest?.let{SelectPhone(it)}
        if (editProfile) ProfileDialog(profile ?: ShareDeviceSettings.load(this), onDismiss = { editProfile = false }, onSave = { ShareDeviceSettings.save(this, it); profile = it; editProfile = false })
    }
    @Composable private fun PhoneAppsSection() {
        appsTick
        val owner = desktopOwner
        val online=phones()
        val displayed=owner?.session()
        val entries = remember(appsTick) { listOf(PhoneAppEntries.desktop(this)) + PhoneAppEntries.apps(this) }
        Card(insideMargin = PaddingValues(20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("手机应用", Modifier.weight(1f), fontSize = 19.sp, fontWeight = FontWeight.Medium)
                if(online.isNotEmpty()&&owner?.session()==null)
                    TextButton(enabled=accountChecked,onClick={phoneRelay(null,online)}){Text("应用接力")}
                AddPhoneAppButton { startActivity(Intent(this@MainActivity, AddPhoneAppActivity::class.java)) }
            }
            Spacer(Modifier.height(8.dp))
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val columns = if (maxWidth >= 288.dp) 4 else 2
                Column {
                    entries.chunked(columns).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { app ->
                                PhoneAppTile(app, Modifier.weight(1f), opened = (owner?.session()?.screenForApp(app.id) ?: -1) >= 0, enabled = accountChecked) {
                                    if (app.id == "local.tabletshare.desktop") desktop() else openPhoneApp(app.id,online,displayed)
                                }
                            }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
            Note(when{
                owner?.session()!=null->"使用当前妙享桌面连接打开应用窗口。"
                online.size==1->"来自 ${online.single().label} · 点应用只请求该应用，点「妙享桌面」查看整个屏幕。"
                online.isNotEmpty()->"点应用后选择一台手机，只请求所选应用。"
                else->"在设备中心同步手机后，可直接打开手机上的应用。"
            })
        }
    }
    private fun drawable(name: String) = resources.getIdentifier(name, "drawable", packageName)

    /** Keep the three small root pages composed. Only the selected page is placed,
     * so hidden pages cannot draw, receive touches or enter accessibility traversal. */
    @Composable private fun RetainedTabPages(selectedTab: Int, content: @Composable (Int) -> Unit) {
        Layout(modifier = Modifier.fillMaxSize(), content = {
            repeat(3) { tab -> key(tab) { Box(Modifier.fillMaxSize()) { content(tab) } } }
        }) { measurables, constraints ->
            val pages = measurables.map { it.measure(constraints) }
            layout(constraints.maxWidth, constraints.maxHeight) {
                pages[selectedTab].placeRelative(0, 0)
            }
        }
    }

    @Composable private fun AppGlyph(painter: Painter) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
            Image(painter, null, Modifier.size(24.dp), colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(MaterialTheme.colorScheme.primary))
        }
    }
    @Composable private fun Avatar(value: MiCredential?) {
        val image = remember { ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP } }
        LaunchedEffect(value) { AccountProfile.loadAvatar(this@MainActivity, value, image) }
        AndroidView(factory = { image }, modifier = Modifier.size(52.dp).clip(CircleShape))
    }
}
