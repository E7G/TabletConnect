// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import local.tabletshare.ui.*
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme

class AddPhoneAppActivity : ComponentActivity() {
    private var owner by mutableStateOf<DesktopConnectionService?>(null)
    private var bound = false
    private var chosenIcon by mutableStateOf<ByteArray?>(null)
    private var iconError by mutableStateOf("")
    private var iconLoading by mutableStateOf(false)
    private val chooseIcon = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) lifecycleScope.launch {
            iconLoading = true
            val result = withContext(Dispatchers.IO) { runCatching {
                val source = android.graphics.ImageDecoder.createSource(contentResolver, uri)
                val bitmap = android.graphics.ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                    decoder.setTargetSize(128, 128); decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                }
                try { java.io.ByteArrayOutputStream().use { out -> bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out); out.toByteArray() } }
                finally { bitmap.recycle() }
            } }
            result.onSuccess { bytes ->
                if (bytes.size > 65536) iconError = "图片过大，请换一张图片。"
                else {
                    chosenIcon = bytes; owner?.appTrial()?.setIcon(bytes); iconError = ""
                    val state = owner?.appTrial()?.state
                    if (state?.phase == PhoneAppTrial.Phase.Saved) runCatching { PhoneAppEntries.saveIcon(this@AddPhoneAppActivity, state.app, bytes) }
                        .onFailure { iconError = "图标未能保存，请重新选择。" }
                }
            }.onFailure { iconError = "无法读取这张图片，请重新选择。" }
            iconLoading = false
        }
    }
    private val binding = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            owner = (binder as DesktopConnectionService.LocalBinder).owner()
        }
        override fun onServiceDisconnected(name: ComponentName) { owner = null }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bound = bindService(Intent(this, DesktopConnectionService::class.java), binding, BIND_AUTO_CREATE)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { close() }
        })
        setContent { InterconnectivityTheme { Screen() } }
    }
    private fun close() { owner?.appTrial()?.cancel(); finish() }
    override fun onDestroy() {
        if (!isChangingConfigurations) { owner?.appTrial()?.cancel(); owner?.appTrial()?.clear() }
        if (bound) unbindService(binding)
        super.onDestroy()
    }
    @Composable private fun Screen() {
        var name by rememberSaveable { mutableStateOf("") }
        var app by rememberSaveable { mutableStateOf("") }
        var error by rememberSaveable { mutableStateOf("") }
        val activeOwner = owner
        val state = activeOwner?.appTrial()?.state ?: PhoneAppTrial.State()
        val busy = state.busy
        val saved = state.phase == PhoneAppTrial.Phase.Saved
        val keyboard = LocalSoftwareKeyboardController.current
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).imePadding()) {
            PageTitle("添加手机应用", back = { close() })
            PageContent {
                Card(insideMargin = PaddingValues(24.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("应用信息", fontSize = 23.sp, fontWeight = FontWeight.Medium)
                        Note("填写手机上的应用名称和包名。连接成功后，会自动保存到手机应用列表。")
                        androidx.compose.material3.OutlinedTextField(value = name, onValueChange = { name = it; error = "" }, label = { Text("应用名称") },
                            enabled = !busy && !saved, singleLine = true, modifier = Modifier.fillMaxWidth())
                        androidx.compose.material3.OutlinedTextField(value = app, onValueChange = { app = it; error = "" }, label = { Text("应用包名") },
                            enabled = !busy && !saved, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Note("包名示例：com.example.app。请填写完整包名，注意大小写。")
                        val icon = chosenIcon ?: if (saved) PhoneAppEntries.custom(this@AddPhoneAppActivity).firstOrNull { it.id == state.app }?.icon else null
                        if (icon != null && icon.isNotEmpty()) {
                            val preview = remember(icon) { android.graphics.BitmapFactory.decodeByteArray(icon, 0, icon.size) }
                            if (preview != null) androidx.compose.foundation.Image(preview.asImageBitmap(), "应用图标", Modifier.size(56.dp))
                        }
                        ActionButton(if (iconLoading) "正在读取图片…" else if (icon?.isNotEmpty() == true) "更换应用图标" else "选择应用图标", enabled = !busy && !iconLoading, modifier = Modifier.fillMaxWidth()) { chooseIcon.launch("image/*") }
                        Note("连接后会尝试获取手机上的应用图标。获取不到时，可自己选择图片。")
                        if (iconError.isNotEmpty()) Note(iconError)
                        if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, fontSize = 14.sp)
                        if (busy) {
                            androidx.compose.material3.CircularProgressIndicator()
                            Note(if (state.phase == PhoneAppTrial.Phase.Connecting) "正在连接手机…" else "正在打开应用，等待小窗画面…")
                        }
                        if (saved) {
                            Text("已添加「${state.name}」", fontSize = 17.sp, fontWeight = FontWeight.Medium)
                            Note("下次可直接从手机应用列表打开。")
                        }
                        if (state.phase == PhoneAppTrial.Phase.Failed) {
                            Text(if (state.connectionFailure) "未能连接此应用" else "预设未保存", fontSize = 17.sp, fontWeight = FontWeight.Medium)
                            Note(state.detail)
                            if (state.connectionFailure) Note("可能有以下原因：\n1. 手机端未安装对应应用\n2. 网络问题\n3. 应用未适配独立应用窗口\n4. 当前应用窗口数量达到上限")
                        }
                        ActionButton(if (saved) "完成" else if (busy) "取消连接" else if (state.phase == PhoneAppTrial.Phase.Failed) "重新连接" else "连接并添加",
                            primary = !busy, enabled = activeOwner != null && !iconLoading, modifier = Modifier.fillMaxWidth()) {
                            when {
                                saved -> close()
                                busy -> activeOwner?.appTrial()?.cancel()
                                activeOwner != null -> {
                                    val cleanName = name.trim(); val cleanApp = app.trim()
                                    error = PhoneAppEntries.validation(this@AddPhoneAppActivity, cleanName, cleanApp).orEmpty()
                                    if (error.isEmpty() && activeOwner.appTrial().begin(cleanName, cleanApp)) {
                                        name = cleanName; app = cleanApp; keyboard?.hide()
                                        if (activeOwner.appTrial().state.phase == PhoneAppTrial.Phase.Connecting) {
                                            startActivity(Intent(this@AddPhoneAppActivity, DesktopActivity::class.java)
                                                .putExtra("launchApp", cleanApp).putExtra("launchName", cleanName).putExtra("tryApp", true))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Note("手机和平板需连接同一个 WLAN。首次连接请在手机上允许妙享桌面。")
            }
        }
    }
}
