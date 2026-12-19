// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import local.tabletshare.account.*
import local.tabletshare.ui.*
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme

class MirrorActivity : ComponentActivity() {
    private enum class Stage { Checking, LoggedOut, LoadingQr, Waiting, Preparing, Ready, Paused, Failed }
    private var stage by mutableStateOf(Stage.Checking)
    private var credential by mutableStateOf<MiCredential?>(null)
    private var message by mutableStateOf("正在检查小米账号…")
    private var qr by mutableStateOf<Bitmap?>(null)
    private var seconds by mutableLongStateOf(0)
    private var logoutDialog by mutableStateOf(false)
    private lateinit var store: CredentialStore
    private var passport: PassportClient? = null
    private var certificates: DeviceCertificates? = null
    private var work: Job? = null
    private var ticker: Job? = null
    @Volatile private var generation = 0
    @Volatile private var destroyed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); window.addFlags(WindowManager.LayoutParams.FLAG_SECURE); store = CredentialStore(this)
        setContent { InterconnectivityTheme { Screen() } }
        val task = ++generation
        work = lifecycleScope.launch(Dispatchers.IO) {
            runCatching { val value = store.load(); value to DeviceCertificates.hasValidCertificate(this@MirrorActivity, value) }
                .onSuccess { (value, valid) -> ui(task) { credential = value; if (value == null) { stage = Stage.LoggedOut; message = "使用小米手机扫一扫，再在手机上确认登录。" } else if (valid) ready() else prepare() } }
                .onFailure { ui(task) { stage = Stage.LoggedOut; message = "登录信息无法读取，请重新扫码登录。" } }
        }
    }
    private fun ui(task: Int, action: () -> Unit) { runOnUiThread { if (!destroyed && task == generation) action() } }
    private fun cancel() { generation++; passport?.close(); passport = null; certificates?.close(); certificates = null; work?.cancel(); work = null; ticker?.cancel(); ticker = null; window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    private fun login() {
        cancel(); val task = generation; val active = PassportClient(this); passport = active
        stage = Stage.LoadingQr; message = "正在获取登录二维码…"; qr = null
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        work = lifecycleScope.launch(Dispatchers.IO) {
            try {
                val value = active.login(object : PassportClient.Listener {
                    override fun state(text: String) = Unit
                    override fun qr(png: ByteArray, validSeconds: Int) {
                        val bitmap = BitmapFactory.decodeByteArray(png, 0, png.size)
                        ui(task) {
                            if (bitmap == null) { stage = Stage.Failed; message = "二维码无法显示，请刷新重试。"; active.close(); return@ui }
                            qr = bitmap; stage = Stage.Waiting; message = "使用小米手机扫一扫，再在手机上确认登录。"
                            val expiry = SystemClock.elapsedRealtime() + validSeconds * 1000L
                            ticker?.cancel(); ticker = lifecycleScope.launch { while (qr != null && task == generation) { seconds = ((expiry-SystemClock.elapsedRealtime()+999)/1000).coerceAtLeast(0); delay(1000) } }
                        }
                    }
                })
                if (task != generation || destroyed) return@launch
                val old = runCatching { store.load() }.getOrNull()
                if (old == null || old.userId != value.userId) {
                    withContext(Dispatchers.Main) { PeerLinks.clear(this@MirrorActivity) }
                    DeviceCertificates.clear(this@MirrorActivity)
                }
                store.save(value)
                ui(task) { credential = value; qr = null; prepare() }
            } catch (_: Exception) { ui(task) { qr = null; stage = Stage.Failed; message = "登录未完成，请刷新二维码后重试。" } }
            finally { active.close(); ui(task) { passport = null; window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } }
        }
    }
    private fun prepare() {
        val value = credential ?: return
        cancel(); val task = generation; val active = DeviceCertificates(this); certificates = active
        qr = null; stage = Stage.Preparing; message = "正在准备手机连接…"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        work = lifecycleScope.launch(Dispatchers.IO) {
            try { active.enroll(value) { ui(task) { message = "正在连接小米互联服务…" } }; ui(task) { ready() } }
            catch (_: Exception) { ui(task) { stage = Stage.Failed; message = "连接准备未完成，请检查网络后重试。登录状态已保留。" } }
            finally { active.close(); ui(task) { certificates = null; window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } }
        }
    }
    private fun ready() { stage = Stage.Ready; message = if (mediaAvailable(this)) "设备证书就绪" else "设备证书就绪 · 未找到可用的视频解码器"; if (mediaAvailable(this) && intent.getBooleanExtra("openDesktop", false)) desktop() }
    private fun desktop() { startActivity(Intent(this, DesktopActivity::class.java).putExtra("pin", intent.getStringExtra("pin")).putExtra("showApps", intent.getBooleanExtra("showApps", false)).putExtra("launchApp", intent.getStringExtra("launchApp")).putExtra("launchName", intent.getStringExtra("launchName")).putExtra("tryApp", intent.getBooleanExtra("tryApp", false))); intent.removeExtra("openDesktop"); finish() }
    private fun logout() {
        PeerLinks.clear(this)
        cancel(); val task = generation; stage = Stage.Checking; message = "正在退出…"
        work = lifecycleScope.launch(Dispatchers.IO) {
            runCatching { store.clear(); DeviceCertificates.clear(this@MirrorActivity) }.onSuccess { ui(task) { credential = null; stage = Stage.LoggedOut; message = "使用小米手机扫一扫，再在手机上确认登录。" } }.onFailure { ui(task) { stage = Stage.Failed; message = "退出未完成，请重试。" } }
        }
    }
    override fun onStop() {
        super.onStop()
        if (stage in setOf(Stage.LoadingQr, Stage.Waiting, Stage.Preparing)) { cancel(); qr = null; stage = Stage.Paused; message = if (credential == null) "登录已暂停，可重新显示二维码。" else "连接准备已暂停，可继续连接。" }
    }
    override fun onDestroy() { destroyed = true; cancel(); super.onDestroy() }

    @Composable private fun Screen() {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
            PageTitle("小米账号", back = { finish() })
            PageContent {
                Card(insideMargin = PaddingValues(24.dp)) {
                    Text(credential?.displayName?.ifBlank { "小米账号 ${credential?.maskedUser()}" } ?: "扫码登录小米账号", fontSize = 23.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(12.dp)); Note(message)
                    qr?.let { bitmap ->
                        Spacer(Modifier.height(24.dp))
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Image(bitmap.asImageBitmap(), "小米账号登录二维码", Modifier.sizeIn(maxWidth = 260.dp, maxHeight = 260.dp).aspectRatio(1f).background(androidx.compose.ui.graphics.Color.White).padding(10.dp)) }
                        Spacer(Modifier.height(12.dp)); Note(if (seconds > 0) "二维码还剩 $seconds 秒" else "二维码已过期，请刷新后重试。")
                    }
                    Spacer(Modifier.height(24.dp))
                    if (stage in setOf(Stage.Checking, Stage.LoadingQr, Stage.Preparing)) androidx.compose.material3.CircularProgressIndicator()
                    else {
                        if (stage != Stage.Ready || mediaAvailable(this@MirrorActivity)) ActionButton(if (stage == Stage.Ready) "连接手机" else if (credential != null) "继续连接" else if (qr != null) "刷新二维码" else "显示登录二维码", true, modifier = Modifier.fillMaxWidth()) { if (stage == Stage.Ready) desktop() else if (credential != null) prepare() else login() }
                        if (credential != null) { Spacer(Modifier.height(12.dp)); ActionButton("退出小米账号", modifier = Modifier.fillMaxWidth()) { logoutDialog = true } }
                    }
                }
                Note("请登录与手机相同的小米账号。首次连接需要在手机上允许。")
            }
        }
        if (logoutDialog) ConfirmDialog("退出小米账号？", "退出后需重新扫码登录才能使用妙享桌面。文件互传仍可使用。", "退出", onDismiss = { logoutDialog = false }, onConfirm = { logoutDialog = false; logout() })
    }
}
