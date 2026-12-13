package app.metanotes.backend

import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate

class NextcloudNotesApiTest {
    private lateinit var server: MockWebServer
    private val client = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()

    @BeforeTest fun start() {
        server = MockWebServer()
        server.start()
    }

    @AfterTest fun stop() = server.close()

    private fun api(base: String = server.url("/").toString()) = NextcloudNotesApi(client, base, "alex", "pässword")

    private fun answer(code: Int = 200, body: String = "", vararg headers: Pair<String, String>) {
        val b = MockResponse.Builder().code(code).body(body)
        for ((k, v) in headers) b.addHeader(k, v)
        server.enqueue(b.build())
    }

    private val versions = "X-Notes-API-Versions" to "0.2, 1.3, 1.4"

    // ---- pictures (attachments, API 1.4) ----

    @Test fun picturesNeedApi14() {
        assertTrue(ServerInfo("1.4", null, null).picturesSupported)
        assertTrue(ServerInfo.supportsPictures("1.10"))
        assertFalse(ServerInfo.supportsPictures("1.3"))
        assertFalse(ServerInfo.supportsPictures(null))
        assertFalse(ServerInfo.supportsPictures("garbage"))
    }

    @Test fun uploadSendsTheFileAsMultipartAndReturnsTheServersPath() = runBlocking {
        val file = kotlin.io.path.createTempFile("pic", ".jpg").toFile().apply { writeBytes(ByteArray(200_000) { (it % 251).toByte() }) }
        answer(200, """{"filename":".attachments.12/IMG_1 (1).jpg"}""", versions)
        val seen = mutableListOf<Long>()
        val path = api().uploadAttachment("12", "IMG_1.jpg", "image/jpeg", file) { sent, total ->
            assertEquals(200_000L, total)
            seen += sent
        }
        assertEquals(".attachments.12/IMG_1 (1).jpg", path)
        assertEquals(200_000L, seen.last())
        assertTrue(seen.size > 2, "progress is told in pieces")
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/index.php/apps/notes/api/v1/attachment/12", req.url.encodedPath)
        assertTrue(req.headers["Content-Type"]!!.startsWith("multipart/form-data; boundary="))
        val body = req.body!!.toByteArray()
        val text = String(body, Charsets.ISO_8859_1)
        assertTrue(text.contains("Content-Disposition: form-data; name=\"file\"; filename=\"IMG_1.jpg\""))
        assertTrue(text.contains("Content-Type: image/jpeg"))
        assertTrue(body.size > 200_000)
        file.delete()
        Unit
    }

    @Test fun uploadFailures() = runBlocking {
        val file = kotlin.io.path.createTempFile("pic", ".png").toFile().apply { writeBytes(byteArrayOf(1, 2, 3)) }
        answer(404, """{"message":"Note not found"}""", versions)
        assertFailsWith<BackendException.NotFound> { api().uploadAttachment("9", "a.png", "image/png", file) }
        answer(405, "", versions)
        assertFailsWith<BackendException.Unsupported> { api().uploadAttachment("9", "a.png", "image/png", file) }
        answer(400, """{"message":"Invalid file name"}""", versions)
        assertFailsWith<BackendException.BadAnswer> { api().uploadAttachment("9", "a.png", "image/png", file) }
        answer(200, """{"something":"else"}""", versions)
        assertFailsWith<BackendException.BadAnswer> { api().uploadAttachment("9", "a.png", "image/png", file) }
        file.delete()
        Unit
    }

    @Test fun downloadAsksWithThePathAndWritesTheBytes() = runBlocking {
        val bytes = ByteArray(5000) { it.toByte() }
        server.enqueue(MockResponse.Builder().code(200).body(okio.Buffer().write(bytes)).addHeader("Content-Type", "image/png").build())
        val out = java.io.ByteArrayOutputStream()
        api().downloadAttachment("12", ".attachments.12/a b.png", out)
        assertTrue(bytes.contentEquals(out.toByteArray()))
        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("/index.php/apps/notes/api/v1/attachment/12", req.url.encodedPath)
        assertEquals(".attachments.12/a b.png", req.url.queryParameter("path"))
        answer(404, """{"message":"x"}""", versions)
        assertFailsWith<BackendException.NotFound> { api().downloadAttachment("12", "gone.png", java.io.ByteArrayOutputStream()) }
        answer(401, "", versions)
        assertFailsWith<BackendException.Unauthorized> { api().downloadAttachment("12", "a.png", java.io.ByteArrayOutputStream()) }
        Unit
    }

