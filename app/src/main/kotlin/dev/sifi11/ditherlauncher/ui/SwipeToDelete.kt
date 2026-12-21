package dev.sifi11.ditherlauncher.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import design.dither.theme.Dither
import design.dither.theme.Motion
import kotlin.math.abs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * A row that a swipe to either side deletes. A bin shows where the row was, and is solid once letting go
 * would delete. [onDelete] is called when the row has slid away.
 */
@Composable
fun SwipeToDelete(onDelete: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    var width by remember { mutableIntStateOf(0) }
    val far = with(LocalDensity.current) { 112.dp.toPx() }
    // Undispatched, so the row keeps up with the finger. Taking hold of a moving row stops its animation.
    val drag = rememberDraggableState { dx ->
        scope.launch(start = CoroutineStart.UNDISPATCHED) { offset.snapTo(offset.value + dx) }
    }
    Box(
        // The drag is followed here rather than on the part that moves, which would skew its speed.
        modifier.fillMaxWidth().onSizeChanged { width = it.width }.draggable(
            drag,
            Orientation.Horizontal,
            enabled = enabled,
            onDragStopped = { velocity ->
                val x = offset.value
                val flicked = abs(velocity) > FLICK
                val outward = velocity * x > 0f
                // A flick decides by its direction, anything slower by how far the row has come.
                if (if (flicked) outward else abs(x) > far) {
                    offset.animateTo(if (x > 0f) width.toFloat() else -width.toFloat(), tween(160))
                    onDelete()
                } else {
                    offset.animateTo(0f, Motion.snappy(), velocity)
                }
            },
        ),
    ) {
        Icon(
            Icons.Rounded.Delete,
            null,
            Modifier.align(AbsoluteAlignment.CenterLeft).size(24.dp).graphicsLayer {
                val x = offset.value
                val edge = 28.dp.toPx()
                translationX = if (x > 0f) edge else width - edge - size.width
                // Rows have no background, so the bin waits until the row's own icon is out of its way.
                val clear = edge + size.width
                alpha = ((abs(x) - clear) / (far - clear)).coerceIn(0f, 1f)
            },
            tint = Dither.colors.danger,
        )
        Box(Modifier.graphicsLayer { translationX = offset.value }) { content() }
    }
}

private const val FLICK = 1400f
