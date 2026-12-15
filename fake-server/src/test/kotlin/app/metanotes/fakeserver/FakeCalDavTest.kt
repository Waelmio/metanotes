package app.metanotes.fakeserver

import app.metanotes.backend.BackendException
import app.metanotes.backend.tasks.CalDavTasks
import app.metanotes.backend.tasks.CreateResult
import app.metanotes.backend.tasks.TaskDeleteResult
import app.metanotes.backend.tasks.TaskUpdateResult
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates

/** The app's CalDAV client (dav4jvm) against the fake server's CalDAV, over HTTPS: the two must agree. */
class FakeCalDavTest {
    private val notes = FakeNotesStore().apply { seed() }
    private val tasks = FakeTasksStore(ZoneId.of("Europe/Paris")) { LocalDate.of(2026, 12, 14) }.apply { seed() }
    private val ca = FakeServer.testCa()
    private val server = FakeServer(notes, tasks, ca = ca).apply { start() }
    private val client = HandshakeCertificates.Builder().addTrustedCertificate(ca.certificate).build().let {
        OkHttpClient.Builder().sslSocketFactory(it.sslSocketFactory(), it.trustManager).build()
    }
    private val dav = CalDavTasks(client, server.apiUrl, FakeServer.DEFAULT_USER, FakeServer.DEFAULT_PASSWORD)
    private val home = "/remote.php/dav/calendars/alex/home/"

    @AfterTest fun stop() {
        dav.close()
        server.close()
    }

    @Test fun findsTheListsAndWhatTheyTake() = runBlocking {
        val lists = dav.lists()
        // The scheduling inbox and the trash bin are not calendars.
        assertEquals(listOf("Inbox", "Home", "Work", "Groceries", "Personal", "Club (shared, read-only)"), lists.sortedBy { it.order }.map { it.name })
        val home = lists.single { it.name == "Home" }
        assertEquals(this@FakeCalDavTest.home, home.href)
        assertEquals("#2F5BEA", home.color)
        assertTrue(home.writable)
        assertTrue(home.takesTasks)
        assertNotNull(home.syncToken)
        assertNotNull(home.ctag)
        assertFalse(lists.single { it.name == "Personal" }.takesTasks)
        assertFalse(lists.single { it.name.startsWith("Club") }.writable)
        // Asked again on the same client: the calendar home is found once.
        assertEquals(6, dav.lists().size)
    }

    @Test fun fullListThenFetchGivesTheExactText() = runBlocking {
        val all = dav.changes(home, null)
        assertTrue(all.full)
        assertEquals(tasks.objects("home").size, all.changed.size)
        assertTrue(all.changed.all { it.etag != null })
        val fetched = dav.fetch(home, all.changed.map { it.href })
        assertEquals(all.changed.size, fetched.size)
        for (t in fetched) {
            val o = tasks.get("home", t.href.substringAfterLast('/'))!!
            // Byte for byte, except line ends: XML turns CRLF into LF inside a REPORT answer (Nextcloud's too).
            assertEquals(o.ics.replace("\r\n", "\n"), t.ics, "same text")
            assertEquals(o.etag, t.etag)
        }
        // Only tasks: the events-only calendar lists none, and a missing href is left out of a fetch.
        assertEquals(0, dav.changes("/remote.php/dav/calendars/alex/personal/", null).changed.size)
        assertEquals(1, dav.fetch(home, listOf(home + "bike-brake.ics", home + "nothing-here.ics")).size)
    }

    @Test fun writesNeedTheRightVersion() = runBlocking {
        val bike = dav.fetch(home, listOf(home + "bike-brake.ics")).single()
        val changed = bike.ics.replace("SUMMARY:Fix the bike brake", "SUMMARY:Fix both bike brakes")
        val saved = assertIs<TaskUpdateResult.Saved>(dav.update(bike.href, changed, bike.etag!!))
        assertEquals(changed, tasks.get("home", "bike-brake.ics")!!.ics)
        assertEquals(tasks.get("home", "bike-brake.ics")!!.etag, saved.etag)
        // The old version again: refused, nothing written.
        assertEquals(TaskUpdateResult.Conflict, dav.update(bike.href, bike.ics, bike.etag!!))
        assertEquals(changed, tasks.get("home", "bike-brake.ics")!!.ics)
        // Gone on the server: an If-Match on a missing task is a conflict too (as on Nextcloud); the sync then finds it gone.
        tasks.delete("home", "kettle.ics", null)
        assertEquals(TaskUpdateResult.Conflict, dav.update(home + "kettle.ics", bike.ics, "x"))

        val ics = FakeIcs.calendar(FakeIcs.todo("new-one", "SUMMARY:A new task"))
        val created = assertIs<CreateResult.Created>(dav.create(home, "new-one.ics", ics))
        assertEquals(home + "new-one.ics", created.href)
        assertEquals(tasks.get("home", "new-one.ics")!!.etag, created.etag)
        // The same name again: taken, nothing overwritten.
        assertIs<CreateResult.Taken>(dav.create(home, "new-one.ics", ics.replace("A new task", "Other")))
        assertEquals(ics, tasks.get("home", "new-one.ics")!!.ics)

        assertEquals(TaskDeleteResult.Changed, dav.delete(home + "new-one.ics", "old-etag"))
        assertEquals(TaskDeleteResult.Deleted, dav.delete(home + "new-one.ics", created.etag))
        assertEquals(TaskDeleteResult.Gone, dav.delete(home + "new-one.ics", created.etag))
        assertNull(tasks.get("home", "new-one.ics"))
    }

