package app.metanotes.ui.login

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.metanotes.BuildConfig
import app.metanotes.account.AccountSetup
import app.metanotes.account.CheckedLogin
import app.metanotes.account.TrustedCertificates
import app.metanotes.backend.BackendException
import app.metanotes.backend.CertificateInfo
import app.metanotes.backend.CertificateTrust
import app.metanotes.backend.LoginCredentials
import app.metanotes.backend.LoginFlow
import app.metanotes.backend.NextcloudLogin
import app.metanotes.backend.NextcloudQr
import app.metanotes.backend.QrResult
import app.metanotes.backend.ServerAddressRules
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.di.ApplicationScope
import app.metanotes.sync.LocalNetwork
import app.metanotes.sync.SyncFailure
import app.metanotes.sync.toFailure
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A new set of notes on Nextcloud (or the local set uploaded), or logging in again to the account there is. */
@kotlinx.serialization.Serializable
enum class LoginMode { NEW, RELOGIN }

/** The login's pages. */
enum class LoginStep { Address, Browser, AppPassword, Scan, Connected }

/** What went wrong, for the page to explain. */
sealed interface LoginProblem {
    data object PlainHttp : LoginProblem
    data object BadAddress : LoginProblem
    data object Missing : LoginProblem
    data object AccountExists : LoginProblem
    data object LocalNetworkDenied : LoginProblem
    data object CertificateRefused : LoginProblem
    data object NoNextcloud : LoginProblem
    data object NoBrowser : LoginProblem
    data object Expired : LoginProblem
    data object CameraDenied : LoginProblem
    data object NotALoginCode : LoginProblem
    data object IncompleteCode : LoginProblem
    data object NoCodeInPicture : LoginProblem
    data class WrongAccount(val expected: String) : LoginProblem
    data class Server(val failure: SyncFailure) : LoginProblem
    /** The notes folder could not be changed on the server. */
    data class Folder(val failure: SyncFailure) : LoginProblem
}

/** "Trust this certificate?" for [server] ("host:port"). [approvedBefore] set = the certificate changed. */
data class CertificateQuestion(val server: String, val certificate: CertificateInfo, val approvedBefore: String?)

/**
 * The login, page by page (mockup "Login and setup", layout decided 2026-12-13):
 * - **Address**: the server address; Connect starts the browser login (Login Flow v2). A link leads to the
 *   app-password page.
 * - **Browser**: "Approve in your browser" while the app asks the server every 2 s (at most 20 min).
 * - **AppPassword**: server, user name and app password typed, or filled in from the QR code (**Scan**) to check.
 * - **Connected**: what was found, and the folder for the notes (Nextcloud's own setting filled in); Start makes the account (and, from notes kept on this phone, asks first
 *   whether to upload them).
 * On the way, the "Certificate not trusted" question ([certificate]) and our own word about Android's
 * "Nearby devices" permission ([explainLocalNetwork]) may come up; the action carries on after them.
 *
 * In [LoginMode.RELOGIN] the server and user are fixed: only the app password is renewed.
 * The app password is never logged or shown.
 */
