package app.metanotes.ui.syncstatus

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.metanotes.R
import app.metanotes.data.db.TaskState
import androidx.compose.foundation.layout.size
import app.metanotes.data.db.IssueRow
import app.metanotes.data.db.NoteState
import app.metanotes.data.db.SyncIssueKind
import app.metanotes.data.db.WaitingNote
import app.metanotes.sync.SyncResult
import app.metanotes.ui.common.NotSyncedMark
import app.metanotes.ui.common.failureText
import app.metanotes.ui.common.isProblem
import app.metanotes.ui.login.CertificateDialog
import app.metanotes.ui.theme.LocalExtraColors

/**
 * Sync status, a full page under Settings (as in the mockup): last full sync, what needs your attention, the
 * changes waiting to be sent, and Retry now.
 */
@Composable
fun SyncStatusScreen(
    onBack: () -> Unit,
    onLogInAgain: () -> Unit,
    onReview: (Long) -> Unit,
    onOpenNote: (Long) -> Unit,
    onOpenTask: (Long) -> Unit = {},
    vm: SyncStatusViewModel = hiltViewModel(),
) {
    val account by vm.account.collectAsStateWithLifecycle()
    val sync by vm.sync.collectAsStateWithLifecycle()
    val issues by vm.issues.collectAsStateWithLifecycle()
    val waitingNotes by vm.waiting.collectAsStateWithLifecycle()
    val waitingTasks by vm.waitingTasks.collectAsStateWithLifecycle()
    val waitsForWifi by vm.waitsForWifi.collectAsStateWithLifecycle()
    val waiting = waitingNotes.size + waitingTasks.size
    val failed = isProblem(sync, waitsForWifi)
    val c = MaterialTheme.colorScheme

    Surface(Modifier.fillMaxSize(), color = c.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
                Text(stringResource(R.string.sync_status), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            val list = issues
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                val last = account?.lastFullSync
                val lastText = if (last == null) stringResource(R.string.never_synced) else stringResource(R.string.last_full_sync, dayAndTime(last))
                val waitingText = if (waiting == 0) stringResource(R.string.no_changes_waiting)
                else pluralStringResource(R.plurals.changes_waiting, waiting, waiting)
                Text("$lastText · $waitingText", fontSize = 14.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 6.dp))
                val r = sync.last
                when {
                    sync.running -> Text(stringResource(R.string.syncing), fontSize = 14.sp, color = c.primary, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
                    failed && r is SyncResult.Failed -> Text(
                        stringResource(R.string.last_try_failed, failureText(r.reason)),
                        fontSize = 14.sp,
                        color = c.error,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
                if (waitsForWifi && !sync.running) WaitsForWifi()
                if (list != null) {
                    if (list.isEmpty()) {
                        AllOk(inStep = waiting == 0 && !failed && !waitsForWifi, waitsForWifi)
                    } else {
                        SectionTitle(stringResource(R.string.needs_attention, list.size))
                        for (issue in list) IssueCard(
                            issue,
                            onLogin = onLogInAgain,
                            onCheckCertificate = vm::checkCertificate,
                            checking = vm.checkingCertificate,
                            certificateProblem = vm.certificateProblem?.let { stringResource(R.string.cert_check_failed, failureText(it)) },
                            onReview = { onReview(issue.noteId!!) },
                            onOpen = { issue.noteId?.let(onOpenNote) ?: issue.taskId?.let(onOpenTask) },
                            onDismiss = { vm.dismiss(issue) },
                        )
                    }
                }
                if (waiting > 0) {
                    SectionTitle(stringResource(R.string.waiting_to_sync, waiting))
                    for (w in waitingNotes) WaitingRow(w.title, w.state == NoteState.DELETED) { onOpenNote(w.id) }
                    for (w in waitingTasks) WaitingRow(w.summary, w.state == TaskState.DELETED, task = true) { onOpenTask(w.id) }
                }
                androidx.compose.foundation.layout.Spacer(Modifier.height(12.dp))
            }
            HorizontalDivider(color = c.outlineVariant)
            val problems = !list.isNullOrEmpty() || failed || (waiting > 0 && !waitsForWifi)
            Button(
                onClick = { vm.retryNow() },
                enabled = !sync.running && account?.serverUrl != null,
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 16.dp).height(48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = c.primary, contentColor = c.onPrimary),
            ) { Text(stringResource(if (problems) R.string.retry_now else R.string.sync_now), fontSize = 15.sp, fontWeight = FontWeight.Bold) }
        }
    }
    vm.certificate?.let { q -> CertificateDialog(q, onTrust = vm::trustCertificate, onCancel = vm::refuseCertificate) }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 14.dp, bottom = 8.dp),
    )
}

