// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Window
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import local.tabletshare.lyra.*
import local.tabletshare.ui.*
import androidx.compose.material3.Text

class PhoneAppsDialog(private val activity: Activity, private val owner: DesktopConnectionService) {
    private val entries = PhoneAppEntries.apps(activity)
    private val pins = mutableStateMapOf<String, PinnedPhoneApps.Pin>()
    private var status by mutableStateOf("")
    private var tick by mutableIntStateOf(0)
    private var pendingPin by mutableStateOf<Pair<PinnedPhoneApps.Pin, DesktopApps.App>?>(null)
    private var closed = false
    private var dialog: Dialog? = null
    private var onClosed: Runnable? = null
    private val events = object : DesktopSession.Listener {
        override fun status(text: String) = Unit
        override fun size(w: Int, h: Int) = Unit
        override fun ready() = Unit
        override fun ended(reason: String) = dismiss()
        override fun appScreen(id: Int, app: String, name: String, w: Int, h: Int) { tick++ }
        override fun appReady(id: Int) { tick++ }
        override fun appClosed(id: Int, reason: String) { tick++ }
        override fun notice(text: String) { status = text; tick++ }
    }
    fun show(onClosed: Runnable?) {
        if (dialog?.isShowing == true) return
        closed = false; this.onClosed = onClosed
        val panel = ComposeView(activity).apply {
            setViewTreeLifecycleOwner(activity as LifecycleOwner)
            setViewTreeSavedStateRegistryOwner(activity as SavedStateRegistryOwner)
            setContent { InterconnectivityTheme { Screen() } }
        }
        dialog = Dialog(activity).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(panel)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setOnDismissListener { closed = true; owner.forget(events); this@PhoneAppsDialog.onClosed?.run() }
            show()
            val bounds = activity.windowManager.currentWindowMetrics.bounds
            window?.setLayout(minOf(bounds.width()-Ui.dp(activity,32f),Ui.dp(activity,520f)),android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        readPins(); owner.observe(events)
    }
    fun dismiss() { dialog?.dismiss() }
    private fun readPins() { pins.clear(); val target = owner.target() ?: return; PinnedPhoneApps(activity).all().filter { it.phone == target.id }.forEach { pins[it.app] = it } }
    private fun open(app: DesktopApps.App) { if (owner.openApp(app.id,8)) dismiss() else status = "应用未打开，请检查手机连接后重试。" }
    private fun pin(app: DesktopApps.App) {
        val store = PinnedPhoneApps(activity)
        runCatching {
            val old = pins[app.id]
            if (old != null) store.remove(old) else {
                val target = owner.target() ?: return
                pendingPin = store.save(target.id,app) to app
            }
            readPins()
        }.onFailure { Toast.makeText(activity,"固定入口未保存，请重试。",Toast.LENGTH_SHORT).show() }
    }
    @Composable private fun Screen() {
        tick
        Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(24.dp)) {
            Column(Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp - 120).coerceAtLeast(180).dp).verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text("手机应用",Modifier.weight(1f),fontSize=23.sp,fontWeight=FontWeight.Medium);AddPhoneAppButton { dismiss(); activity.startActivity(android.content.Intent(activity,AddPhoneAppActivity::class.java)) };InlineButton("关闭",onClick={dismiss()}) }
            Spacer(Modifier.height(16.dp))
            Note(if(status.isNotEmpty())status else "点选应用，在独立窗口中打开。")
            Spacer(Modifier.height(8.dp))
            entries.chunked(3).forEach { row -> Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                row.forEach { app ->
                    val opened=(owner.session()?.screenForApp(app.id) ?: -1)>=0
                    PhoneAppTile(app,Modifier.weight(1f),opened=opened,pinned=pins.containsKey(app.id),onPin={pin(app)}) { open(app) }
                }
                repeat(3-row.size) { Spacer(Modifier.weight(1f)) }
            } }
            Note("长按应用可固定或取消固定入口。")
            }
        }
        pendingPin?.let { (pin,app) -> ConfirmDialog("已固定 ${app.name}","也可将入口添加到平板桌面。","添加到桌面","完成",onDismiss={pendingPin=null},onConfirm={pendingPin=null;runCatching{PinnedPhoneApps(activity).pinHome(pin,app.icon)}.onSuccess{if(!it)Toast.makeText(activity,"当前桌面不支持添加快捷方式。",Toast.LENGTH_SHORT).show()}.onFailure{Toast.makeText(activity,"入口已保存，桌面快捷方式未添加。",Toast.LENGTH_SHORT).show()}}) }
    }
}
