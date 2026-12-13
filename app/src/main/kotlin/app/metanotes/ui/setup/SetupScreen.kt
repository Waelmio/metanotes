package app.metanotes.ui.setup

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.metanotes.R

/**
 * First screen, shown while there is no account (layout decided 2026-12-13): "Sync with Nextcloud" opens the
 * login; "Use without a server" keeps the notes on this phone. "Sync with WebDAV" comes under "Sync with
 * Nextcloud" once that backend exists (after Phase 2).
 */
@Composable
fun SetupScreen(onUseLocal: () -> Unit, onConnect: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding().padding(start = 24.dp, end = 24.dp, top = 40.dp, bottom = 24.dp)) {
            AppLogo()
            Spacer(Modifier.height(22.dp))
            Text(stringResource(R.string.setup_title), fontSize = 30.sp, fontWeight = FontWeight.Bold, lineHeight = 33.sp)
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.setup_text), fontSize = 15.sp, lineHeight = 22.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            Button(
                onClick = onConnect,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(26.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
            ) { Text(stringResource(R.string.setup_sync), fontSize = 16.sp, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onUseLocal,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(24.dp),
            ) { Text(stringResource(R.string.setup_use_local), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface) }
            Text(
                stringResource(R.string.setup_privacy),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
            )
        }
    }
}

/** The mockup's app mark: a note with a tick on an accent square. */
@Composable
fun AppLogo(size: Int = 64) {
    val c = MaterialTheme.colorScheme
    Canvas(Modifier.size(size.dp)) {
        val u = this.size.width / 64f
        drawRoundRect(c.primary, Offset.Zero, Size(64 * u, 64 * u), CornerRadius(18 * u))
        val page = Path().apply {
            moveTo(20 * u, 16 * u); lineTo(38 * u, 16 * u); lineTo(46 * u, 24 * u); lineTo(46 * u, 48 * u); lineTo(20 * u, 48 * u); close()
        }
        drawPath(page, c.onPrimary)
        val tick = Path().apply { moveTo(26 * u, 34 * u); lineTo(31 * u, 39 * u); lineTo(40 * u, 29 * u) }
        drawPath(tick, c.primary, style = Stroke(4 * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
