// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.Activity
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import local.tabletshare.lyra.DesktopSession
import local.tabletshare.ui.*

class PhoneWindowBar(activity: Activity) : FrameLayout(activity) {
    private var owner: DesktopConnectionService? = null
    private val windows = mutableStateListOf<DesktopConnectionService.AppScreen>()
    private val events = object : DesktopSession.Listener {
        override fun status(text: String) = Unit
        override fun size(w: Int, h: Int) = Unit
        override fun ready() = render()
        override fun ended(reason: String) { visibility = View.GONE }
        override fun appScreen(id: Int, app: String, name: String, w: Int, h: Int) = render()
        override fun appReady(id: Int) = render()
        override fun appClosed(id: Int, reason: String) = render()
    }
    init {
        visibility = View.GONE
        addView(ComposeView(activity).apply { setContent { InterconnectivityTheme {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                windows.forEach { screen -> ActionButton(screen.app.name + " · 已打开", modifier = Modifier.weight(1f)) { owner?.openApp(screen.app.id, 9) } }
            }
        } } }, LayoutParams(-1,-2))
    }
    fun bind(next: DesktopConnectionService?) { unbind(); owner = next; owner?.observe(events); render() }
    fun unbind() { owner?.forget(events); owner = null; windows.clear(); visibility = View.GONE }
    private fun render() { windows.clear(); windows.addAll(owner?.appWindows()?.distinctBy { it.app.id }?.take(2).orEmpty()); visibility = if (windows.isEmpty()) View.GONE else View.VISIBLE }
}
