// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import local.tabletshare.ShareDeviceProfile
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme

@Composable fun SourceDialog(onDismiss: () -> Unit, gallery: () -> Unit, files: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Card(Modifier.widthIn(max = 420.dp).fillMaxWidth(), insideMargin = PaddingValues(24.dp)) {
            Text("更换所选文件", fontSize = 22.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(20.dp))
            ActionButton("从图库选择", true, modifier = Modifier.fillMaxWidth(), action = gallery)
            Spacer(Modifier.height(12.dp))
            ActionButton("从文件选择", modifier = Modifier.fillMaxWidth(), action = files)
        }
    }
}

@Composable fun ConfirmDialog(title: String, message: String, positive: String, negative: String = "取消", onDismiss: () -> Unit, onConfirm: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Card(Modifier.widthIn(max = 420.dp).fillMaxWidth(), insideMargin = PaddingValues(24.dp)) {
            Text(title, fontSize = 22.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(16.dp)); Note(message)
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ActionButton(negative, modifier = Modifier.weight(1f), action = onDismiss)
                ActionButton(positive, primary = true, modifier = Modifier.weight(1f), action = onConfirm)
            }
        }
    }
}

@Composable fun ProfileDialog(value: ShareDeviceProfile, onDismiss: () -> Unit, onSave: (ShareDeviceProfile) -> Unit) {
    var name by remember { mutableStateOf(value.name) }
    var preset by remember { mutableIntStateOf(value.preset) }
    var error by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        Card(Modifier.widthIn(max = 440.dp).fillMaxWidth(), insideMargin = PaddingValues(24.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("互传设备资料", fontSize = 22.sp, fontWeight = FontWeight.Medium)
                androidx.compose.material3.OutlinedTextField(value = name, onValueChange = { name = it; error = "" }, label = { Text("手机上显示的名称") }, modifier = Modifier.fillMaxWidth())
                Note("识别型号")
                ShareDeviceProfile.LABELS.forEachIndexed { index, label ->
                    androidx.compose.material3.Button(onClick = { preset = index }, modifier = Modifier.fillMaxWidth(), colors = if (preset == index) androidx.compose.material3.ButtonDefaults.buttonColors() else androidx.compose.material3.ButtonDefaults.filledTonalButtonColors()) { Text(label) }
                }
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                Note("名称最多 16 个 UTF-8 字节。保存后下次接收时生效。")
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ActionButton("取消", modifier = Modifier.weight(1f), action = onDismiss)
                    ActionButton("保存", true, modifier = Modifier.weight(1f)) { runCatching { ShareDeviceProfile(name, preset) }.onSuccess(onSave).onFailure { error = it.message ?: "请检查设备名称" } }
                }
            }
        }
    }
}
