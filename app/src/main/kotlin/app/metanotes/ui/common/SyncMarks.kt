package app.metanotes.ui.common

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import app.metanotes.R
import app.metanotes.ui.theme.LocalExtraColors

/** "↑ Not synced", in the attention colour, as in the mockup: a change the server hasn't had yet. */
@Composable
fun NotSyncedMark(label: String = stringResource(R.string.not_synced), color: Color = LocalExtraColors.current.attention) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.ic_arrow_up), null, tint = color, modifier = Modifier.padding(end = 3.dp).size(15.dp))
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1)
    }
}
