// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare
import local.tabletshare.R

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import local.tabletshare.ui.*
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme

class AboutActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); setContent { InterconnectivityTheme { Screen() } } }
    @Composable private fun Screen() {
        val help = intent.getBooleanExtra("help", false)
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
            PageTitle(if (help) "连接帮助" else "关于", back = { finish() })
            PageContent {
                if (help) {
                    Card(insideMargin = PaddingValues(24.dp)) {
                        Text("文件互传", fontSize = 20.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(12.dp)); Note("发送文件时，两台设备需连接同一个 WLAN。接收文件需要开启蓝牙和 Wi-Fi，并允许应用使用附近设备。")
                        Spacer(Modifier.height(24.dp)); Text("妙享桌面", fontSize = 20.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(12.dp)); Note("登录与手机相同的小米账号，解锁手机并开启小米互联功能，再选择手机连接。访客网络或设备隔离可能影响发现。")
                        Spacer(Modifier.height(24.dp)); Note("切换网络会中断当前任务，请重新搜索和连接。")
                    }
                } else {
                    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Image(painterResource(R.drawable.app_icon_v2), "互联服务图标", Modifier.size(64.dp).clip(RoundedCornerShape(16.dp)))
                        Text("互联服务", fontSize = 26.sp, fontWeight = FontWeight.Medium)
                        Note("TabletConnect")
                        Note(packageManager.getPackageInfo(packageName, 0).versionName.orEmpty())
                    }
                    Card(insideMargin = PaddingValues(24.dp)) {
                        Text("在设备间传送文件，在平板上查看和操作手机。", fontSize = 16.sp)
                        Spacer(Modifier.height(20.dp)); Note("基于 HyperConnectivity（GPL-3.0）适配的兼容工具，非小米官方应用。功能可用性取决于设备、系统版本和网络。")
                        Spacer(Modifier.height(16.dp)); Note("账号凭据在本机加密保存。退出账号会清除本机登录信息。")
                        Spacer(Modifier.height(16.dp))
                        BasicText(
                            text = buildAnnotatedString {
                                append("本应用现已开源在 ")
                                withLink(LinkAnnotation.Url(
                                    "https://github.com/E7G/TabletConnect",
                                    TextLinkStyles(style = SpanStyle(
                                        color = MaterialTheme.colorScheme.primary,
                                        textDecoration = TextDecoration.Underline
                                    ))
                                )) { append("GitHub") }
                            },
                            style = TextStyle(fontSize = 16.sp, lineHeight = 24.sp,
                                color = MaterialTheme.colorScheme.onSurface)
                        )
                    }
                    Note("TabletConnect · GPL-3.0 · 基于 HyperConnectivity，协议参考 HyperClix")
                }
            }
        }
    }
}