@HiltViewModel(assistedFactory = LoginViewModel.Factory::class)
class LoginViewModel @AssistedInject constructor(
    @Assisted val mode: LoginMode,
    private val setup: AccountSetup,
    private val login: NextcloudLogin,
    private val certificates: TrustedCertificates,
    private val localNetwork: LocalNetwork,
    @param:ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(mode: LoginMode): LoginViewModel
    }

    var step by mutableStateOf(LoginStep.Address)
        private set
    private var addressText by mutableStateOf(if (BuildConfig.DEBUG && mode == LoginMode.NEW) "https://10.0.2.2:8443" else "")
    private var userText by mutableStateOf("")
    private var passwordText by mutableStateOf("")

    // Typing in a field clears the last problem shown (it was about what was typed before).
    var address: String
        get() = addressText
        set(v) {
            if (v != addressText) problem = null
            addressText = v
        }
    var user: String
        get() = userText
        set(v) {
            if (v != userText) problem = null
            userText = v
        }
    var password: String
        get() = passwordText
        set(v) {
            if (v != passwordText) problem = null
            passwordText = v
        }
    var busy by mutableStateOf(false)
        private set
    var problem by mutableStateOf<LoginProblem?>(null)
        private set
    var certificate by mutableStateOf<CertificateQuestion?>(null)
        private set
    /** Show our own word about Android's "Nearby devices" prompt before it comes. */
    var explainLocalNetwork by mutableStateOf(false)
        private set
    /** The page should now ask Android for the permission, then call [localNetworkAnswer]. */
    var askLocalNetwork by mutableStateOf(false)
        private set
    /** A page to open in the browser (the page opens it, then calls [browserOpened]). */
    var openBrowser by mutableStateOf<String?>(null)
        private set
    /** The server didn't answer the last ask while waiting for the approval; still trying. */
    var waitingOffline by mutableStateOf(false)
        private set
    /** The server's certificate was approved by its fingerprint: the browser will warn about it. */
    var browserMayWarn by mutableStateOf(false)
        private set
    var connected by mutableStateOf<CheckedLogin?>(null)
        private set
    /** "Upload your N notes to Nextcloud?" is showing. */
    var uploadQuestion by mutableStateOf<Int?>(null)
        private set
    /** The login is over (account made, password renewed, or cancelled): the page closes. */
    var finished by mutableStateOf(false)
        private set
    /** For [LoginMode.RELOGIN]: the account whose password is renewed. */
    var account by mutableStateOf<AccountEntity?>(null)
        private set

    private enum class Pending { START_FLOW, CHECK_PASSWORD }

    private var pending = Pending.START_FLOW
    private var target = ""
    private var flow: LoginFlow? = null
    private var pollJob: Job? = null
    /** The credentials came from the browser login: this app made the app password, so it deletes it if unused. */
    private var madeByUs = false
    /** A certificate approved during this login: forgotten again if the login doesn't end with an account. */
    private var approvedNow: String? = null
    private var accountMade = false

    init {
        viewModelScope.launch {
            val a = setup.current()
            if (mode == LoginMode.RELOGIN && a != null && a.type == AccountType.NEXTCLOUD) {
                account = a
                address = a.serverUrl.orEmpty()
                user = a.userName.orEmpty()
            }
        }
    }

    // ---- moving between pages ----

    /** Back inside the login. False when the login itself should close. */
    fun back(): Boolean {
        problem = null
        when (step) {
            LoginStep.Address -> return false
            LoginStep.Scan -> step = LoginStep.AppPassword
            LoginStep.AppPassword -> step = LoginStep.Address
            LoginStep.Browser -> {
                stopWaiting()
                step = LoginStep.Address
            }
            LoginStep.Connected -> {
                dropUnused()
                step = if (madeByUs) LoginStep.Address else LoginStep.AppPassword
            }
        }
        return true
    }

    fun showAppPassword() {
        problem = null
        step = LoginStep.AppPassword
    }

    fun showScan() {
        problem = null
        fromCode = false
        step = LoginStep.Scan
    }

    fun cameraDenied() {
        problem = LoginProblem.CameraDenied
    }

    // ---- browser login ----

    /** Connect on the address page: starts the browser login. */
    fun connect() {
        if (busy) return
        val a = checkedAddress() ?: return
        target = a
        pending = Pending.START_FLOW
        proceed()
    }

    fun browserOpened() {
        openBrowser = null
    }

    fun openBrowserAgain() {
        openBrowser = flow?.loginUrl
    }

    fun noBrowser() {
        openBrowser = null
        stopWaiting()
        step = LoginStep.Address
        problem = LoginProblem.NoBrowser
    }

    /** Cancel on the "Approve in your browser" page. */
    fun cancelWaiting() {
        stopWaiting()
        step = LoginStep.Address
    }

    private fun stopWaiting() {
        pollJob?.cancel()
        pollJob = null
        flow = null
        waitingOffline = false
    }

    private fun waitFor(f: LoginFlow) {
        flow = f
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            var got: LoginCredentials? = null
            try {
                val c = login.waitForApproval(f) { waitingOffline = it }
                // The address the user typed and checked, not the one the server names itself by.
                got = LoginCredentials(target, c.loginName, c.appPassword)
                busy = true
                checked(setup.check(got), madeByUs = true)
            } catch (e: BackendException.LoginExpired) {
                step = LoginStep.Address
                problem = LoginProblem.Expired
            } catch (e: BackendException) {
                Log.w(TAG, "Browser login failed: ${e.javaClass.simpleName}")
                got?.let { c -> appScope.launch { setup.forgetUnused(c) } }
                step = LoginStep.Address
                problem = problemFor(e)
            } finally {
                busy = false
                flow = null
                waitingOffline = false
            }
        }
    }

    // ---- app password ----

    /** Log in on the app-password page. */
    fun logInWithPassword() {
        if (busy) return
        val a = checkedAddress() ?: return
        if (user.isBlank() || password.isEmpty()) {
            problem = LoginProblem.Missing
            return
        }
        target = a
        pending = Pending.CHECK_PASSWORD
        proceed()
    }

    /** The fields were filled from a QR code: the page says to check them. */
    var fromCode by mutableStateOf(false)
        private set

    /**
     * A scanned or picked QR code only fills in the fields: the address can still be changed before Log in (asked
     * for by the user). Unknown codes leave the scanner running with a word about it.
     */
    fun qrCode(text: String) {
        when (val r = NextcloudQr.parse(text)) {
            is QrResult.Login -> {
                val c = r.credentials
                val a = account
                if (a != null && !c.loginName.equals(a.userName, ignoreCase = true)) {
                    problem = LoginProblem.WrongAccount(a.displayName)
                    return
                }
                // Logging in again keeps the account's own address: it may have been changed after the first scan.
                if (a == null) {
                    address = c.server
                    user = c.loginName
                }
                password = c.appPassword
                fromCode = true
                step = LoginStep.AppPassword
                problem = null
            }
            QrResult.NotALoginCode -> problem = LoginProblem.NotALoginCode
            QrResult.Incomplete -> problem = LoginProblem.IncompleteCode
            QrResult.PlainHttp -> problem = LoginProblem.PlainHttp
        }
    }

    fun noCodeInPicture() {
        problem = LoginProblem.NoCodeInPicture
    }

    // ---- the shared part: local network, certificate, the call ----

    private fun checkedAddress(): String? {
        val text = address
        val a = ServerAddressRules.normalize(text)
        problem = when {
            text.isBlank() -> LoginProblem.Missing
            a == null && text.trim().startsWith("http://", ignoreCase = true) -> LoginProblem.PlainHttp
            a == null -> LoginProblem.BadAddress
            else -> null
        }
        return a
    }

    private fun proceed() {
        problem = null
        busy = true
        viewModelScope.launch {
            try {
                if (localNetwork.blocked(target)) {
                    explainLocalNetwork = true
                    return@launch
                }
                when (pending) {
                    Pending.START_FLOW -> {
                        val f = login.start(target)
                        browserMayWarn = certificates.approved(CertificateTrust.serverKey(target).orEmpty()) != null
                        step = LoginStep.Browser
                        openBrowser = f.loginUrl
                        waitFor(f)
                    }
                    Pending.CHECK_PASSWORD -> checked(setup.check(LoginCredentials(target, user.trim(), password)), madeByUs = false)
                }
            } catch (e: BackendException.Untrusted) {
                val refused = e.refused ?: CertificateTrust.serverKey(target)?.let { certificates.trust.lastRefused(it) }
                if (refused?.server != null) certificate = CertificateQuestion(refused.server!!, refused.certificate, refused.approvedBefore)
                else problem = LoginProblem.Server(SyncFailure.UNTRUSTED)
            } catch (e: BackendException) {
                Log.w(TAG, "Login check failed: ${e.javaClass.simpleName}")
                problem = problemFor(e)
            } finally {
                busy = false
            }
        }
    }

    fun continueToLocalNetwork() {
        explainLocalNetwork = false
        askLocalNetwork = true
    }

    fun cancelLocalNetwork() {
        explainLocalNetwork = false
        problem = LoginProblem.LocalNetworkDenied
    }

    fun localNetworkAnswer(granted: Boolean) {
        askLocalNetwork = false
        if (granted) proceed() else problem = LoginProblem.LocalNetworkDenied
    }

    fun trustCertificate() {
        val q = certificate ?: return
        certificate = null
        viewModelScope.launch {
            certificates.approve(q.server, q.certificate.sha256)
            approvedNow = q.server
            proceed()
        }
    }

    fun refuseCertificate() {
        certificate = null
        problem = LoginProblem.CertificateRefused
    }

    private suspend fun checked(c: CheckedLogin, madeByUs: Boolean) {
        this.madeByUs = madeByUs
        val a = account
        if (mode == LoginMode.RELOGIN) {
            if (a == null || !c.credentials.loginName.equals(a.userName, ignoreCase = true)) {
                if (madeByUs) appScope.launch { setup.forgetUnused(c.credentials) }
                step = if (madeByUs) LoginStep.Address else LoginStep.AppPassword
                problem = LoginProblem.WrongAccount(a?.displayName.orEmpty())
                return
            }
            setup.relogin(a.id, c.credentials)
            accountMade = true
            finished = true
            return
        }
        connected = c
        folder = c.info.notesPath.orEmpty()
        step = LoginStep.Connected
    }

    // ---- Connected → Start ----

    private var uploadAccepted = false
    private var folderText by mutableStateOf("")

    /** The folder on the server the notes go in: what Nextcloud has set, unless changed here. */
    var folder: String
        get() = folderText
        set(v) {
            if (v != folderText) problem = null
            folderText = v
        }

    fun start() {
        val c = connected ?: return
        if (busy) return
        problem = null
        busy = true
        viewModelScope.launch {
            try {
                val local = setup.localNotesToUpload()
                if (local != null && local > 0 && !uploadAccepted) {
                    uploadQuestion = local
                    return@launch
                }
                if (setup.current()?.type == AccountType.NEXTCLOUD) {
                    problem = LoginProblem.AccountExists
                    return@launch
                }
                val chosen = setup.withFolder(c, folder)
                connected = chosen
                if (setup.connect(chosen)) {
                    accountMade = true
                    finished = true
                } else {
                    problem = LoginProblem.AccountExists
                }
            } catch (e: BackendException) {
                Log.w(TAG, "Setting the notes folder failed: ${e.javaClass.simpleName}")
                problem = LoginProblem.Folder(e.toFailure().reason)
            } finally {
                busy = false
            }
        }
    }

    /** "Upload" in the upload question. */
    fun upload() {
        uploadQuestion = null
        uploadAccepted = true
        start()
    }

    /** "Cancel" in the upload question stops the login (one set of notes at a time). */
    fun cancelLogin() {
        uploadQuestion = null
        dropUnused()
        finished = true
    }

    /** An app password this app made that won't be used: Nextcloud is asked to delete it. */
    private fun dropUnused() {
        val c = connected?.credentials
        connected = null
        if (c != null && madeByUs) appScope.launch { setup.forgetUnused(c) }
    }

    private fun problemFor(e: BackendException): LoginProblem = when (e) {
        is BackendException.NoNextcloud -> LoginProblem.NoNextcloud
        else -> LoginProblem.Server(e.toFailure().reason)
    }

    override fun onCleared() {
        pollJob?.cancel()
        if (!accountMade) {
            dropUnused()
            approvedNow?.let { server -> appScope.launch { certificates.forget(server) } }
        }
    }

    private companion object {
        const val TAG = "metanotes"
    }
}