    @Test fun deleteAttachmentAnswers() = runBlocking {
        answer(200, "[]", versions)
        assertEquals(AttachmentDeleteResult.Deleted, api().deleteAttachment("3", ".attachments.3/x.jpg"))
        val req = server.takeRequest()
        assertEquals("DELETE", req.method)
        assertEquals(".attachments.3/x.jpg", req.url.queryParameter("path"))
        answer(404, "{}", versions)
        assertEquals(AttachmentDeleteResult.Gone, api().deleteAttachment("3", "x.jpg"))
        answer(405, "", versions)
        assertEquals(AttachmentDeleteResult.NotSupported, api().deleteAttachment("3", "x.jpg"))
        answer(403, "{}", versions)
        assertFailsWith<BackendException.NotWritable> { api().deleteAttachment("3", "x.jpg") }
        Unit
    }

    // ---- server check ----

    @Test fun checkServerTakesHighestVersionAndReadsSettings() = runBlocking {
        answer(200, """{"notesPath":"Notizen","fileSuffix":".txt","noteMode":"rich","somethingNew":1}""", versions)
        val info = api().checkServer()
        assertEquals(ServerInfo("1.4", "Notizen", ".txt"), info)
        val req = server.takeRequest()
        assertEquals("/index.php/apps/notes/api/v1/settings", req.url.encodedPath)
        // User name and password are sent as UTF-8 (Basic login), never in the address.
        assertEquals(okhttp3.Credentials.basic("alex", "pässword", Charsets.UTF_8), req.headers["Authorization"])
        assertEquals("application/json", req.headers["Accept"])
    }

    @Test fun updateSettingsSendsOnlyWhatChanged() = runBlocking {
        answer(200, """{"notesPath":"Notizen/Privat","fileSuffix":".md","noteMode":"rich"}""", versions)
        val info = api().updateSettings(notesPath = "Notizen/Privat")
        assertEquals(ServerInfo("1.4", "Notizen/Privat", ".md"), info)
        val req = server.takeRequest()
        assertEquals("PUT", req.method)
        assertEquals("/index.php/apps/notes/api/v1/settings", req.url.encodedPath)
        assertEquals("""{"notesPath":"Notizen/Privat"}""", req.body?.utf8())
        answer(401, "{}", versions)
        assertFailsWith<BackendException.Unauthorized> { api().updateSettings(fileSuffix = ".txt") }
        Unit
    }

    @Test fun serverInASubFolder() = runBlocking {
        answer(200, "{}", versions)
        api(server.url("/nextcloud/").toString()).checkServer()
        assertEquals("/nextcloud/index.php/apps/notes/api/v1/settings", server.takeRequest().url.encodedPath)
    }

    @Test fun oldNotesAppIsRefused() = runBlocking {
        answer(400, """{"message":"Not supported"}""", "X-Notes-API-Versions" to "0.2, 1.1")
        val e = assertFailsWith<BackendException.TooOld> { api().checkServer() }
        assertEquals("0.2, 1.1", e.offered)
    }

    @Test fun noNotesApp() = runBlocking {
        answer(404, "<html>Page not found</html>")
        assertFailsWith<BackendException.NoNotesApp> { api().checkServer() }
        Unit
    }

    @Test fun wrongPassword() = runBlocking {
        answer(401, """{"message":"Current user is not logged in"}""")
        assertFailsWith<BackendException.Unauthorized> { api().checkServer() }
        Unit
    }

    @Test fun versionChoice() {
        assertEquals("1.4", NextcloudNotesApi.chooseVersion("0.2, 1.3, 1.4"))
        assertEquals("1.2", NextcloudNotesApi.chooseVersion("1.2"))
        assertEquals("1.10", NextcloudNotesApi.chooseVersion("1.9,1.10"))
        assertNull(NextcloudNotesApi.chooseVersion("0.2, 1.1"))
        assertNull(NextcloudNotesApi.chooseVersion("0.2"))
        assertNull(NextcloudNotesApi.chooseVersion("2.0"))
        assertNull(NextcloudNotesApi.chooseVersion(""))
    }

