// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import local.tabletshare.lyra.DesktopSession

/** Owned by the connection service so discovery/activity changes cannot lose a pending verification. */
class PhoneAppTrial(private val owner: DesktopConnectionService) : DesktopSession.Listener {
    enum class Phase { Idle, Connecting, Opening, Saved, Failed, Cancelled }
    data class State(val name: String = "", val app: String = "", val phase: Phase = Phase.Idle,
                     val detail: String = "", val connectionFailure: Boolean = true) {
        val busy get() = phase == Phase.Connecting || phase == Phase.Opening
    }
    var state by mutableStateOf(State())
        private set
    private val main = Handler(Looper.getMainLooper())
    private val watchers = linkedSetOf<Runnable>()
    private var createdScreen = -1
    private var pendingIcon: ByteArray? = null
    private var remoteIcon: ByteArray? = null
    fun setIcon(icon: ByteArray?) { pendingIcon = icon?.clone() }
    private val timeout = Runnable { fail("连接超时，请检查手机和网络后重试。") }

    fun observe(watcher: Runnable) { watchers.add(watcher); watcher.run() }
    fun forget(watcher: Runnable) { watchers.remove(watcher) }
    private fun update(value: State) { state = value; watchers.toList().forEach { it.run() } }

    fun begin(name: String, app: String): Boolean {
        if (state.busy || PhoneAppEntries.validation(owner, name, app) != null) return false
        createdScreen = -1
        remoteIcon = null
        update(State(name, app, Phase.Connecting))
        main.removeCallbacks(timeout); main.postDelayed(timeout, 120_000)
        ready()
        return true
    }

    override fun ready() {
        if (state.phase != Phase.Connecting) return
        val session = owner.session() ?: return
        if (!session.ready(session.mainScreen())) return
        update(state.copy(phase = Phase.Opening))
        main.removeCallbacks(timeout); main.postDelayed(timeout, 30_000)
        if (!owner.openApp(state.app, 8)) fail("应用窗口请求未能完成，请稍后重试。")
        else {
            val screen = session.screenForApp(state.app)
            if (screen >= 0 && session.ready(screen) && owner.hasAppWindow(screen)) save()
        }
    }
    override fun appScreen(id: Int, app: String, name: String, w: Int, h: Int) {
        if (state.busy && app == state.app) createdScreen = id
    }
    override fun appReady(id: Int) {
        if (state.phase == Phase.Opening && owner.screen(id)?.app?.id == state.app &&
            owner.session()?.ready(id) == true && owner.hasAppWindow(id)) save()
    }
    private fun save() {
        main.removeCallbacks(timeout)
        runCatching { PhoneAppEntries.saveVerified(owner, state.name, state.app) }
            .onSuccess {
                (pendingIcon ?: remoteIcon)?.let { runCatching { PhoneAppEntries.saveIcon(owner, state.app, it) } }
                update(state.copy(phase = Phase.Saved))
            }
            .onFailure { update(state.copy(phase = Phase.Failed, detail = "应用已连接，但预设未能保存，请重试。", connectionFailure = false)) }
    }
    override fun appOpenFailed(app: String, reason: String) { if (state.busy && state.app == app) fail(reason) }
    override fun appClosed(id: Int, reason: String) { if (state.busy && createdScreen == id) fail(reason) }
    override fun ended(reason: String) { if (state.busy) fail(reason) }
    override fun status(text: String) = Unit
    override fun size(w: Int, h: Int) = Unit
    override fun appIcon(app: String, icon: ByteArray) {
        if (state.busy && state.app == app && icon.size <= 65536) remoteIcon = icon.clone()
    }
    override fun apps(apps: List<local.tabletshare.lyra.DesktopApps.App>, recent: Boolean) {
        if (state.phase != Phase.Saved || pendingIcon != null) return
        apps.firstOrNull { it.id == state.app && it.icon.isNotEmpty() }?.let {
            runCatching { PhoneAppEntries.saveIcon(owner, it.id, it.icon) }
        }
    }

    private fun fail(reason: String) {
        if (!state.busy) return
        main.removeCallbacks(timeout)
        update(state.copy(phase = Phase.Failed, detail = reason))
        owner.session()?.cancelAppOpen(state.app)
        if (createdScreen >= 0) owner.closeAppWindow(createdScreen)
        createdScreen = -1
    }
    fun cancel() {
        main.removeCallbacks(timeout)
        if (!state.busy) return
        update(state.copy(phase = Phase.Cancelled))
        owner.session()?.cancelAppOpen(state.app)
        if (createdScreen >= 0) owner.closeAppWindow(createdScreen)
        createdScreen = -1
        owner.releaseConnectionUi()
    }
    fun clear() { if (!state.busy) { pendingIcon = null; update(State()) } }
}
