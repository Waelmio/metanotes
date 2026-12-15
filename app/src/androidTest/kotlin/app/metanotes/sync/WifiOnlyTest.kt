package app.metanotes.sync

import android.content.Context
import android.graphics.Bitmap
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.metanotes.data.AppSettings
import app.metanotes.data.Clock
import app.metanotes.data.NotesRepository
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.NoteState
import app.metanotes.data.db.NotesDatabase
import app.metanotes.pictures.MissingReason
import app.metanotes.pictures.PictureFiles
import app.metanotes.pictures.PictureResult
import app.metanotes.pictures.PictureStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** "Only on Wi-Fi": nothing is sent or loaded by itself without Wi-Fi, and it goes out once Wi-Fi is back. */
@RunWith(AndroidJUnit4::class)
class WifiOnlyTest {
    private lateinit var context: Context
    private lateinit var db: NotesDatabase
    private lateinit var repo: NotesRepository
    private lateinit var settings: AppSettings
    private lateinit var scheduler: SyncScheduler
    private lateinit var store: PictureStore
    private lateinit var dir: File
    private val server = MemoryBackend()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val onWifi = MutableStateFlow(false)
    private var accountId = 0L

    /** The real rule, with a network the test switches. */
    private inner class Rule : AutoNetwork {
        override suspend fun allowedNow() = !settings.syncWifiOnly.first() || onWifi.value
        override val allowed: Flow<Boolean> = combine(settings.syncWifiOnly, onWifi) { w, u -> !w || u }
        override suspend fun waitingNow() = !allowedNow()
    }

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, NotesDatabase::class.java).build()
        dir = File(context.cacheDir, "wifi-test-" + UUID.randomUUID()).apply { mkdirs() }
        settings = AppSettings(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "s.preferences_pb") })
        settings.setSyncWifiOnly(true)
        val clock = Clock { System.currentTimeMillis() }
        // A folder of its own: the clean-up deletes every file there it does not know, also the settings.
        val files = PictureFiles(File(dir, "pictures"))
        val sync = NotesSync(db, { server }, clock, { false }, pictureFiles = files)
        store = PictureStore(db, files, { server }, clock, Rule())
        scheduler = SyncScheduler(context, sync, db, settings, Rule(), scope, store)
        repo = NotesRepository(db, clock, syncRequests = scheduler)
        accountId = repo.createServerAccount(
            AccountEntity(type = AccountType.NEXTCLOUD, displayName = "alex@test", serverUrl = "https://test", userName = "alex", apiVersion = "1.4"),
        )!!
        server.put(1, "From the server", 100)
        WorkManager.getInstance(context).cancelUniqueWork(SyncScheduler.SOON)
        Unit
    }

    @After
    fun tearDown() {
        WorkManager.getInstance(context).cancelUniqueWork(SyncScheduler.SOON)
        WorkManager.getInstance(context).cancelUniqueWork(SyncScheduler.PERIODIC)
        scope.cancel()
        db.close()
        dir.deleteRecursively()
    }

    private suspend fun awaitWork(name: String, type: NetworkType) = withTimeout(10_000) {
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(name)
            .first { list -> list.any { it.constraints.requiredNetworkType == type && it.state != WorkInfo.State.CANCELLED } }
    }

    @Test
    fun anEditAndTheSyncAtOpeningWaitForWifi() = runBlocking {
        val id = repo.createNote(accountId, "", "")
        repo.saveContent(id, "Written on the bus")
        awaitWork(SyncScheduler.SOON, NetworkType.UNMETERED)
        assertEquals(SyncResult.WaitsForWifi, scheduler.run(fromWorker = false))
        assertTrue("nothing may reach the server", server.requests.isEmpty() && server.writes.isEmpty())
        assertEquals("kept on the phone, to be sent", NoteState.NEW, db.notes().get(id)!!.state)
        awaitWork(SyncScheduler.SOON, NetworkType.UNMETERED)
        // Wi-Fi is back: the same request now goes through.
        onWifi.value = true
        assertTrue(scheduler.run(fromWorker = true) is SyncResult.Done)
        assertEquals(listOf("POST"), server.writes)
        assertEquals(NoteState.SYNCED, db.notes().get(id)!!.state)
    }

    @Test
    fun syncNowAsksAndYesSyncsOnce() = runBlocking {
        scheduler.syncNow().join()
        assertTrue(scheduler.askWithoutWifi.value)
        assertTrue(server.requests.isEmpty())
        scheduler.answerWithoutWifi(false)
        delay(300)
        assertFalse(scheduler.askWithoutWifi.value)
        assertTrue(server.requests.isEmpty())
        scheduler.syncNow().join()
        scheduler.answerWithoutWifi(true)
        withTimeout(5_000) { while (db.notes().byRemoteId(accountId, "1") == null) delay(20) }
        // Only that once.
        assertEquals(SyncResult.WaitsForWifi, scheduler.run(fromWorker = false))
        // On Wi-Fi there is nothing to ask.
        onWifi.value = true
        scheduler.syncNow().join()
        assertFalse(scheduler.askWithoutWifi.value)
    }

    @Test
    fun aSyncStopsWhenTheWifiGoes() = runBlocking {
        onWifi.value = true
        val reached = CompletableDeferred<Unit>()
        server.onList = { reached.complete(Unit); awaitCancellation() }
        val run = async(Dispatchers.Default) { scheduler.run(fromWorker = false) }
        withTimeout(5_000) { reached.await() }
        onWifi.value = false
        assertEquals(SyncResult.WaitsForWifi, withTimeout(5_000) { run.await() })
        awaitWork(SyncScheduler.SOON, NetworkType.UNMETERED)
        // It can run again afterwards.
        server.onList = {}
        onWifi.value = true
        assertTrue(scheduler.run(fromWorker = false) is SyncResult.Done)
    }

    @Test
    fun switchingTheSettingChangesWhatWaits() = runBlocking {
        scheduler.start()
        awaitWork(SyncScheduler.PERIODIC, NetworkType.UNMETERED)
        scheduler.requestSoon()
        awaitWork(SyncScheduler.SOON, NetworkType.UNMETERED)
        settings.setSyncWifiOnly(false)
        awaitWork(SyncScheduler.SOON, NetworkType.CONNECTED)
        awaitWork(SyncScheduler.PERIODIC, NetworkType.CONNECTED)
        settings.setSyncWifiOnly(true)
        awaitWork(SyncScheduler.SOON, NetworkType.UNMETERED)
        Unit
    }

    @Test
    fun picturesLoadOnlyWhenTappedOrOnWifi() = runBlocking {
        val bytes = ByteArrayOutputStream().also { Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 90, it) }.toByteArray()
        for (name in listOf("a.png", "b.png")) server.files[1L to ".attachments.1/$name"] = bytes
        onWifi.value = true
        scheduler.run(fromWorker = false)
        onWifi.value = false
        val id = db.notes().byRemoteId(accountId, "1")!!.id
        assertEquals(PictureResult.Missing(MissingReason.WAITS_FOR_WIFI), store.get(id, ".attachments.1/a.png"))
        assertTrue(store.get(id, ".attachments.1/a.png", asked = true) is PictureResult.Ready)
        assertTrue("on the phone now", store.get(id, ".attachments.1/a.png") is PictureResult.Ready)
        assertEquals(PictureResult.Missing(MissingReason.WAITS_FOR_WIFI), store.get(id, ".attachments.1/b.png"))
        onWifi.value = true
        assertTrue(store.get(id, ".attachments.1/b.png") is PictureResult.Ready)
    }

    @Test
    fun allPicturesComeWithASyncOnlyWhenChosenAndOnWifi() = runBlocking {
        val bytes = ByteArrayOutputStream().also { Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 90, it) }.toByteArray()
        for (name in listOf("a.png", "b.png")) server.files[2L to ".attachments.2/$name"] = bytes
        server.put(2, "Holiday\n\n![](.attachments.2/gone.png)\n\n![](.attachments.2/a.png)\n\n![](https://example.org/x.png)\n\n![](.attachments.2/b.png)", 200)
        onWifi.value = true
        scheduler.run(fromWorker = false)
        assertEquals("off: nothing until a note is opened", 0, db.attachments().all(accountId).size)

        settings.setDownloadAllPictures(true)
        onWifi.value = false
        scheduler.run(fromWorker = false, anyNetwork = true) // "Sync once anyway": the notes, not all the pictures
        assertEquals(0, db.attachments().all(accountId).size)

        onWifi.value = true
        scheduler.run(fromWorker = false)
        assertEquals(setOf(".attachments.2/a.png", ".attachments.2/b.png"), db.attachments().all(accountId).map { it.target }.toSet())
        // Without Wi-Fi the note now shows them; another sync asks for none again, not even the missing one.
        val calls = server.fileCalls.size
        scheduler.run(fromWorker = false)
        assertEquals(calls, server.fileCalls.size)
        onWifi.value = false
        val id = db.notes().byRemoteId(accountId, "2")!!.id
        assertTrue(store.get(id, ".attachments.2/a.png") is PictureResult.Ready)
    }
}