    @Test fun onlyWhatChangedSinceTheToken() = runBlocking {
        val token = dav.lists().single { it.name == "Home" }.syncToken
        tasks.setSummary("home", "grandma.ics", "Call grandma and grandpa")
        tasks.delete("home", "kettle.ics", null)
        val added = tasks.addTask("home", "From the web")!!
        val delta = dav.changes(home, token)
        assertFalse(delta.full)
        assertEquals(setOf(home + "grandma.ics", home + added), delta.changed.map { it.href }.toSet())
        assertEquals(listOf(home + "kettle.ics"), delta.removed)
        assertEquals(tasks.list("home")!!.syncToken, delta.syncToken)
        // Nothing since the new token.
        val none = dav.changes(home, delta.syncToken)
        assertTrue(none.changed.isEmpty() && none.removed.isEmpty())
        // A token the server forgot: the whole list instead.
        tasks.tokensExpired = true
        val again = dav.changes(home, delta.syncToken)
        assertTrue(again.full)
        assertEquals(tasks.objects("home").size, again.changed.size)
    }

    @Test fun refusalsBecomeTheAppsKinds() = runBlocking {
        val club = "/remote.php/dav/calendars/alex/shared/"
        val chairs = dav.fetch(club, listOf(club + "club-chairs.ics")).single()
        assertFailsWith<BackendException.NotWritable> { dav.update(chairs.href, chairs.ics, chairs.etag!!) }
        // A task can't go into an events-only calendar.
        assertFailsWith<BackendException.NotWritable> {
            dav.create("/remote.php/dav/calendars/alex/personal/", "t.ics", FakeIcs.calendar(FakeIcs.todo("t", "SUMMARY:x")))
        }
        notes.locked = true
        assertFailsWith<BackendException.Locked> { dav.changes(home, null) }
        notes.locked = false
        notes.revoked = true
        assertFailsWith<BackendException.Unauthorized> { dav.changes(home, null) }
        notes.revoked = false
        val wrong = CalDavTasks(client, server.apiUrl, FakeServer.DEFAULT_USER, "wrong")
        assertFailsWith<BackendException.Unauthorized> { wrong.lists() }
        wrong.close()
        val nobody = CalDavTasks(client, "https://127.0.0.1:1", "a", "b")
        assertFailsWith<BackendException.Unreachable> { nobody.lists() }
        nobody.close()
    }

    @Test fun makesChangesAndDeletesLists() = runBlocking {
        val made = dav.createList("Garden & Bikes, été", "#C2410C", 7)
        assertEquals("/remote.php/dav/calendars/alex/garden-bikes-ete/", made.href)
        assertEquals("Garden & Bikes, été", made.name)
        assertEquals("#C2410C", made.color)
        assertEquals(7, made.order)
        assertTrue(made.takesTasks && made.writable)
        assertNull(made.sharedBy)
        // Only tasks go in: the server knows it as a task list.
        assertEquals(setOf("VTODO"), tasks.list("garden-bikes-ete")!!.components)
        // The same name again gets another address.
        val twin = dav.createList("Garden & Bikes, été", null, null)
        assertEquals("/remote.php/dav/calendars/alex/garden-bikes-ete-2/", twin.href)
        // A task goes in, then rename, recolour, reorder: only what is given changes.
        assertIs<CreateResult.Created>(dav.create(made.href, "t.ics", FakeIcs.calendar(FakeIcs.todo("t", "SUMMARY:Rake"))))
        dav.updateList(made.href, name = "Garden")
        dav.updateList(made.href, color = "#2E7D32", order = 2)
        val now = dav.lists().single { it.href == made.href }
        assertEquals("Garden", now.name)
        assertEquals("#2E7D32", now.color)
        assertEquals(2, now.order)
        // Delete: gone from the lists, kept in the trash like Nextcloud's.
        dav.deleteList(made.href)
        assertTrue(dav.lists().none { it.href == made.href })
        assertEquals("Garden", tasks.trash.single().name)
        assertEquals(1, tasks.trash.single().objects.size)
        assertFailsWith<BackendException.NotFound> { dav.deleteList(made.href) }
    }

    @Test fun sharedListsSayWhoseTheyAre() = runBlocking {
        val club = dav.lists().single { it.name.startsWith("Club") }
        assertEquals("Sam", club.sharedBy)
        assertNull(dav.lists().single { it.name == "Home" }.sharedBy)
        // Sam's list: its name is Sam's to change, and it can't be deleted from here.
        assertFailsWith<BackendException.NotWritable> { dav.updateList(club.href, name = "Mine now") }
        assertFailsWith<BackendException.NotWritable> { dav.deleteList(club.href) }
        assertEquals("Club (shared, read-only)", tasks.list("shared")!!.name)
    }

    @Test fun slugsFromNames() {
        assertEquals("work", CalDavTasks.slug("Work"))
        assertEquals("ete-a-la-plage", CalDavTasks.slug("  Été à la plage!! "))
        assertEquals("list", CalDavTasks.slug("😀"))
    }
}
