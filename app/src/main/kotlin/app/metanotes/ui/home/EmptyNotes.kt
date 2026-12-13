package app.metanotes.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The empty-state message, with the mockup's picture. */
@Composable
fun EmptyNotes(modifier: Modifier, title: String, text: String, picture: Boolean = true) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (picture) {
            EmptyNotesPicture()
            Spacer(Modifier.height(18.dp))
        }
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            text,
            fontSize = 15.sp,
            lineHeight = 22.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** The mockup's picture: a note card with two checkboxes, a second card behind it, and a + badge. */
@Composable
private fun EmptyNotesPicture() {
    val c = MaterialTheme.colorScheme
    Box(Modifier.size(200.dp, 160.dp)) {
        Canvas(Modifier.fillMaxSize()) {
            val u = size.width / 200f
            fun DrawScope.card(x: Float, y: Float, w: Float, h: Float, color: androidx.compose.ui.graphics.Color, stroke: Boolean = false) =
                drawRoundRect(
                    color, Offset(x * u, y * u), Size(w * u, h * u), CornerRadius(minOf(w, h) / 2 * u),
                    style = if (stroke) Stroke(2 * u) else androidx.compose.ui.graphics.drawscope.Fill,
                )
            rotate(8f, Offset(106 * u, 82 * u)) {
                drawRoundRect(c.surfaceContainerHigh, Offset(58 * u, 22 * u), Size(96 * u, 120 * u), CornerRadius(14 * u))
            }
            drawRoundRect(c.surface, Offset(46 * u, 18 * u), Size(96 * u, 120 * u), CornerRadius(14 * u))
            drawRoundRect(c.outlineVariant, Offset(46 * u, 18 * u), Size(96 * u, 120 * u), CornerRadius(14 * u), style = Stroke(2 * u))
            card(62f, 38f, 52f, 9f, c.onSurface)
            card(62f, 58f, 64f, 6f, c.surfaceContainerHigh)
            card(62f, 72f, 56f, 6f, c.surfaceContainerHigh)
            drawRoundRect(c.primary, Offset(62 * u, 90 * u), Size(11 * u, 11 * u), CornerRadius(3 * u))
            card(80f, 92f, 44f, 6f, c.surfaceContainerHigh)
            drawRoundRect(c.onSurfaceVariant, Offset(62 * u, 108 * u), Size(11 * u, 11 * u), CornerRadius(3 * u), style = Stroke(2 * u))
            card(80f, 110f, 36f, 6f, c.surfaceContainerHigh)
            drawCircle(c.primary, 20 * u, Offset(150 * u, 130 * u))
            drawLine(c.onPrimary, Offset(150 * u, 121 * u), Offset(150 * u, 139 * u), 3 * u, StrokeCap.Round)
            drawLine(c.onPrimary, Offset(141 * u, 130 * u), Offset(159 * u, 130 * u), 3 * u, StrokeCap.Round)
        }
    }
}
