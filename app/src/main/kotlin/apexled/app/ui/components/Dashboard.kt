package apexled.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/** Estado de uma conexão, para os dois cartões iguais da tela inicial. */
enum class LinkLook { ON, BUSY, OFF }

/**
 * Cartão de conexão (Roda ou Fitas): ícone Bluetooth dentro de um anel neon. Conectado = anel ciano com
 * brilho; conectando = arco girando âmbar; desligado = anel apagado. Os dois cartões têm o mesmo tamanho.
 */
@Composable
fun ConnectionTile(title: String, subtitle: String, hint: String, look: LinkLook, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val neon = MaterialTheme.colorScheme.primary
    val ring = when (look) { LinkLook.ON -> neon; LinkLook.BUSY -> Color(0xFFFFB300); LinkLook.OFF -> MaterialTheme.colorScheme.outline }
    Column(
        modifier.clip(RoundedCornerShape(24.dp))
            .background(Brush.verticalGradient(listOf(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.surfaceContainer)))
            .border(1.dp, ring.copy(alpha = if (look == LinkLook.OFF) 0.35f else 0.6f), RoundedCornerShape(24.dp))
            .clickable(onClick = onClick).padding(vertical = 16.dp, horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BluetoothOrb(ring, look, Modifier.size(64.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = if (look == LinkLook.ON) ring else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center, maxLines = 1)
        Text(hint, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, maxLines = 1)
    }
}

@Composable
private fun BluetoothOrb(color: Color, look: LinkLook, modifier: Modifier) {
    val spin = rememberInfiniteTransition(label = "orb")
    val angle by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(1200, easing = LinearEasing)), label = "a")
    val pulse by spin.animateFloat(0.55f, 1f, infiniteRepeatable(tween(1600), RepeatMode.Reverse), label = "p")
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val r = size.minDimension / 2
            if (look == LinkLook.ON) drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.35f * pulse), Color.Transparent), radius = r), r)
            drawCircle(color.copy(alpha = 0.18f), r * 0.78f)
            if (look == LinkLook.BUSY) {
                drawArc(color, angle, 100f, false, style = Stroke(r * 0.09f, cap = StrokeCap.Round),
                    topLeft = Offset(r * 0.12f, r * 0.12f), size = Size(r * 1.76f, r * 1.76f))
            } else {
                drawCircle(color, r * 0.88f, style = Stroke(r * 0.07f))
            }
            // runa do Bluetooth
            val w = r * 0.34f; val h = r * 0.62f; val c = center
            val p = Path().apply {
                moveTo(c.x - w, c.y - h * 0.5f); lineTo(c.x + w, c.y + h * 0.5f); lineTo(c.x, c.y + h)
                lineTo(c.x, c.y - h); lineTo(c.x + w, c.y - h * 0.5f); lineTo(c.x - w, c.y + h * 0.5f)
            }
            drawPath(p, if (look == LinkLook.OFF) color else Color.White, style = Stroke(r * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/**
 * Velocímetro circular: arco de 270° na cor atual da fita (segurança), número grande no centro, PWM e
 * bateria embaixo. Parado, o anel vira um giro suave nas cores do stand-by.
 */
@Composable
fun SpeedGauge(
    speedKmh: Float?, pwm: Float?, battery: Float?, maxKmh: Float, color: Color, standby: List<Color>, critical: Boolean,
    modifier: Modifier = Modifier,
) {
    val stopped = speedKmh == null || speedKmh < 1f
    val frac by animateFloatAsState(((speedKmh ?: 0f) / maxKmh.coerceAtLeast(10f)).coerceIn(0f, 1f), tween(250), label = "s")
    val pwmFrac by animateFloatAsState((pwm ?: 0f).coerceIn(0f, 1f), tween(250), label = "p")
    val t = rememberInfiniteTransition(label = "g")
    val spin by t.animateFloat(0f, 360f, infiniteRepeatable(tween(6000, easing = LinearEasing)), label = "spin")
    val blink by t.animateFloat(0.35f, 1f, infiniteRepeatable(tween(220), RepeatMode.Reverse), label = "blink")
    val track = MaterialTheme.colorScheme.surfaceVariant
    Box(modifier.fillMaxWidth().aspectRatio(1.25f), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().padding(8.dp)) {
            val d = size.minDimension
            val tl = Offset((size.width - d) / 2 + d * 0.06f, (size.height - d) / 2 + d * 0.06f)
            val sz = Size(d * 0.88f, d * 0.88f)
            val sw = d * 0.055f
            drawArc(track, 135f, 270f, false, tl, sz, style = Stroke(sw, cap = StrokeCap.Round))
            if (stopped) {
                // stand-by: anel girando nas cores escolhidas
                val cols = (standby.ifEmpty { listOf(Color(0xFF00D2FF), Color(0xFFAA00FF)) })
                rotate(spin) {
                    drawArc(Brush.sweepGradient(cols + cols.first()), 0f, 360f, false, tl, sz, style = Stroke(sw * 0.7f, cap = StrokeCap.Round), alpha = 0.85f)
                }
            } else {
                val c = if (critical) color.copy(alpha = blink) else color
                drawArc(Brush.sweepGradient(listOf(c.copy(alpha = 0.4f), c, c)), 135f, 270f * frac, false, tl, sz, style = Stroke(sw, cap = StrokeCap.Round))
            }
            // PWM: anel fino interno
            val inset = d * 0.11f
            val tl2 = Offset(tl.x + inset, tl.y + inset); val sz2 = Size(sz.width - inset * 2, sz.height - inset * 2)
            drawArc(track.copy(alpha = 0.6f), 135f, 270f, false, tl2, sz2, style = Stroke(sw * 0.3f, cap = StrokeCap.Round))
            if (pwm != null) drawArc(color, 135f, 270f * pwmFrac, false, tl2, sz2, style = Stroke(sw * 0.3f, cap = StrokeCap.Round))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(speedKmh?.let { String.format(Locale.US, "%.0f", it) } ?: "--", fontSize = 64.sp, fontWeight = FontWeight.Black,
                color = MaterialTheme.colorScheme.onBackground)
            Text(if (stopped) "STAND-BY" else "KM/H", style = MaterialTheme.typography.labelMedium, letterSpacing = 2.sp,
                color = if (stopped) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                GaugeStat("PWM", pwm?.let { String.format(Locale.US, "%.0f%%", it * 100) } ?: "--", color)
                GaugeStat("BATERIA", battery?.let { String.format(Locale.US, "%.0f%%", it) } ?: "--", MaterialTheme.colorScheme.onBackground)
            }
        }
    }
}

@Composable
private fun GaugeStat(label: String, value: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = color)
        Text(label, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
