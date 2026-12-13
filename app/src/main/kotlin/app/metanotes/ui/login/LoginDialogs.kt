package app.metanotes.ui.login

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.metanotes.R
import app.metanotes.ui.theme.LocalExtraColors

/**
 * "Certificate not trusted" (mockup), or "Certificate changed" when another one was approved before for this
 * server. Cancel is the main button; trusting is the outlined one in the warning colour.
 */
@Composable
fun CertificateDialog(q: CertificateQuestion, onTrust: () -> Unit, onCancel: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val warn = LocalExtraColors.current.attention
    val context = LocalContext.current
    val changed = q.approvedBefore != null
    Dialog(onDismissRequest = onCancel) {
        // A Surface, so text without its own colour follows the theme (light text in dark mode).
        Surface(shape = RoundedCornerShape(28.dp), color = c.surface, contentColor = c.onSurface) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
        ) {
            Icon(painterResource(R.drawable.ic_shield), null, Modifier.size(28.dp), tint = warn)
            Text(
                stringResource(if (changed) R.string.cert_changed_title else R.string.cert_title),
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 12.dp, bottom = 8.dp),
            )
            Text(
                stringResource(if (changed) R.string.cert_changed_text else R.string.cert_text, q.server.removeSuffix(":443")),
                fontSize = 15.sp,
                lineHeight = 22.sp,
                color = c.onSurfaceVariant,
            )
            Text(
                "SHA-256\n" + q.certificate.sha256.chunked(48).joinToString("\n"),
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                lineHeight = 20.sp,
                modifier = Modifier.padding(vertical = 14.dp).fillMaxWidth().background(c.surfaceContainer, RoundedCornerShape(12.dp)).padding(12.dp),
            )
            val until = DateUtils.formatDateTime(context, q.certificate.validUntil, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH)
            Text(stringResource(R.string.cert_issued, q.certificate.issuedTo, until), fontSize = 13.sp, color = c.onSurfaceVariant)
            if (q.certificate.issuedBy != q.certificate.issuedTo) {
                Text(stringResource(R.string.cert_issued_by, q.certificate.issuedBy), fontSize = 13.sp, color = c.onSurfaceVariant)
            }
            if (changed) {
                Text(
                    stringResource(R.string.cert_before, q.approvedBefore!!.take(23) + "…"),
                    fontSize = 13.sp,
                    color = c.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Column(Modifier.padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onCancel, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(26.dp)) {
                    Text(stringResource(R.string.cancel), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(onClick = onTrust, modifier = Modifier.fillMaxWidth().height(48.dp), shape = RoundedCornerShape(24.dp)) {
                    Text(stringResource(R.string.cert_trust), color = warn, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        }
    }
}

/**
 * Our own word before Android's "Nearby devices" prompt (whose wording is broad: "find, connect to, and
 * determine the relative position of nearby devices"): why the app asks, and that it is only for the server.
 */
@Composable
fun LocalNetworkDialog(onContinue: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.local_network_title)) },
        text = { Text(stringResource(R.string.local_network_text)) },
        confirmButton = { TextButton(onClick = onContinue) { Text(stringResource(R.string.local_network_continue)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}