/** Why nothing is sent now: "Only on Wi-Fi". A calm note, not a problem. */
@Composable
private fun WaitsForWifi() {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.padding(top = 8.dp).fillMaxWidth().background(c.surfaceContainer, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_cloud_off), null, tint = c.onSurfaceVariant, modifier = Modifier.padding(end = 12.dp))
        Text(stringResource(R.string.wifi_waiting_why), fontSize = 14.sp, lineHeight = 20.sp, color = c.onSurface)
    }
}

@Composable
private fun AllOk(inStep: Boolean, waitsForWifi: Boolean) {
    val c = MaterialTheme.colorScheme
    val ok = LocalExtraColors.current.synced
    Row(
        Modifier.padding(top = 14.dp).fillMaxWidth().background(c.surfaceContainer, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_check_circle), null, tint = ok, modifier = Modifier.padding(end = 12.dp))
        Column {
            Text(stringResource(R.string.all_ok_title), fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(stringResource(if (inStep) R.string.all_ok_text else if (waitsForWifi) R.string.all_ok_wifi else R.string.all_ok_waiting), fontSize = 14.sp, lineHeight = 20.sp, color = c.onSurfaceVariant)
        }
    }
}

/** One "Needs attention" entry, worded by kind. */
@Composable
private fun IssueCard(
    issue: IssueRow,
    onLogin: () -> Unit,
    onCheckCertificate: () -> Unit,
    checking: Boolean,
    certificateProblem: String?,
    onReview: () -> Unit,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val untitled = stringResource(R.string.untitled)
    val title = (issue.ownerTitle ?: issue.noteTitle ?: issue.taskTitle)?.ifEmpty { untitled } ?: untitled
    val isCopy = issue.noteState == NoteState.CONFLICT_COPY
    val taskThere = issue.taskId != null && issue.taskTitle != null
    val noteThere = (issue.noteId != null && issue.noteState != null && issue.noteState != NoteState.DELETED) || taskThere
    val error = issue.kind == SyncIssueKind.LOGIN_REVOKED || issue.kind == SyncIssueKind.CERTIFICATE
    val (head, body) = when (issue.kind) {
        SyncIssueKind.LOGIN_REVOKED -> stringResource(R.string.issue_login_title) to stringResource(R.string.issue_login_text)
        SyncIssueKind.FILE_LOCKED ->
            (if (issue.noteId == null) stringResource(R.string.issue_locked_all_title) else stringResource(R.string.issue_locked_title, title)) to
                stringResource(R.string.issue_locked_text)
        SyncIssueKind.TWO_VERSIONS -> stringResource(R.string.issue_two_versions_title, title) to
            (if (issue.taskId != null) stringResource(R.string.issue_task_two_versions_text) else null)
        SyncIssueKind.REFUSED ->
            if (isCopy) stringResource(R.string.issue_read_only_title, title) to stringResource(R.string.issue_read_only_text)
            else stringResource(R.string.issue_refused_title, title) to stringResource(R.string.issue_refused_text, issue.message.trimEnd('.'))
        SyncIssueKind.RECREATED -> stringResource(R.string.issue_recreated_title, title) to stringResource(R.string.issue_recreated_text)
        SyncIssueKind.NOT_DELETED -> stringResource(R.string.issue_not_deleted_title, title) to stringResource(R.string.issue_not_deleted_text)
        SyncIssueKind.CERTIFICATE -> stringResource(R.string.issue_certificate_title) to stringResource(R.string.issue_certificate_text)
        SyncIssueKind.LIST_REMOVED -> stringResource(R.string.issue_list_removed_title) to issue.message
        SyncIssueKind.TASKS_UNAVAILABLE -> stringResource(R.string.issue_tasks_unavailable_title) to issue.message
    }
    Column(
        Modifier
            .padding(bottom = 8.dp)
            .fillMaxWidth()
            .background(if (error) c.errorContainer else c.surfaceContainer, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(head, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = if (error) c.error else c.onSurface)
        if (body != null) Text(body, fontSize = 14.sp, lineHeight = 20.sp, color = if (error) c.onSurface else c.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
        val buttons = Modifier.padding(top = 10.dp)
        if (issue.kind == SyncIssueKind.CERTIFICATE && certificateProblem != null) {
            Text(certificateProblem, fontSize = 14.sp, color = c.error, modifier = Modifier.padding(top = 6.dp))
        }
        when {
            issue.kind == SyncIssueKind.CERTIFICATE -> Button(
                onClick = onCheckCertificate,
                enabled = !checking,
                modifier = buttons.height(40.dp),
                colors = ButtonDefaults.buttonColors(containerColor = c.error, contentColor = c.onError),
            ) { Text(stringResource(R.string.issue_check_certificate), fontSize = 14.sp, fontWeight = FontWeight.Bold) }
            error -> Button(
                onClick = onLogin,
                modifier = buttons.height(40.dp),
                colors = ButtonDefaults.buttonColors(containerColor = c.error, contentColor = c.onError),
            ) { Text(stringResource(R.string.issue_log_in_again), fontSize = 14.sp, fontWeight = FontWeight.Bold) }
            isCopy && (issue.kind == SyncIssueKind.TWO_VERSIONS || issue.kind == SyncIssueKind.REFUSED) ->
                SmallButton(stringResource(R.string.conflict_review), buttons, onReview)
            taskThere && (issue.kind == SyncIssueKind.TWO_VERSIONS || issue.kind == SyncIssueKind.REFUSED) ->
                SmallButton(stringResource(R.string.issue_open), buttons, onOpen)
            issue.kind == SyncIssueKind.LIST_REMOVED -> SmallButton(stringResource(R.string.issue_dismiss), buttons, onDismiss)
            issue.kind == SyncIssueKind.RECREATED || issue.kind == SyncIssueKind.NOT_DELETED -> Row(buttons, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (noteThere) SmallButton(stringResource(R.string.issue_open), Modifier, onOpen)
                SmallButton(stringResource(R.string.issue_dismiss), Modifier, onDismiss)
            }
        }
    }
}

@Composable
private fun SmallButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.height(40.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) { Text(label, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary) }
}

@Composable
private fun WaitingRow(title: String, deleted: Boolean, task: Boolean = false, onOpen: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val attention = LocalExtraColors.current.attention
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(RoundedCornerShape(8.dp))
                .then(if (deleted) Modifier else Modifier.clickable(onClick = onOpen))
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (task) Icon(painterResource(R.drawable.ic_tasks), stringResource(R.string.tab_tasks), Modifier.padding(end = 10.dp).size(18.dp), tint = c.onSurfaceVariant)
            Text(
                title.ifEmpty { stringResource(R.string.untitled) },
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (deleted) c.onSurfaceVariant else c.onSurface,
                modifier = Modifier.weight(1f),
            )
            NotSyncedMark(if (deleted) stringResource(R.string.deletion_waiting) else stringResource(R.string.not_synced), attention)
        }
        HorizontalDivider(color = c.outlineVariant)
    }
}

/** "today 09:58", "12 Dec, 09:58". */
@Composable
fun dayAndTime(millis: Long): String {
    val context = LocalContext.current
    val time = DateUtils.formatDateTime(context, millis, DateUtils.FORMAT_SHOW_TIME)
    return if (DateUtils.isToday(millis)) "today $time"
    else DateUtils.formatDateTime(context, millis, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH) + ", " + time
}
