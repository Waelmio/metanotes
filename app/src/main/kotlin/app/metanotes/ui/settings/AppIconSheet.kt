package app.metanotes.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.metanotes.R
import app.metanotes.data.AppIcon
import app.metanotes.ui.common.AppLogo

/** Settings → App icon: every icon, the one in use marked; another one is asked about first, as the app may close. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppIconSheet(current: AppIcon?, onChoose: (AppIcon) -> Unit, onDismiss: () -> Unit) {
    val c = MaterialTheme.colorScheme
    var asked by rememberSaveable { mutableStateOf<AppIcon?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = c.background) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 20.dp).navigationBarsPadding()) {
            Text(stringResource(R.string.app_icon), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.app_icon_help), fontSize = 14.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
            FlowRow(
                Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (icon in AppIcon.entries) {
                    val on = icon == current
                    val shape = RoundedCornerShape(18.dp)
                    Column(
                        Modifier.width(96.dp).clip(shape)
                            .then(if (on) Modifier.border(BorderStroke(2.dp, c.primary), shape) else Modifier)
                            .selectable(on, role = Role.RadioButton) { if (on) onDismiss() else asked = icon }
                            .padding(vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        AppLogo(60.dp, icon = icon)
                        Text(
                            stringResource(icon.label), fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp),
                            fontWeight = if (on) FontWeight.Bold else null, color = if (on) c.primary else c.onSurface,
                        )
                    }
                }
            }
        }
    }
    asked?.let { icon ->
        AlertDialog(
            onDismissRequest = { asked = null },
            title = { Text(stringResource(R.string.app_icon_ask, stringResource(icon.label))) },
            text = { Text(stringResource(R.string.app_icon_ask_text)) },
            confirmButton = {
                TextButton(onClick = { asked = null; onChoose(icon); onDismiss() }) { Text(stringResource(R.string.app_icon_change), fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { asked = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