    // ---- list ----

    private val twoNotes = """[
        {"id":7,"etag":"e7","readonly":false,"content":"# Hi\nthere","title":"Hi","category":"Work/Clients","favorite":true,"modified":1765600000,"error":false,"internalPath":"/x","isShared":false},
        {"id":9}
    ]"""

    @Test fun listReadsFullAndUnchangedNotes() = runBlocking {
        answer(
            200, twoNotes, versions,
            "ETag" to "\"list-1\"",
            "Last-Modified" to "Sat, 13 Dec 2025 04:26:40 GMT",
        )
        val page = api().listNotes(ListRequest())
        assertFalse(page.notModified)
        assertTrue(page.isLast)
        assertEquals("\"list-1\"", page.listEtag)
        assertEquals(1765600000L, page.lastModified)
        assertEquals(
            listOf(
                ListedNote.Full(RemoteNote("7", "e7", "Hi", "# Hi\nthere", "Work/Clients", true, 1765600000_000L, readOnly = false)),
                ListedNote.Unchanged("9"),
            ),
            page.notes,
        )
        val req = server.takeRequest()
        assertEquals("/index.php/apps/notes/api/v1/notes", req.url.encodedPath)
        assertEquals("100", req.url.queryParameter("chunkSize"))
        assertNull(req.url.queryParameter("pruneBefore"))
        assertNull(req.url.queryParameter("chunkCursor"))
        assertNull(req.headers["If-None-Match"])
    }

    @Test fun listSendsEtagAndPruneBeforeAndGetsNothingChanged() = runBlocking {
        answer(304, "", versions)
        val page = api().listNotes(ListRequest(listEtag = "\"list-1\"", since = 1765600000))
        assertTrue(page.notModified)
        assertTrue(page.notes.isEmpty())
        assertEquals("\"list-1\"", page.listEtag)
        assertEquals(1765600000L, page.lastModified)
        val req = server.takeRequest()
        assertEquals("\"list-1\"", req.headers["If-None-Match"])
        assertEquals("1765600000", req.url.queryParameter("pruneBefore"))
    }

    @Test fun chunks() = runBlocking {
        answer(200, """[{"id":1,"etag":"a","content":"one","title":"one","category":"","favorite":false,"modified":10,"readonly":false,"error":false}]""",
            versions, "X-Notes-Chunk-Cursor" to "cur-2", "X-Notes-Chunk-Pending" to "1", "ETag" to "\"c1\"")
        answer(200, """[{"id":2,"etag":"b","content":"two","title":"two","category":"","favorite":false,"modified":11,"readonly":false,"error":false},{"id":1}]""",
            versions, "ETag" to "\"c2\"", "Last-Modified" to "Thu, 01 Jan 1970 00:00:11 GMT")
        val a = api()
        val first = a.listNotes(ListRequest(listEtag = "\"old\"", since = 5, chunkSize = 1))
        assertEquals("cur-2", first.nextCursor)
        assertFalse(first.isLast)
        val second = a.listNotes(ListRequest(listEtag = "\"old\"", since = 5, chunkCursor = first.nextCursor, chunkSize = 1))
        assertTrue(second.isLast)
        assertEquals(listOf("2", "1"), second.notes.map { it.remoteId })
        assertEquals(11L, second.lastModified)
        val r1 = server.takeRequest()
        val r2 = server.takeRequest()
        assertEquals("\"old\"", r1.headers["If-None-Match"])
        assertNull(r2.headers["If-None-Match"], "a later piece never asks 'changed since'")
        assertEquals("cur-2", r2.url.queryParameter("chunkCursor"))
        assertEquals("5", r2.url.queryParameter("pruneBefore"))
        assertEquals("1", r2.url.queryParameter("chunkSize"))
    }

