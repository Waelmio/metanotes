package app.metanotes.account

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkManager
import app.metanotes.backend.NextcloudLogin
import app.metanotes.backend.NextcloudNotesApi
import app.metanotes.data.AppSettings
import app.metanotes.data.Clock
import app.metanotes.data.CredentialStore
import app.metanotes.data.NotesRepository
import app.metanotes.data.db.NotesDatabase
import app.metanotes.fakeserver.FakeNotesStore
import app.metanotes.fakeserver.FakeServer
import app.metanotes.pictures.PictureFiles
import app.metanotes.pictures.PictureStore
import app.metanotes.sync.AutoNetwork
import app.metanotes.sync.LocalNetwork
import app.metanotes.sync.NotesSync
import app.metanotes.sync.SyncScheduler
import app.metanotes.ui.login.LoginMode
import app.metanotes.ui.login.LoginProblem
import app.metanotes.ui.login.LoginStep
import app.metanotes.ui.login.LoginViewModel
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The login's pages against the fake Nextcloud: what a QR code does, and the notes folder asked for in the setup. */
@RunWith(AndroidJUnit4::class)
class LoginSetupTest {
    private val ca = FakeServer.testCa()
    private val store = FakeNotesStore().apply { seed() }
    private val server = FakeServer(store, ca = ca).apply { start() }
    private val trusted = HandshakeCertificates.Builder().addTrustedCertificate(ca.certificate).build()
    private val client = OkHttpClient.Builder().sslSocketFactory(trusted.sslSocketFactory(), trusted.trustManager).build()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dir = File(context.cacheDir, "login-test-" + UUID.randomUUID()).apply { mkdirs() }
    private val db = Room.inMemoryDatabaseBuilder(context, NotesDatabase::class.java).build()
    private val clock = Clock { System.currentTimeMillis() }
    private val repo = NotesRepository(db, clock)
    private val online = object : AutoNetwork {
        override suspend fun allowedNow() = true
        override val allowed: Flow<Boolean> = flowOf(true)
        override suspend fun waitingNow() = false
    }
    private val setup = run {
        fun prefs(name: String) = PreferenceDataStoreFactory.create(scope = scope) { File(dir, "$name.preferences_pb") }
        val backend = { a: app.metanotes.data.db.AccountEntity -> NextcloudNotesApi(client, a.serverUrl!!, a.userName!!, FakeServer.DEFAULT_PASSWORD) }
        val sync = NotesSync(db, { backend(it) }, clock, { false })
        val pictures = PictureStore(db, PictureFiles(File(dir, "pictures")), { backend(it) }, clock, online)
        val scheduler = SyncScheduler(context, sync, db, AppSettings(prefs("settings")), online, scope, pictures)
        val certificates = TrustedCertificates(prefs("certificates"))
        val login = NextcloudLogin(client)
        certificates to AccountSetup(repo, CredentialStore(prefs("credentials")), sync, scheduler, login, certificates, client)
    }

    @After fun tearDown() {
        WorkManager.getInstance(context).cancelUniqueWork(SyncScheduler.SOON)
        WorkManager.getInstance(context).cancelUniqueWork(SyncScheduler.PERIODIC)
        // The sync that Start began still uses the database: wait until it has stopped.
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
        server.close()
        dir.deleteRecursively()
    }

    private fun model(mode: LoginMode = LoginMode.NEW) =
        LoginViewModel(mode, setup.second, NextcloudLogin(client), setup.first, LocalNetwork(context), scope)

    private fun code(user: String = "alex", address: String = server.apiUrl) = "nc://login/user:$user&password:${FakeServer.DEFAULT_PASSWORD}&server:$address"

    private fun onScreen(test: suspend () -> Unit) = runBlocking { withContext(Dispatchers.Main) { test() } }

    private suspend fun waitUntil(what: String, condition: () -> Boolean) = try {
        withTimeout(10_000) { while (!condition()) delay(20) }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw AssertionError("Waited in vain: $what")
    }

    private suspend fun connected(): LoginViewModel = model().also { vm ->
        vm.showAppPassword()
        vm.qrCode(code())
        vm.logInWithPassword()
        waitUntil("connected (${vm.problem})") { vm.step == LoginStep.Connected }
    }

    @Test fun aCodeOnlyFillsInTheFields() = onScreen {
        val vm = model()
        vm.showAppPassword()
        vm.showScan()
        vm.qrCode(code(address = "https://wrong.example.org/cloud"))
        assertEquals(LoginStep.AppPassword, vm.step)
        assertEquals("https://wrong.example.org/cloud", vm.address)
        assertEquals("alex", vm.user)
        assertEquals(FakeServer.DEFAULT_PASSWORD, vm.password)
        assertTrue(vm.fromCode)
        assertFalse("nothing is sent yet", vm.busy)
        delay(300)
        assertEquals(LoginStep.AppPassword, vm.step)
        assertNull(vm.problem)

        // The address is changed by hand, then Log in.
        vm.address = server.apiUrl
        vm.logInWithPassword()
        waitUntil("connected") { vm.step == LoginStep.Connected }
        assertEquals(server.apiUrl, vm.connected!!.credentials.server)
    }

    @Test fun theFolderIsLeftAloneUnlessChanged() = onScreen {
        val vm = connected()
        assertEquals("Notes", vm.folder)
        vm.start()
        waitUntil("finished") { vm.finished }
        assertEquals("Notes", db.accounts().current()!!.notesPath)
        assertEquals("Notes", store.notesPath)
    }

    @Test fun anotherFolderIsSetOnTheServerBeforeTheFirstSync() = onScreen {
        val vm = connected()
        vm.folder = " Documents / My notes/"
        assertEquals("only Start changes it", "Notes", store.notesPath)
        vm.start()
        waitUntil("finished (${vm.problem})") { vm.finished }
        assertEquals("Documents/My notes", store.notesPath)
        assertEquals("Documents/My notes", db.accounts().current()!!.notesPath)
    }

    @Test fun aRefusedFolderMakesNoAccount() = onScreen {
        val vm = connected()
        vm.folder = "Elsewhere"
        store.locked = true
        vm.start()
        waitUntil("a problem") { vm.problem != null }
        assertTrue("${vm.problem}", vm.problem is LoginProblem.Folder)
        assertEquals(LoginStep.Connected, vm.step)
        assertFalse(vm.finished)
        assertNull(db.accounts().current())
        // It can be tried again.
        store.locked = false
        vm.start()
        waitUntil("finished") { vm.finished }
        assertEquals("Elsewhere", store.notesPath)
    }

    @Test fun aCodeWhenLoggingInAgainKeepsTheAccountsAddress() = onScreen {
        val first = connected()
        first.start()
        waitUntil("finished") { first.finished }
        val vm = model(LoginMode.RELOGIN)
        waitUntil("the account") { vm.account != null }
        vm.showAppPassword()
        vm.showScan()
        vm.qrCode(code(user = "sam"))
        assertTrue(vm.problem is LoginProblem.WrongAccount)
        assertEquals(LoginStep.Scan, vm.step)
        vm.qrCode(code(address = "https://inside.example.org"))
        assertEquals(LoginStep.AppPassword, vm.step)
        assertEquals(server.apiUrl, vm.address)
        vm.logInWithPassword()
        waitUntil("finished") { vm.finished }
    }
}
