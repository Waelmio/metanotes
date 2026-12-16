package app.metanotes.account

import app.metanotes.backend.BackendException
import app.metanotes.backend.CertificateTrust
import app.metanotes.backend.LoginCredentials
import app.metanotes.backend.NextcloudLogin
import app.metanotes.backend.NextcloudNotesApi
import app.metanotes.backend.RevokeResult
import app.metanotes.backend.ServerInfo
import app.metanotes.data.CredentialStore
import app.metanotes.data.NotesRepository
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.sync.NotesSync
import app.metanotes.sync.SyncScheduler
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient

/** A login the server accepted: what "Connected as …" shows. */
class CheckedLogin(val credentials: LoginCredentials, val info: ServerInfo, val noteCount: Int?)

/**
 * Logging in and out. There is one set of notes at a time (decided 2026-12-13):
 * - no notes yet → a new Nextcloud account;
 * - notes kept on this phone → they are uploaded and the set becomes the Nextcloud account;
 * - logging in again (the app password was revoked) → only the stored password changes;
 * - logging out → Nextcloud is asked to delete the app password, then the notes stay on the phone as local
 *   notes, or are removed from it (they stay on the server).
 * The app password is stored encrypted ([CredentialStore]) and never logged or shown.
 */
@Singleton
class AccountSetup @Inject constructor(
    private val repo: NotesRepository,
    private val credentials: CredentialStore,
    private val sync: NotesSync,
    private val scheduler: SyncScheduler,
    private val login: NextcloudLogin,
    private val certificates: TrustedCertificates,
    private val client: OkHttpClient,
) {
    /** Checks a login with the server: Notes app there, API 1.2 or newer, password accepted. Throws [BackendException]. */
    suspend fun check(c: LoginCredentials): CheckedLogin {
        val api = NextcloudNotesApi(client, c.server, c.loginName, c.appPassword)
        val info = api.checkServer()
        val count = try {
            api.countNotes()
        } catch (e: BackendException) {
            null // only for the screen
        }
        return CheckedLogin(c, info, count)
    }

    /**
     * The folder the notes live in, chosen during the setup: changed on the server if it isn't [folder] already
     * (empty = leave it). Before the account exists, so the first sync reads the right folder at once. Throws
     * [BackendException].
     */
    suspend fun withFolder(checked: CheckedLogin, folder: String): CheckedLogin {
        val path = NotesRepository.normalizeFolder(folder)
        val now = checked.info.notesPath
        if (now == null || path.isEmpty() || path == NotesRepository.normalizeFolder(now)) return checked
        val c = checked.credentials
        val info = NextcloudNotesApi(client, c.server, c.loginName, c.appPassword).updateSettings(notesPath = path)
        return CheckedLogin(c, checked.info.copy(notesPath = info.notesPath ?: path), noteCount = null)
    }

    /** The current account, if any. */
    suspend fun current(): AccountEntity? = repo.currentAccount.first()

    /** For a set of notes kept on this phone: how many would be uploaded. Null if there is no local set. */
    suspend fun localNotesToUpload(): Int? {
        val a = current() ?: return null
        return if (a.type == AccountType.LOCAL) repo.notesWithText(a.id) else null
    }

    /**
     * Makes the Nextcloud account for [checked]: a new one, or the local set turned into it (its notes are sent
     * at the first sync). Then syncs. False if that is no longer possible (an account of another kind appeared).
     */
    suspend fun connect(checked: CheckedLogin): Boolean {
        val c = checked.credentials
        val account = AccountEntity(
            type = AccountType.NEXTCLOUD,
            displayName = "${c.loginName}@${c.server.substringAfter("://")}",
            serverUrl = c.server,
            userName = c.loginName,
            apiVersion = checked.info.apiVersion,
            notesPath = checked.info.notesPath,
            fileSuffix = checked.info.fileSuffix,
        )
        val ok = sync.exclusive {
            val now = current()
            when {
                now == null -> repo.createServerAccount(account) { id -> credentials.save(id, c.appPassword) } != null
                now.type == AccountType.LOCAL -> repo.turnLocalIntoServer(now.id, account) { id -> credentials.save(id, c.appPassword) }
                else -> false
            }
        }
        if (ok) {
            sync.clearLast()
            scheduler.syncNow()
        }
        return ok
    }

    /** Logging in again to the same server and user: stores the new app password, then syncs. */
    suspend fun relogin(accountId: Long, c: LoginCredentials) {
        credentials.save(accountId, c.appPassword)
        repo.clearLoginIssues(accountId)
        sync.clearLast()
        scheduler.syncNow()
    }

    /**
     * Asks Nextcloud to delete an app password this app made but no longer needs (a login cancelled after the
     * browser approval). Failures are ignored: the password then stays listed in Nextcloud's Settings, Security.
     */
    suspend fun forgetUnused(c: LoginCredentials) {
        try {
            login.revokeAppPassword(c.server, c.loginName, c.appPassword)
        } catch (e: BackendException) {
            // nothing more to do
        }
    }

    /**
     * Changes the Notes app's settings on the server: the folder the notes live in ([notesPath]) and the ending
     * of new note files ([fileSuffix], ".md" or ".txt"). Nextcloud doesn't move notes: after a folder change the
     * server lists the new folder's notes, so the app reads the whole list again; notes of the old folder leave
     * this phone but stay on the server, in the old folder. That is why the folder can't change while changes
     * still wait to be sent.
     */
    suspend fun changeServerSettings(notesPath: String, fileSuffix: String): ServerSettingsOutcome {
        val a = current() ?: return ServerSettingsOutcome.Done
        if (a.type != AccountType.NEXTCLOUD) return ServerSettingsOutcome.Done
        val path = NotesRepository.normalizeFolder(notesPath)
        val folderChanges = path.isNotEmpty() && path != a.notesPath
        val suffixChanges = fileSuffix != a.fileSuffix
        if (!folderChanges && !suffixChanges) return ServerSettingsOutcome.Done
        if (folderChanges) {
            val waiting = repo.waiting(a.id).first().size
            if (waiting > 0) return ServerSettingsOutcome.ChangesWaiting(waiting)
        }
        val password = credentials.password(a.id)
        val url = a.serverUrl
        val user = a.userName
        if (password == null || url == null || user == null) return ServerSettingsOutcome.Failed(BackendException.Unauthorized())
        val info = try {
            NextcloudNotesApi(client, url, user, password)
                .updateSettings(path.takeIf { folderChanges }, fileSuffix.takeIf { suffixChanges })
        } catch (e: BackendException) {
            return ServerSettingsOutcome.Failed(e)
        }
        sync.exclusive {
            val now = current() ?: return@exclusive
            if (now.id != a.id) return@exclusive
            repo.updateAccount(
                now.copy(
                    notesPath = info.notesPath ?: path.ifEmpty { now.notesPath.orEmpty() },
                    fileSuffix = info.fileSuffix ?: fileSuffix,
                    // Another folder is another list: read it all again.
                    listEtag = if (folderChanges) null else now.listEtag,
                    lastModified = if (folderChanges) null else now.lastModified,
                    chunkCursor = if (folderChanges) null else now.chunkCursor,
                ),
            )
        }
        if (folderChanges) scheduler.syncNow()
        return ServerSettingsOutcome.Done
    }

    /** Step 1 of logging out: ask Nextcloud to delete the app password. */
    suspend fun revoke(): RevokeOutcome {
        val a = current() ?: return RevokeOutcome.Done
        if (a.type != AccountType.NEXTCLOUD) return RevokeOutcome.Done
        val password = credentials.password(a.id) ?: return RevokeOutcome.NoPassword
        val url = a.serverUrl ?: return RevokeOutcome.Done
        val user = a.userName ?: return RevokeOutcome.Done
        return try {
            when (login.revokeAppPassword(url, user, password)) {
                RevokeResult.Revoked, RevokeResult.AlreadyGone -> RevokeOutcome.Done
                RevokeResult.NotAnAppPassword -> RevokeOutcome.NotAnAppPassword
            }
        } catch (e: BackendException) {
            RevokeOutcome.Failed(e)
        }
    }

    /** Step 2 of logging out: the notes stay on this phone as local notes ([keepNotes]) or are removed from it. */
    suspend fun logOut(keepNotes: Boolean) {
        val a = current() ?: return
        sync.exclusive {
            if (keepNotes) repo.turnServerIntoLocal(a.id) else repo.removeAccount(a.id)
            credentials.remove(a.id)
        }
        a.serverUrl?.let(CertificateTrust::serverKey)?.let { certificates.forget(it) }
        sync.clearLast()
    }
}

/** How changing the notes folder or file ending on the server went. */
sealed interface ServerSettingsOutcome {
    data object Done : ServerSettingsOutcome
    /** The folder can't change while [count] changes still wait to be sent (they'd go to the wrong folder). */
    data class ChangesWaiting(val count: Int) : ServerSettingsOutcome
    data class Failed(val error: BackendException) : ServerSettingsOutcome
}

/** How asking Nextcloud to delete the app password went. */
sealed interface RevokeOutcome {
    data object Done : RevokeOutcome
    /** The stored password can't be read (restored backup): nothing to send. */
    data object NoPassword : RevokeOutcome
    /** It was the account's own password, which Nextcloud doesn't let an app delete. */
    data object NotAnAppPassword : RevokeOutcome
    data class Failed(val error: BackendException) : RevokeOutcome
}
