// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.ui

import android.app.Activity
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import local.tabletshare.PhoneWindowBar
import local.tabletshare.lyra.LanDiscovery
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme

/** Compose chrome only. Media surfaces and touch routing stay with the tested session owner. */
class DesktopChrome(private val activity: Activity, private val display: View, private val windows: PhoneWindowBar) {
    private data class Device(val target: LanDiscovery.Target, val action: Runnable)
    private val devices = mutableStateListOf<Device>()
    private var text by mutableStateOf("正在准备连接…")
    private var isLinked by mutableStateOf(false)
    private var inputEnabled by mutableStateOf(false)
    private var scanActive by mutableStateOf(false)
    private var windowFloating by mutableStateOf(false)
    private var appWindowTitle by mutableStateOf<String?>(null)
    @JvmField var onDisconnect = Runnable {}
    @JvmField var onSearch = Runnable {}
    @JvmField var onApps = Runnable {}
    @JvmField var onPhoneBack = Runnable {}
    @JvmField var onPhoneHome = Runnable {}
    @JvmField var onPhoneRecent = Runnable {}
    @JvmField var onFloating = Runnable {}
    @JvmField var onRestore = Runnable {}
    fun setStatus(value: String) { text = value }
    fun setConnected(value: Boolean) { isLinked = value }
    fun setControlReady(value: Boolean) { inputEnabled = value }
    fun setSearching(value: Boolean) { scanActive = value }
    fun setFloating(value: Boolean) { windowFloating = value }
    fun setApplication(value: String?) { appWindowTitle = value }
    fun clearTargets() { devices.clear() }
    fun addTarget(target: LanDiscovery.Target, action: Runnable) { devices.add(Device(target, action)) }
    fun view(): View = ComposeView(activity).apply { setContent { InterconnectivityTheme {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
            PageTitle(appWindowTitle ?: "妙享桌面", back = { activity.finish() }, actions = {
                if (isLinked) {
                    AndroidView(factory = { DesktopIconButton(activity, "apps", "手机应用", onApps) }, modifier = Modifier.size(48.dp), update = { it.isEnabled = inputEnabled })
                    AndroidView(factory = { DesktopIconButton(activity, "close", "断开手机连接", onDisconnect) }, modifier = Modifier.size(48.dp))
                }
            })
            if (!isLinked) {
                Box(Modifier.weight(1f)) { PageContent {
                    Note(DesktopStatus.display(text, false, false))
                    Note("手机与平板需连接同一个 WLAN。")
                    devices.forEach { item -> ActionRow(item.target.name, "点击连接") { item.action.run() } }
                    ActionButton(if (scanActive) "正在搜索…" else "重新搜索", enabled = !scanActive, modifier = Modifier.fillMaxWidth()) { onSearch.run() }
                } }
            }
            if (isLinked && windowFloating && appWindowTitle == null) {
                Box(Modifier.weight(1f)) { PageContent {
                    Text("手机已在悬浮窗中打开")
                    androidx.compose.material3.Button(onClick={onRestore.run()}) { Text("在此处显示手机桌面") }
                    Note("拖动顶部移动窗口，拖动下角调整大小。切换到其他 App 后也能继续使用。")
                } }
            }
            AndroidView(factory = { windows }, modifier = Modifier.fillMaxWidth())
            if (isLinked && appWindowTitle != null) Column(Modifier.fillMaxWidth().weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                androidx.compose.material3.CircularProgressIndicator()
                Spacer(Modifier.height(20.dp))
                Note(if (inputEnabled) "正在打开${appWindowTitle}…" else DesktopStatus.display(text, true, false))
            }
            Box(if (isLinked && !windowFloating && appWindowTitle == null) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth().height(1.dp).alpha(0f), contentAlignment = Alignment.Center) {
                AndroidView(factory = { this@DesktopChrome.display }, modifier = Modifier.fillMaxSize())
                if (isLinked && !inputEnabled && appWindowTitle == null) Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    androidx.compose.material3.CircularProgressIndicator()
                    Spacer(Modifier.height(20.dp))
                    Note(DesktopStatus.display(text, true, false))
                }
            }
            if (isLinked && !windowFloating && inputEnabled && appWindowTitle == null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    AndroidView(factory = { DesktopIconButton(activity, "restore", "开启手机悬浮窗", onFloating) }, modifier = Modifier.size(48.dp))
                }
                AndroidView(factory = { PhoneNavigationBar(activity, onPhoneRecent, onPhoneHome, onPhoneBack) }, modifier = Modifier.fillMaxWidth().height(48.dp), update = { it.setControlsEnabled(inputEnabled) })
            }
        }
    } } }
}

class PhoneAppChrome(private val activity: Activity, private val display: View, private val windows: PhoneWindowBar) {
    private var appTitle by mutableStateOf("手机应用")
    private var text by mutableStateOf("正在接收手机应用画面…")
    private var pinLabel by mutableStateOf<String?>(null)
    private var pinAction: Runnable? = null
    @JvmField var onPin = Runnable {}
    @JvmField var onClose = Runnable {}
    @JvmField var onApps = Runnable {}
    @JvmField var onPhoneBack = Runnable {}
    fun setTitle(value: String) { appTitle = value }
    fun setStatus(value: String) { text = value }
    fun confirmPin(name: String, action: Runnable) { pinLabel = name; pinAction = action }
    fun view(): View = ComposeView(activity).apply { setContent { InterconnectivityTheme {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
            PageTitle(appTitle, back = { onClose.run() }, actions = { InlineButton("固定入口", onClick = { onPin.run() }); InlineButton("关闭", onClick = { onClose.run() }) })
            Note(text, Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            AndroidView(factory = { windows }, modifier = Modifier.fillMaxWidth())
            AndroidView(factory = { this@PhoneAppChrome.display }, modifier = Modifier.fillMaxWidth().weight(1f))
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BackButton(onClick = { onPhoneBack.run() }, description = "手机返回", modifier = Modifier.weight(1f))
                ActionButton("手机应用", modifier = Modifier.weight(1f)) { onApps.run() }
            }
        }
        pinLabel?.let { name -> ConfirmDialog("已固定 $name", "可从手机应用列表打开，也可添加到平板桌面。", "添加到桌面", "完成", onDismiss = { pinLabel = null; pinAction = null }, onConfirm = { val action = pinAction; pinLabel = null; pinAction = null; action?.run() }) }
    } } }
}
