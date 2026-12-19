// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import local.tabletshare.lyra.TransferProof

/** Never add a receipt to history, a notification or the clipboard automatically. */
@Composable internal fun TransferProofs(items: List<TransferProof>, received: Boolean) {
    if (items.isEmpty()) return
    var show by remember(items) { mutableStateOf(false) }
    TextButton(onClick={ show=true }) { Text("查看 SHA-256 · "+items.size+" 个文件") }
    if (show) AlertDialog(
        onDismissRequest={show=false},
        title={Text(if(received)"保存校验通过" else "发送文件摘要")},
        text={
            Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text(if(received)"已逐个回读 Download 中新写入的文件，摘要与接收内容一致。"
                     else "以下摘要来自本次实际发送的内容。对端已回执，但未核验对端保存的文件。")
                LazyColumn(Modifier.heightIn(max=320.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(items) { index,item ->
                        Column {
                            Text((index+1).toString()+". \u2068"+item.name+"\u2069 · "+item.size+" 字节",
                                color=deviceTextColor(),style=MaterialTheme.typography.titleSmall)
                            SelectionContainer {
                                Text(item.sha256, fontFamily=FontFamily.Monospace,
                                    style=MaterialTheme.typography.bodySmall, color=deviceTextColor())
                            }
                        }
                    }
                }
            }
        },
        confirmButton={TextButton(onClick={show=false}){Text("完成")}}
    )
}
