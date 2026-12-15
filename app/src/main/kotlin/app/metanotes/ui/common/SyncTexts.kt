package app.metanotes.ui.common

import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.metanotes.R
import app.metanotes.sync.SyncFailure
import app.metanotes.sync.SyncResult
import app.metanotes.sync.SyncStatus

/** Why a server call failed, in a few plain words ("no connection to the server"). */
@Composable
fun failureText(f: SyncFailure): String = stringResource(
    when (f) {
        SyncFailure.OFFLINE -> R.string.fail_offline
        SyncFailure.LOCAL_NETWORK -> R.string.fail_local_network
        SyncFailure.UNTRUSTED -> R.string.fail_untrusted
        SyncFailure.LOGIN -> R.string.fail_login
        SyncFailure.LOCKED -> R.string.fail_locked
        SyncFailure.NO_NOTES_APP -> R.string.fail_no_notes_app
        SyncFailure.TOO_OLD -> R.string.fail_too_old
        SyncFailure.SERVER -> R.string.fail_server
    },
)

/** One line about the sync: "Syncing…", "Synced 2 minutes ago", "Waiting for Wi-Fi · synced 2 hours ago", "Sync failed: …". */
@Composable
fun syncLine(status: SyncStatus, lastFullSync: Long?, waitsForWifi: Boolean = false): String {
    val last = status.last
    return when {
        status.running -> stringResource(R.string.syncing)
        waitsForWifi && !isProblem(status, true) -> stringResource(R.string.wifi_waiting).let { w ->
            if (lastFullSync == null) w
            else stringResource(R.string.wifi_waiting_synced, syncLine(SyncStatus(), lastFullSync).replaceFirstChar { it.lowercase() })
        }
        last is SyncResult.Failed -> stringResource(R.string.sync_failed, failureText(last.reason))
        lastFullSync != null && System.currentTimeMillis() - lastFullSync < 60_000 -> stringResource(R.string.synced_just_now)
        lastFullSync != null -> stringResource(
            R.string.synced_at,
            DateUtils.getRelativeTimeSpanString(lastFullSync, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString().lowercase(),
        )
        else -> stringResource(R.string.not_synced_yet)
    }
}

/** Whether the last sync failed in a way worth showing. Waiting for Wi-Fi, an earlier lost connection is none. */
fun isProblem(status: SyncStatus, waitsForWifi: Boolean): Boolean {
    val last = status.last
    return last is SyncResult.Failed && !(waitsForWifi && last.reason == SyncFailure.OFFLINE)
}
