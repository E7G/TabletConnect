// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import local.tabletshare.lyra.DesktopApps
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme

/** Shared icon tile for fixed phone entry points and saved shortcuts. */
@Composable fun PhoneAppTile(app: DesktopApps.App, modifier: Modifier = Modifier, opened: Boolean = false,
                            pinned: Boolean = false, enabled: Boolean = true, onPin: (() -> Unit)? = null, onOpen: () -> Unit) {
    val icon = remember(app.id, app.icon) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(app.icon, 0, app.icon.size, bounds)
            if (bounds.outWidth in 1..1024 && bounds.outHeight in 1..1024)
                BitmapFactory.decodeByteArray(app.icon, 0, app.icon.size)?.asImageBitmap() else null
        }.getOrNull()
    }
    Column(modifier.clip(RoundedCornerShape(16.dp)).combinedClickable(
        enabled = enabled, role = Role.Button, onClickLabel = "打开手机上的${app.name}",
        onLongClickLabel = if (onPin == null) null else if (pinned) "取消固定" else "固定应用入口", onLongClick = onPin, onClick = onOpen
    ).semantics { stateDescription = if (opened) "已打开" else if (pinned) "已固定" else "手机应用" }
        .padding(horizontal = 4.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
            if (icon != null) Image(icon, null, Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp)))
            else Box(Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
                Text(app.name.take(1), fontSize = 24.sp, color = MaterialTheme.colorScheme.onSurface)
            }
            if (opened) Box(Modifier.align(Alignment.TopEnd).size(10.dp).clip(RoundedCornerShape(5.dp)).background(MaterialTheme.colorScheme.primary))
        }
        Spacer(Modifier.height(10.dp))
        Text(app.name, Modifier.fillMaxWidth().heightIn(min = 36.dp), fontSize = 13.sp, lineHeight = 18.sp,
            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
