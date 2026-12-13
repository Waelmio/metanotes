package app.metanotes.account

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.metanotes.backend.BackendException
import app.metanotes.backend.CertificateTrust
import app.metanotes.backend.NextcloudLogin
import app.metanotes.backend.NextcloudNotesApi
import app.metanotes.data.Clock
import app.metanotes.data.NotesRepository
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.NoteEntity
import app.metanotes.data.db.NoteState
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.SyncIssueKind
import app.metanotes.fakeserver.FakeLogins
import app.metanotes.fakeserver.FakeNotesStore
import app.metanotes.fakeserver.FakeServer
import app.metanotes.sync.NotesSync
import app.metanotes.sync.SyncFailure
import app.metanotes.sync.SyncResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.tls.HandshakeCertificates
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Step 6 on the phone, against the fake Nextcloud running inside the test over HTTPS: notes kept on the phone
 * uploaded when connecting, logging out keeping or removing the notes, logging in again after the app password
 * was revoked, and the certificate rule on Android's own TLS code.
 */
@RunWith(AndroidJUnit4::class)
class LoginPhoneTest {
    private val ca = FakeServer.testCa()
    private val store = FakeNotesStore().apply { seed() }
    private val server = FakeServer(store, ca = ca, selfSigned = FakeServer.selfSigned("A") to FakeServer.selfSigned("B")).apply { start() }
    private val trusted = HandshakeCertificates.Builder().addTrustedCertificate(ca.certificate).build()
    private val client = OkHttpClient.Builder().sslSocketFactory(trusted.sslSocketFactory(), trusted.trustManager).build()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, NotesDatabase::class.java).build()
    private val repo = NotesRepository(db, Clock { System.currentTimeMillis() })
    private var password = FakeServer.DEFAULT_PASSWORD
    private val sync = NotesSync(db, { a -> if (a.type == AccountType.LOCAL) null else NextcloudNotesApi(client, a.serverUrl!!, a.userName!!, password) }, Clock { System.currentTimeMillis() }, { false })

    @After fun tearDown() {
        db.close()
        server.close()
    }

    private fun nextcloudAccount() = AccountEntity(type = AccountType.NEXTCLOUD, displayName = "alex@fake", serverUrl = server.apiUrl, userName = "alex", apiVersion = "1.4")

    private suspend fun accountId() = db.accounts().current()!!.id

    private suspend fun phoneIds(): List<Long> = repo.summaries(accountId()).first().map { it.id }

    private suspend fun phoneTexts(): List<String> =
        repo.summaries(accountId()).first().map { repo.note(it.id)!!.content }

    @Test fun notesKeptOnThePhoneAreUploadedWhenConnecting() = runBlocking {
        val local = repo.createLocalAccount()
        repo.createNote(local, "Recipes", "Pancakes\n\nFlour, milk, eggs\n")
        repo.createNote(local, "", "Packing list\n- [ ] Passport\n")
        repo.createNote(local, "", "") // empty: not counted, not sent
        assertEquals(2, repo.notesWithText(local))
        val before = store.all().size

        var stored: Long? = null
        assertTrue(repo.turnLocalIntoServer(local, nextcloudAccount()) { stored = it })
        assertEquals(local, stored)
        val a = db.accounts().current()!!
        assertEquals(AccountType.NEXTCLOUD, a.type)
        assertEquals(local, a.id)

        assertTrue(sync.sync() is SyncResult.Done)
        // The server has its own notes plus the two uploaded ones (in their folder); the phone has all of them.
        assertEquals(before + 2, store.all().size)
        val pancakes = store.all().single { it.content.startsWith("Pancakes") }
        assertEquals("Recipes", pancakes.category)
        val texts = phoneTexts()
        for (n in store.all().filter { !it.error }) assertTrue(n.title, n.content in texts)
        // Nothing waits any more, except the empty note (never sent).
        assertEquals(emptyList<Long>(), db.notes().toSend(a.id).filter { repo.note(it)!!.content.isNotEmpty() })
        // Only a local set can be turned into a server one.
        assertFalse(repo.turnLocalIntoServer(a.id, nextcloudAccount()) {})
    }

    @Test fun logOutKeepingTheNotesMakesThemLocal() = runBlocking {
        repo.createServerAccount(nextcloudAccount())
        assertTrue(sync.sync() is SyncResult.Done)
        val id = accountId()
        // A change not sent yet, a read-only note and a conflict copy.
        val shop = db.notes().byRemoteId(id, "2")!!
        repo.saveContent(shop.id, "Shopping list\n\n- [ ] Milk (not sent)\n")
        val copy = db.notes().insert(NoteEntity(accountId = id, title = "Copy", content = "My version", modified = 1, state = NoteState.CONFLICT_COPY, conflictOf = shop.id))
        assertTrue(phoneIds().any { repo.note(it)!!.readOnly }) // the shared lemon cake
        val serverBefore = store.all().map { it.content }

        repo.turnServerIntoLocal(id)
        val a = db.accounts().current()!!
        assertEquals(AccountType.LOCAL, a.type)
        assertNull(a.serverUrl)
        assertEquals("Shopping list\n\n- [ ] Milk (not sent)\n", repo.note(shop.id)!!.content)
        assertTrue(db.notes().remoteRefs(id).isEmpty())
        val copyNow = repo.note(copy)!!
        assertEquals(NoteState.SYNCED, copyNow.state)
        assertNull(copyNow.conflictOf)
        assertTrue(phoneIds().none { repo.note(it)!!.readOnly || repo.note(it)!!.state != NoteState.SYNCED })
        assertTrue(db.issues().all(id).isEmpty())
        // From now on nothing goes to the server.
        assertEquals(SyncResult.NoServer, sync.sync())
        assertEquals(serverBefore, store.all().map { it.content })
    }

    @Test fun logOutRemovingTheNotes() = runBlocking {
        repo.createServerAccount(nextcloudAccount())
        sync.sync()
        val id = accountId()
        repo.removeAccount(id)
        assertNull(db.accounts().current())
        assertTrue(db.notes().remoteRefs(id).isEmpty())
        assertEquals(6, store.all().size) // the server keeps its notes
    }

    @Test fun logInAgainAfterTheAppPasswordWasRevoked() = runBlocking {
        repo.createServerAccount(nextcloudAccount())
        assertTrue(sync.sync() is SyncResult.Done)
        val id = accountId()
        server.logins.revoke(FakeServer.DEFAULT_PASSWORD)
        assertEquals(SyncFailure.LOGIN, (sync.sync() as SyncResult.Failed).reason)
        assertEquals(listOf(SyncIssueKind.LOGIN_REVOKED), db.issues().all(id).map { it.kind })

        // The browser login, approved on the fake server's page, gives a new app password.
        val login = NextcloudLogin(client)
        val flow = login.start(server.apiUrl)
        val token = flow.loginUrl.substringAfterLast('/')
        client.newCall(
            Request.Builder().url(server.apiUrl + "/login/v2/grant")
                .post(FormBody.Builder().add("token", token).add("user", "alex").add("password", FakeLogins.DEFAULT_WEB_PASSWORD).build()).build(),
        ).execute().close()
        val c = login.poll(flow)!!
        password = c.appPassword
        repo.clearLoginIssues(id)
        assertTrue(db.issues().all(id).isEmpty())
        assertTrue(sync.sync().let { it is SyncResult.Done || it == SyncResult.NothingNew })

        // Log out: the app password is deleted on the server and stops working.
        login.revokeAppPassword(server.apiUrl, "alex", c.appPassword)
        assertEquals(SyncFailure.LOGIN, (sync.sync() as SyncResult.Failed).reason)
    }

    /**
     * The certificate rule with Android's own TLS code (Conscrypt) and network security setting: the in-test
     * server's authority is not trusted by the app, so its certificate must be approved by fingerprint first; a
     * changed self-signed certificate is refused and says what was approved before.
     */
    @Test fun certificateApprovalOnAndroidsOwnTls() = runBlocking {
        val approvals = mutableMapOf<String, String>()
        val trust = CertificateTrust({ approvals[it] }) // the platform's normal check: built-in authorities (and, in debug, the PC's fake CA)
        val phoneClient = trust.applyTo(OkHttpClient.Builder()).build()
        val api = NextcloudNotesApi(phoneClient, server.selfSignedUrl, "alex", FakeServer.DEFAULT_PASSWORD)
        val e = try {
            api.checkServer()
            null
        } catch (e: BackendException.Untrusted) {
            e
        }
        assertNotNull("refused", e)
        val refused = e!!.refused ?: trust.lastRefused(CertificateTrust.serverKey(server.selfSignedUrl)!!)!!
        assertEquals(server.fingerprint(server.selfSignedCertificates!!.first), refused.certificate.sha256)
        approvals[refused.server!!] = refused.certificate.sha256
        api.checkServer()

        // The approval withdrawn (log out, a cancelled login): the open connection is not used any more.
        approvals.remove(refused.server!!)
        for (attempt in listOf("open connection", "new connection")) {
            val e = runCatching { api.checkServer() }.exceptionOrNull()
            assertTrue("$attempt: $e ${e?.cause}", e is BackendException.Untrusted)
        }
        approvals[refused.server!!] = refused.certificate.sha256
        api.checkServer()

        server.switchSelfSigned()
        val changed = try {
            api.checkServer()
            null
        } catch (e: BackendException.Untrusted) {
            e
        }
        assertNotNull("refused after the change", changed)
        val again = changed!!.refused ?: trust.lastRefused(refused.server!!)!!
        assertEquals(refused.certificate.sha256, again.approvedBefore)
    }
}
