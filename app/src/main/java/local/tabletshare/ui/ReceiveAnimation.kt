// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import local.tabletshare.R
import androidx.compose.material3.MaterialTheme

@Composable fun ReceiveAnimation(active: Boolean) {
    val color = MaterialTheme.colorScheme.primary
    val phase = if (active && ValueAnimator.areAnimatorsEnabled()) {
        val transition = rememberInfiniteTransition(label = "接收扫描")
        transition.animateFloat(0f, 1f, infiniteRepeatable(tween(3600, easing = LinearEasing)), label = "扫描角度").value
    } else 0f
    Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(236.dp)) {
            val radius = size.minDimension * .46f
            val center = Offset(size.width / 2, size.height / 2)
            repeat(3) { i -> drawCircle(color.copy(alpha = .07f), radius * (.38f + .30f * i), center, style = Stroke(1.dp.toPx())) }
            if (active) {
                repeat(3) { i -> val p = (phase + i / 3f) % 1; drawCircle(color.copy(alpha = (1-p)*.16f), radius*(.30f+.70f*p), center, style = Stroke(1.dp.toPx())) }
                rotate(phase * 360) { drawCircle(Brush.sweepGradient(listOf(color.copy(alpha = 0f), color.copy(alpha = 0f), color.copy(alpha = .09f))), radius, center) }
            }
        }
        Image(painterResource(R.drawable.tablet_receive), null, Modifier.width(126.dp))
    }
}