    @Test fun readOnlyAndErrorNotes() = runBlocking {
        answer(200, """[
            {"id":1,"etag":"a","readonly":true,"content":"shared","title":"Shared","category":"Recipes","favorite":false,"modified":1,"error":false},
            {"id":2,"etag":"b","readonly":true,"content":"Can't read file","title":"Broken","category":"","favorite":false,"modified":2,"error":true,"errorType":"X"},
            {"id":3,"etag":"c","content":"","title":"Old","category":"","favorite":false,"modified":3,"error":true}
        ]""", versions)
        val notes = api().listNotes(ListRequest()).notes.map { (it as ListedNote.Full).note }
        assertTrue(notes[0].readOnly)
        assertFalse(notes[0].error)
        assertEquals("shared", notes[0].content)
        assertTrue(notes[1].error)
        assertTrue(notes[1].readOnly)
        assertEquals("", notes[1].content, "an error note's text is never taken as the note")
        assertEquals("Can't read file", notes[1].errorMessage)
        assertEquals("The server could not read this note.", notes[2].errorMessage, "an empty message gets a default")
    }

    @Test fun lastModifiedAsNumber() = runBlocking {
        answer(200, "[]", versions, "Last-Modified" to "1765600000")
        assertEquals(1765600000L, api().listNotes(ListRequest()).lastModified)
    }

    @Test fun errorsBecomeKinds() = runBlocking {
        answer(401)
        assertFailsWith<BackendException.Unauthorized> { api().listNotes(ListRequest()) }
        answer(423, """{"message":"locked"}""", versions)
        assertFailsWith<BackendException.Locked> { api().listNotes(ListRequest()) }
        answer(500, "Internal Server Error", versions)
        assertEquals(500, assertFailsWith<BackendException.BadAnswer> { api().listNotes(ListRequest()) }.code)
        answer(200, "<html>login page</html>", versions)
        assertFailsWith<BackendException.BadAnswer> { api().listNotes(ListRequest()) }
        answer(200, """{"not":"a list"}""", versions)
        assertFailsWith<BackendException.BadAnswer> { api().listNotes(ListRequest()) }
        answer(200, """[{"id":"x","content":"a"}]""", versions)
        assertFailsWith<BackendException.BadAnswer> { api().listNotes(ListRequest()) }
        Unit
    }

    // ---- one note ----

    @Test fun fetchOne() = runBlocking {
        answer(200, """{"id":42,"etag":"z","readonly":false,"content":"text\r\nwith CRLF 😀","title":"text","category":"","favorite":false,"modified":100,"error":false}""",
            versions, "ETag" to "\"z\"")
        val n = api().fetchNote("42")
        assertEquals("text\r\nwith CRLF 😀", n.content)
        assertEquals(100_000L, n.modified)
        assertEquals("/index.php/apps/notes/api/v1/notes/42", server.takeRequest().url.encodedPath)
        answer(404, """{"message":"Note not found"}""", versions)
        assertFailsWith<BackendException.NotFound> { api().fetchNote("43") }
        Unit
    }

    // ---- writing ----

    private fun noteJson(id: Long, etag: String, content: String, title: String = "t", category: String = "", favorite: Boolean = false, readonly: Boolean = false) =
        """{"id":$id,"etag":"$etag","readonly":$readonly,"content":${kotlinx.serialization.json.JsonPrimitive(content)},"title":"$title","category":"$category","favorite":$favorite,"modified":200,"error":false}"""

    private fun bodyOf(req: mockwebserver3.RecordedRequest) =
        kotlinx.serialization.json.Json.parseToJsonElement(req.body!!.utf8()) as kotlinx.serialization.json.JsonObject

