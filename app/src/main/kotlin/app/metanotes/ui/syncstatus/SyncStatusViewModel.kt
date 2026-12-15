package app.metanotes.ui.syncstatus

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.metanotes.backend.BackendException
import app.metanotes.account.TrustedCertificates
import app.metanotes.backend.CertificateTrust
import app.metanotes.sync.BackendProvider
import app.metanotes.ui.login.CertificateQuestion
import app.metanotes.data.NotesRepository
import app.metanotes.data.TasksRepository
import app.metanotes.data.db.WaitingTask
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.IssueRow
import app.metanotes.data.db.WaitingNote
import app.metanotes.di.ApplicationScope
import app.metanotes.sync.NetworkMonitor
import app.metanotes.sync.NotesSync
import app.metanotes.sync.SyncFailure
import app.metanotes.sync.SyncScheduler
import app.metanotes.sync.WifiRule
import app.metanotes.sync.SyncStatus
import app.metanotes.sync.toFailure
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SyncStatusViewModel @Inject constructor(
    private val repo: NotesRepository,
    private val tasks: TasksRepository,
    private val notesSync: NotesSync,
    private val scheduler: SyncScheduler,
    private val backends: BackendProvider,
    private val certificates: TrustedCertificates,
    network: NetworkMonitor,
    wifi: WifiRule,
    @param:ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    val account: StateFlow<AccountEntity?> = repo.currentAccount.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val sync: StateFlow<SyncStatus> = notesSync.status
    val online: StateFlow<Boolean> = network.online
    val waitsForWifi: StateFlow<Boolean> = wifi.waiting

    val issues: StateFlow<List<IssueRow>?> = repo.currentAccount
        .flatMapLatest { a -> if (a == null) emptyFlow() else repo.issues(a.id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val waiting: StateFlow<List<WaitingNote>> = repo.currentAccount
        .flatMapLatest { a -> if (a == null) emptyFlow() else repo.waiting(a.id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Tasks with changes not sent yet (an empty list while tasks are off). */
    val waitingTasks: StateFlow<List<WaitingTask>> = repo.currentAccount
        .flatMapLatest { a -> if (a == null || !a.tasksOn) flowOf(emptyList()) else tasks.waiting(a.id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun retryNow() = scheduler.syncNow()

    fun dismiss(issue: IssueRow) = appScope.launch { repo.dismissIssue(issue.id) }

    // ---- "Check certificate": the server's certificate is no longer trusted (it changed, say) ----

    var certificate by mutableStateOf<CertificateQuestion?>(null)
        private set
    var certificateProblem by mutableStateOf<SyncFailure?>(null)
        private set
    var checkingCertificate by mutableStateOf(false)
        private set

    /** Connects once to see the certificate; if it is fine by now, just syncs. */
    fun checkCertificate() {
        val a = account.value ?: return
        if (checkingCertificate) return
        checkingCertificate = true
        certificateProblem = null
        appScope.launch {
            try {
                val backend = backends.backendFor(a) ?: return@launch
                backend.checkServer()
                scheduler.syncNow()
            } catch (e: BackendException.Untrusted) {
                val refused = e.refused ?: a.serverUrl?.let(CertificateTrust::serverKey)?.let { certificates.trust.lastRefused(it) }
                if (refused?.server != null) certificate = CertificateQuestion(refused.server!!, refused.certificate, refused.approvedBefore)
                else certificateProblem = SyncFailure.UNTRUSTED
            } catch (e: BackendException) {
                Log.w("metanotes", "Certificate check failed: ${e.javaClass.simpleName}")
                certificateProblem = e.toFailure().reason
            } finally {
                checkingCertificate = false
            }
        }
    }

    fun trustCertificate() {
        val q = certificate ?: return
        certificate = null
        appScope.launch {
            certificates.approve(q.server, q.certificate.sha256)
            scheduler.syncNow()
        }
    }

    fun refuseCertificate() {
        certificate = null
    }
}
