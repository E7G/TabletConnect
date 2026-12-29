// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.ui

import android.app.Activity
import android.view.View
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import androidx.compose.material3.*

@Composable fun InterconnectivityTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    MaterialTheme(colorScheme = if (dark) darkColorScheme(
        primary = Color(0xff99c2ff), onPrimary=Color(0xff082954),
        surface = Color(0xff101114), surfaceContainerLow = Color(0xff202226),
        secondaryContainer=Color(0xff233855),onSecondaryContainer=Color(0xffc7dfff),
        onSurface=Color(0xfff6f7fa),onSurfaceVariant=Color(0xffc1c6d1)
    ) else lightColorScheme(
        primary = Color(0xff2368eb), onPrimary = Color.White, surface = Color(0xfff4f5f9),
        surfaceContainerLow = Color.White, secondaryContainer = Color(0xffe6efff),
        onSecondaryContainer = Color(0xff1959cd), onSurface = Color(0xff191c24)
    )) {
        val activity = LocalContext.current as? Activity
        val background = MaterialTheme.colorScheme.surface
        SideEffect {
            activity?.window?.apply {
                statusBarColor = background.toArgb()
                navigationBarColor = background.toArgb()
                decorView.systemUiVisibility = if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
        }
        // A Box paints its background but, unlike Surface, does not provide a
        // matching content color. Cover bare titles and gradient device rows;
        // Material buttons and cards still provide their own content colors.
        val contentColor = if (dark) Color.White else LocalContentColor.current
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            Box(Modifier.fillMaxSize().background(background).safeDrawingPadding()) { content() }
        }
    }
}

@Composable fun PageContent(bottom: Int = 24, maxPageWidth: Int = 820, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = maxPageWidth.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(top = 16.dp, bottom = bottom.dp), verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
    }
}

@Composable fun PageTitle(title: String, back: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
        if (back != null) BackButton(onClick = back)
        Text(title, Modifier.weight(1f).padding(start = 8.dp), fontSize = 23.sp, fontWeight = FontWeight.SemiBold)
        actions()
    }
}

@Composable fun InlineButton(text: String, onClick: () -> Unit) {
    TextButton(onClick = onClick) { Text(text) }
}

@Composable fun Card(modifier: Modifier = Modifier, insideMargin: PaddingValues, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(26.dp)
    val color = MaterialTheme.colorScheme.surfaceContainerLow
    val body: @Composable () -> Unit = { Column(Modifier.fillMaxWidth().padding(insideMargin), content = content) }
    if (onClick != null) Surface(onClick, modifier, shape = shape, color = color, content = body)
    else Surface(modifier, shape = shape, color = color, content = body)
}

@Composable fun BackButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, description: String = "返回") {
    val ink = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
    Button(onClick = onClick, enabled = enabled,
        modifier = modifier.semantics { contentDescription = description },
        contentPadding = PaddingValues(0.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, disabledContainerColor = Color.Transparent)) {
        Canvas(Modifier.size(24.dp)) {
            val chevron = Path().apply { moveTo(size.width * .64f, size.height * .18f); lineTo(size.width * .32f, size.height * .5f); lineTo(size.width * .64f, size.height * .82f) }
            drawPath(chevron, ink, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable fun ChooseFilesButton(onClick: () -> Unit, enabled: Boolean = true) {
    val ink = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
    Button(onClick = onClick, enabled = enabled,
        modifier = Modifier.semantics { contentDescription = "更换文件" },
        contentPadding = PaddingValues(0.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, disabledContainerColor = Color.Transparent)) {
        Canvas(Modifier.size(24.dp)) {
            val unit = size.width / 24f
            val folder = Path().apply {
                moveTo(3 * unit, 19 * unit)
                lineTo(3 * unit, 6 * unit)
                quadraticTo(3 * unit, 4 * unit, 5 * unit, 4 * unit)
                lineTo(9 * unit, 4 * unit)
                lineTo(12 * unit, 7 * unit)
                lineTo(18 * unit, 7 * unit)
                quadraticTo(20 * unit, 7 * unit, 20 * unit, 9 * unit)
                moveTo(3 * unit, 19 * unit)
                lineTo(7 * unit, 11 * unit)
                lineTo(22 * unit, 11 * unit)
                lineTo(18 * unit, 20 * unit)
                lineTo(5 * unit, 20 * unit)
                quadraticTo(3 * unit, 20 * unit, 3 * unit, 19 * unit)
            }
            drawPath(folder, ink, style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable fun AddPhoneAppButton(onClick: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    Button(onClick = onClick, modifier = Modifier.semantics { contentDescription = "添加应用" },
        contentPadding = PaddingValues(0.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent)) {
        Canvas(Modifier.size(24.dp)) {
            drawLine(ink, androidx.compose.ui.geometry.Offset(size.width * .2f, size.height * .5f),
                androidx.compose.ui.geometry.Offset(size.width * .8f, size.height * .5f), 2.dp.toPx(), StrokeCap.Round)
            drawLine(ink, androidx.compose.ui.geometry.Offset(size.width * .5f, size.height * .2f),
                androidx.compose.ui.geometry.Offset(size.width * .5f, size.height * .8f), 2.dp.toPx(), StrokeCap.Round)
        }
    }
}

@Composable fun Note(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, fontSize = 14.sp, lineHeight = 21.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable fun ActionButton(text: String, primary: Boolean = false, enabled: Boolean = true, modifier: Modifier = Modifier, action: () -> Unit) {
    Button(onClick = action, enabled = enabled, modifier = modifier.heightIn(min = 52.dp), colors = if (primary) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors()) { Text(text, fontSize = 16.sp) }
}

@Composable fun ActionRow(title: String, summary: String = "", modifier: Modifier = Modifier, leading: (@Composable () -> Unit)? = null, trailing: (@Composable () -> Unit)? = null, action: () -> Unit) {
    Card(onClick = action, modifier = modifier.fillMaxWidth(), insideMargin = PaddingValues(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            leading?.invoke()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(title, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                if (summary.isNotEmpty()) Note(summary)
            }
            if (trailing != null) trailing() else Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 24.sp)
        }
    }
}
