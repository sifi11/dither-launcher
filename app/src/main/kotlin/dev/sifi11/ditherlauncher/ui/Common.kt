package dev.sifi11.ditherlauncher.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import design.dither.dither.Bayer
import design.dither.shapes.Shapes
import design.dither.shapes.toShape
import design.dither.theme.Dither
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.agents.AgentSpec
import dev.sifi11.ditherlauncher.apps.AppEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** An agent's mark: its own expressive shape with its initial. Not the vendor's logo. */
@Composable
fun AgentMark(spec: AgentSpec?, modifier: Modifier = Modifier, size: Dp = 40.dp, active: Boolean = false) =
    Mark(spec?.id ?: "none", spec?.name ?: "?", modifier, size, active)

/** The same for anything with a name and an id. */
@Composable
fun Mark(id: String, name: String, modifier: Modifier = Modifier, size: Dp = 40.dp, active: Boolean = false) {
    val colors = Dither.colors
    val shape = remember(id) { Shapes.mark(id).toShape() }
    Box(
        modifier.size(size).clip(shape).background(if (active) colors.accent else colors.accentWash),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.take(1),
            style = Dither.type.title.copy(fontSize = (size.value * 0.42f).sp, fontWeight = FontWeight(700)),
            color = if (active) colors.onAccent else colors.accent,
        )
    }
}

/** An app's icon, loaded off the main thread; with dithered icons on, reduced to the accent through the Bayer matrix. */
@Composable
fun AppIcon(app: DitherApp, entry: AppEntry, modifier: Modifier = Modifier, size: Dp = 52.dp) {
    val px = with(LocalDensity.current) { size.roundToPx() }
    val dithered = app.settings.ditheredIcons
    val tint = Dither.colors.text
    val bitmap by produceState<Bitmap?>(null, entry.key, px, dithered, tint) {
        value = withContext(Dispatchers.IO) {
            val raw = when (entry) {
                is AppEntry.Android -> app.apps.icon(entry, px)
                is AppEntry.Linux -> app.apps.linuxIcon(entry, px)
            }
            if (raw != null && dithered) ditherIcon(raw, tint.toArgb(), (px / 40).coerceAtLeast(2)) else raw
        }
    }
    val image = bitmap
    if (image != null) {
        Image(image.asImageBitmap(), entry.label, modifier.size(size), filterQuality = FilterQuality.None)
    } else {
        val colors = Dither.colors
        val shape = remember(entry.key) { Shapes.mark(entry.key).toShape() }
        Box(modifier.size(size).clip(shape).background(colors.raised).border(1.dp, colors.hairline, shape), contentAlignment = Alignment.Center) {
            if (entry is AppEntry.Linux) Icon(if (entry.terminal) Glyphs.Terminal else Glyphs.Display, null, Modifier.size(size * 0.45f), tint = colors.textSecondary)
            else Text(entry.label.take(1), style = Dither.type.title, color = colors.textSecondary)
        }
    }
}

/** Ordered dithering of an icon's brightness into one colour, in square cells of [cell] pixels. */
fun ditherIcon(source: Bitmap, color: Int, cell: Int): Bitmap {
    val w = source.width
    val h = source.height
    val pixels = IntArray(w * h)
    source.getPixels(pixels, 0, w, 0, 0, w, h)
    val out = IntArray(w * h)
    val rgb = color and 0xFFFFFF
    for (cy in 0 until (h + cell - 1) / cell) for (cx in 0 until (w + cell - 1) / cell) {
        // Average the cell so the pattern stays on whole cells.
        var lum = 0f
        var alpha = 0f
        var n = 0
        for (y in cy * cell until minOf(h, (cy + 1) * cell)) for (x in cx * cell until minOf(w, (cx + 1) * cell)) {
            val p = pixels[y * w + x]
            val a = (p ushr 24) / 255f
            lum += a * (0.299f * ((p shr 16) and 255) + 0.587f * ((p shr 8) and 255) + 0.114f * (p and 255)) / 255f
            alpha += a
            n++
        }
        if (n == 0 || alpha / n < 0.4f) continue
        // Dark marks on light icons read as ink; light icon fields read as a lighter tone.
        val v = 1f - lum / alpha
        val on = 0.18f + v * 0.82f > Bayer.threshold(cx, cy)
        val value = if (on) (0xFF shl 24) or rgb else (0x38 shl 24) or rgb
        for (y in cy * cell until minOf(h, (cy + 1) * cell)) for (x in cx * cell until minOf(w, (cx + 1) * cell)) out[y * w + x] = value
    }
    return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
}

/** "3 min ago" for times in the past. */
fun ago(millis: Long, now: Long = System.currentTimeMillis()): String {
    val s = (now - millis) / 1000
    return when {
        s < 45 -> "now"
        s < 3600 -> "${(s + 30) / 60} min ago"
        s < 86400 -> "${s / 3600} h ago"
        s < 7 * 86400 -> "${s / 86400} d ago"
        else -> java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT).format(java.util.Date(millis))
    }
}

val Transparent = Color.Transparent