    @Test fun createSendsTheFieldsAndReadsTheNewNote() = runBlocking {
        answer(200, noteJson(7, "e7", "Hello\r\nwörld 😀", title = "Hello (2)", category = "Work"), versions)
        val n = api().createNote(NoteChanges(content = "Hello\r\nwörld 😀", title = "Hello", folder = "Work", favourite = true))
        assertEquals("7", n.remoteId)
        assertEquals("e7", n.etag)
        assertEquals("Hello (2)", n.title)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/index.php/apps/notes/api/v1/notes", req.url.encodedPath)
        assertTrue(req.headers["Content-Type"]!!.startsWith("application/json"))
        val body = bodyOf(req)
        assertEquals("Hello\r\nwörld 😀", (body["content"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("Hello", (body["title"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("Work", (body["category"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("true", (body["favorite"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertFalse("modified" in body) // the server sets the time
    }

    @Test fun updateSendsOnlyTheChangedFieldsWithIfMatchInQuotes() = runBlocking {
        answer(200, noteJson(7, "e8", "new"), versions)
        val r = api().updateNote("7", NoteChanges(favourite = true), ifMatch = "e7")
        assertEquals("e8", (r as UpdateResult.Saved).note.etag)
        val req = server.takeRequest()
        assertEquals("PUT", req.method)
        assertEquals("/index.php/apps/notes/api/v1/notes/7", req.url.encodedPath)
        assertEquals("\"e7\"", req.headers["If-Match"])
        assertEquals(setOf("favorite"), bodyOf(req).keys)
    }

    @Test fun updateRefusedBecauseTheServerChangedGivesItsVersion() = runBlocking {
        answer(412, noteJson(7, "e9", "changed on the server"), versions)
        val r = api().updateNote("7", NoteChanges(content = "mine"), ifMatch = "e7")
        val c = r as UpdateResult.Conflict
        assertEquals("changed on the server", c.current.content)
        assertEquals("e9", c.current.etag)
    }

    @Test fun updateErrors() = runBlocking {
        answer(403, """{"message":"read-only"}""", versions)
        assertFailsWith<BackendException.NotWritable> { api().updateNote("7", NoteChanges(content = "x"), "e") }
        answer(404, "", versions)
        assertFailsWith<BackendException.NotFound> { api().updateNote("7", NoteChanges(content = "x"), "e") }
        answer(423, "", versions)
        assertFailsWith<BackendException.Locked> { api().updateNote("7", NoteChanges(content = "x"), "e") }
        answer(507, "", versions)
        assertEquals(507, assertFailsWith<BackendException.BadAnswer> { api().updateNote("7", NoteChanges(content = "x"), "e") }.code)
        answer(401, "")
        assertFailsWith<BackendException.Unauthorized> { api().createNote(NoteChanges(content = "x")) }
        Unit
    }

    @Test fun deleteChecksTheVersionFirst() = runBlocking {
        // Unchanged on the server: read, then deleted.
        answer(200, noteJson(7, "e7", "x"), versions)
        answer(200, "[]", versions)
        assertEquals(DeleteResult.Deleted, api().deleteNote("7", "e7"))
        assertEquals("GET", server.takeRequest().method)
        val del = server.takeRequest()
        assertEquals("DELETE", del.method)
        assertEquals("/index.php/apps/notes/api/v1/notes/7", del.url.encodedPath)
        // Changed on the server: not deleted, and no DELETE is sent.
        answer(200, noteJson(7, "e8", "changed"), versions)
        val r = api().deleteNote("7", "e7")
        assertEquals("changed", (r as DeleteResult.Changed).current.content)
        assertEquals("GET", server.takeRequest().method)
        // Already gone.
        answer(404, "", versions)
        assertEquals(DeleteResult.Gone, api().deleteNote("7", "e7"))
        // Read-only.
        answer(200, noteJson(7, "e7", "x", readonly = true), versions)
        answer(403, "", versions)
        assertFailsWith<BackendException.NotWritable> { api().deleteNote("7", "e7") }
        Unit
    }

    // ---- network ----

    @Test fun unreachable() = runBlocking {
        val port = server.port
        server.close()
        assertFailsWith<BackendException.Unreachable> { api("http://127.0.0.1:$port/").checkServer() }
        Unit
    }

    @Test fun untrustedCertificate() = runBlocking {
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val https = MockWebServer()
        https.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory())
        https.start()
        try {
            // The client trusts only the usual certificate authorities, so a self-made certificate is refused.
            assertFailsWith<BackendException.Untrusted> { api(https.url("/").toString()).checkServer() }
        } finally {
            https.close()
        }
        Unit
    }

    @Test fun cancellingStopsTheRequest() = runBlocking {
        server.enqueue(MockResponse.Builder().code(200).body("{}").addHeader(versions.first, versions.second).headersDelay(10, TimeUnit.SECONDS).build())
        val job = launch(kotlinx.coroutines.Dispatchers.Default) { api().checkServer() }
        server.takeRequest()
        val t = System.nanoTime()
        job.cancel()
        job.join()
        assertTrue(System.nanoTime() - t < TimeUnit.SECONDS.toNanos(2))
    }
}
