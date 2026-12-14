package app.metanotes.sync

import app.metanotes.backend.NextcloudNotesApi
import app.metanotes.backend.NotesBackend
import app.metanotes.backend.tasks.CalDavTasks
import app.metanotes.backend.tasks.TasksBackend
import app.metanotes.data.CredentialStore
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.OkHttpClient

/** Gives the backend for an account: null for a local account, or when its password can't be read. */
fun interface BackendProvider {
    suspend fun backendFor(account: AccountEntity): NotesBackend?
}

@Singleton
class AccountBackends @Inject constructor(
    private val client: OkHttpClient,
    private val credentials: CredentialStore,
) : BackendProvider, TasksBackendProvider {
    override suspend fun backendFor(account: AccountEntity): NotesBackend? = when (account.type) {
        AccountType.LOCAL -> null
        AccountType.NEXTCLOUD -> {
            val password = credentials.password(account.id)
            val url = account.serverUrl
            val user = account.userName
            if (password == null || url == null || user == null) null else NextcloudNotesApi(client, url, user, password)
        }
    }

    /** The account's CalDAV task lists, with the same login and the same trusted certificates as its notes. */
    override suspend fun tasksFor(account: AccountEntity): TasksBackend? = when (account.type) {
        AccountType.LOCAL -> null
        AccountType.NEXTCLOUD -> {
            val password = credentials.password(account.id)
            val url = account.serverUrl
            val user = account.userName
            if (password == null || url == null || user == null) null else CalDavTasks(client, url, user, password)
        }
    }
}
