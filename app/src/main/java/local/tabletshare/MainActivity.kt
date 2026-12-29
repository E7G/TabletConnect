// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.content.Intent
import android.content.ComponentName
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Icon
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
        setContentView(ComposeView(this).apply { setContent { InterconnectivityTheme { Home() } } })
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (selected != 0) { selected = 0 } else { isEnabled = false; onBackPressedDispatcher.onBackPressed() } }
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
            if (mirrorReady) AutoLinks.restore(this@MainActivity,
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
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
                onDismiss={phoneRequest=null;selected=0},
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
        BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
            val wide=HubLayout.rail(maxWidth.value,maxHeight.value,LocalDensity.current.fontScale)
            val dockHeight=if(maxHeight<450.dp)70.dp else 86.dp
            Row(Modifier.fillMaxSize()) {
                if(wide)DeviceRail()
                Column(Modifier.weight(1f).fillMaxHeight()){
                    // Navigation occupies its own measured space. Never overlay a
                    // device action, even before the user scrolls the last row up.
                    Box(Modifier.weight(1f).fillMaxWidth()){ Pages() }
                    if(!wide)Box(Modifier.fillMaxWidth().height(dockHeight).padding(horizontal=12.dp),
                        contentAlignment=Alignment.Center){
                        AndroidView(factory={
                            GlassNavigation(this@MainActivity){ tab -> selected=tab }.also{ it.select(selected,false) }
                        },update={it.sync(selected)},
                            modifier=Modifier.widthIn(max=368.dp).fillMaxWidth().height(66.dp))
                    }
                }
            }
        }
    }

    @Composable private fun DeviceRail(){
        val colors=MaterialTheme.colorScheme
        val icons=listOf(R.drawable.nav_devices,R.drawable.nav_mirror,R.drawable.nav_settings)
        Column(Modifier.width(96.dp).fillMaxHeight().background(colors.surfaceContainerLow)
            .selectableGroup().verticalScroll(rememberScrollState()).padding(horizontal=8.dp,vertical=16.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            listOf("设备中心","妙享桌面","设置").forEachIndexed{ index,title ->
                val current=selected==index
                val ink=if(current)colors.primary else colors.onSurfaceVariant
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                    .background(if(current)colors.primary.copy(alpha=.13f) else colors.surfaceContainerLow)
                    .selectable(current,role=Role.Tab,onClick={selected=index}).padding(vertical=14.dp),
                    horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(6.dp)){
                    Icon(painterResource(icons[index]),null,Modifier.size(24.dp),tint=ink)
                    Text(title,fontSize=13.sp,lineHeight=17.sp,color=ink,fontWeight=FontWeight.Medium)
                }
            }
        }
    }

    @Composable private fun Pages() {
        appsTick
        val desktopArt = painterResource(drawable("devices_hero"))

        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
            PageTitle(arrayOf("融合设备中心", "妙享桌面", "互联设置")[selected]) {
                if(selected==0)TextButton(onClick={account()}){Text(if(mirrorReady)"小米账号" else "账号设置")}
            }
            key(entryRevision) { RetainedTabPages(selected) { tab -> when (tab) {
                0 -> PageContent(maxPageWidth = 1120) {
                    if (selected == 0) DevicePanel(profile?.name.orEmpty(), desktopOwner?.session()?.let { it.ready(it.mainScreen()) } == true,
                        certificateReady = mirrorReady, accountChecked = accountChecked, onAccount = { account() },
                        onPhone = {
                            when {
                                !accountChecked -> Toast.makeText(this@MainActivity,"正在检查小米账号",Toast.LENGTH_SHORT).show()
                                !hasMedia -> selected=1
                                else -> desktop()
                            }
                        },
                        onSend = { transfer("send") }, onReceive = { transfer("receive") })
                    if (hasMedia) PhoneAppsSection()

                }
                1 -> PageContent() {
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
                2 -> PageContent() {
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
                    var managing by remember { mutableStateOf<Pair<String,String>?>(null) }
                    if(selected!=2)LaunchedEffect(Unit){managing=null;forget=null;disable=false}
                    ActionRow("自动重连", if (auto) "已开启 · 记住 " + saved.size + " 台设备" else "已关闭 · 保留 " + saved.size + " 台设备") {
                        if(auto)disable=true else AutoLinks.toggle(this@MainActivity)
                    }
                    if(selected==2 && disable)ConfirmDialog("关闭自动重连？",
                        "会停止当前连接，保留已配对设备和置顶。重新开启后会再次验证身份，已暂停的设备不会自动连接。",
                        "关闭并保留",onDismiss={disable=false},onConfirm={
                            disable=false
                            if(AutoLinks.enabled(this@MainActivity))AutoLinks.toggle(this@MainActivity)
                        })
                    if(saved.isNotEmpty())Note("已配对设备")
                    saved.forEach { (id,binding) ->
                        val online=PeerLinks.states[id]?.online==true
                        ActionRow(AutoLinks.alias(this@MainActivity,id),
                            (when {online->"已连接";AutoLinks.paused(this@MainActivity,id,binding)->"已暂停";auto->"等待上线";else->"已记住"})+" · 管理设备") {
                            managing=id to binding
                        }
                    }
                    managing?.let{ (id,binding)->
                        val peer=PeerLinks.states[id]?.target
                        val match=peer!=null&&binding=="${peer.type}:"+PeerLinks.pinned(peer)
                        if(selected==2&&saved[id]==binding) {
                            if(peer!=null&&match)LinkDialog(peer,profile?.name.orEmpty(),mirrorReady,accountChecked,
                                account={managing=null;account()},dismiss={managing=null},initial=HubPage.MANAGE)
                            else {
                                val paused=AutoLinks.paused(this@MainActivity,id,binding)
                                AlertDialog(onDismissRequest={managing=null},
                                    title={Text(AutoLinks.alias(this@MainActivity,id))},
                                    text={Column{
                                        Text(when{!auto->"自动重连已关闭";paused->"已暂停连接";else->"等待设备上线，将自动验证并连接。"})
                                        if(auto&&paused)TextButton(onClick={
                                            if(!needsLan())AutoLinks.setPaused(this@MainActivity,id,binding,false)
                                            else Toast.makeText(this@MainActivity,"请先允许局域网访问",Toast.LENGTH_SHORT).show()
                                            managing=null
                                        }){Text("恢复连接")}
                                        TextButton(onClick={managing=null;forget=id to binding}){
                                            Text("忘记设备",color=MaterialTheme.colorScheme.error)
                                        }
                                    }},
                                    confirmButton={TextButton(onClick={managing=null}){Text("完成")}})
                            }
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
