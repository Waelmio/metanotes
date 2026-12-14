package app.metanotes.fakeserver

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest

/**
 * The fake Notes API, written from Nextcloud's API documentation:
 * `GET /index.php/apps/notes/api/v1/notes` (pruneBefore, chunkSize, chunkCursor, If-None-Match → 304),
 * `GET …/notes/{id}`, `GET …/settings`, `POST …/notes`, `PUT …/notes/{id}` (If-Match → 412 with the current
 * note; read-only → 403; a locked note → 423) and `DELETE …/notes/{id}`. Every answer carries
 * `X-Notes-API-Versions`, like the real one.
 */
class NotesApiDispatcher(
    private val store: FakeNotesStore,
    private val logins: FakeLogins,
    /** Tasks over CalDAV (`/remote.php/dav`), with the same login and switches; null = no tasks on this server. */
    private val caldav: CalDavDispatcher? = null,
) : Dispatcher() {
    private val loginPages = LoginPages(logins)

    override fun dispatch(request: RecordedRequest): MockResponse {
        val r = handle(request)
        val time = java.time.LocalTime.now().withNano(0)
        store.logRequest("$time ${request.method} ${request.url.encodedPath.removePrefix(BASE)}${request.url.encodedQuery?.let { "?$it" } ?: ""}" +
            (request.headers["If-Match"]?.let { " If-Match $it" } ?: "") + " → ${r.code}")
        val slow = store.slowMillis
        return if (slow > 0) r.newBuilder().headersDelay(slow, TimeUnit.MILLISECONDS).build() else r
    }

    private fun handle(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        loginPages.handle(request)?.let { return it }
        if (caldav != null && caldav.handles(path)) {
            if (path.startsWith("/.well-known/")) return caldav.handle(request)
            if (store.revoked || !authorized(request)) {
                return MockResponse.Builder().code(401).addHeader("WWW-Authenticate", "Basic realm=\"Nextcloud\"").body("Not logged in").build()
            }
            if (store.locked) return plain(423, "The file is locked (simulated).")
            return caldav.handle(request)
        }
        if (!path.startsWith(BASE)) return plain(404, "Not found")
        val level = store.apiLevel
        val versions = level.header ?: return plain(404, "Not found (no Notes app on this fake server)")
        if (store.revoked || !authorized(request)) {
            return MockResponse.Builder().code(401).addHeader("WWW-Authenticate", "Basic realm=\"Nextcloud\"")
                .body("{\"message\":\"Current user is not logged in\"}").build()
        }
        if (store.locked) return api(423, versions, "{\"message\":\"The file is locked (simulated).\"}")
        val rest = path.removePrefix(BASE).trim('/')
        return when {
            rest == "notes" && request.method == "GET" -> list(request, versions, level)
            rest == "notes" && request.method == "POST" -> create(request, versions)
            rest.startsWith("notes/") -> when (request.method) {
                "GET" -> one(request, versions, rest.removePrefix("notes/"))
                "PUT" -> update(request, versions, rest.removePrefix("notes/"))
                "DELETE" -> delete(versions, rest.removePrefix("notes/"))
                else -> api(405, versions, "{\"message\":\"Method not allowed\"}")
            }
            rest.startsWith("attachment/") ->
                if (level != ApiLevel.CURRENT) api(405, versions, "{\"message\":\"Method not allowed\"}")
                else attachment(request, versions, rest.removePrefix("attachment/"))
            rest == "settings" && request.method == "PUT" ->
                if (level == ApiLevel.OLD) api(400, versions, "{\"message\":\"Not supported\"}")
                else {
                    val b = bodyJson(request) ?: return api(400, versions, "{\"message\":\"Bad JSON\"}")
                    // Like the Notes app: the folder is tidied, the ending must be .md or .txt (or a custom one
                    // starting with a dot). The notes are not moved: this fake keeps one set of notes for any folder.
                    b.str("notesPath")?.let { p -> store.notesPath = FakeNotesStore.tidyCategory(p).ifEmpty { "Notes" } }
                    b.str("fileSuffix")?.let { s -> if (s.startsWith(".") && s.length in 2..10) store.fileSuffix = s }
                    settings(versions)
                }
            request.method != "GET" -> api(405, versions, "{\"message\":\"Method not allowed\"}")
            rest == "settings" ->
                if (level == ApiLevel.OLD) api(400, versions, "{\"message\":\"Not supported\"}")
                else settings(versions)
            else -> api(404, versions, "{\"message\":\"Not found\"}")
        }
    }

    private fun settings(versions: String) = api(200, versions, buildJsonObject {
        put("notesPath", store.notesPath)
        put("fileSuffix", store.fileSuffix)
        put("noteMode", "rich")
    }.toString())

    private fun list(request: RecordedRequest, versions: String, level: ApiLevel): MockResponse {
        val url = request.url
        val pruneBefore = url.queryParameter("pruneBefore")?.toLongOrNull()
        // An old API ignores chunks.
        val chunkSize = if (level == ApiLevel.OLD) 0 else url.queryParameter("chunkSize")?.toIntOrNull() ?: 0
        val after = url.queryParameter("chunkCursor")?.let { decodeCursor(it) ?: return api(400, versions, "{\"message\":\"Bad chunk cursor\"}") }
        val all = store.all()
        // Notes changed since pruneBefore come in full, a chunk at a time (in id order); the rest only by id.
        val full = all.filter { pruneBefore == null || it.modified >= pruneBefore }.filter { after == null || it.id > after }
        val chunk = if (chunkSize > 0) full.take(chunkSize) else full
        val last = chunk.size == full.size
        val body = buildJsonArray {
            for (n in chunk) add(noteJson(n))
            // Only the last piece lists every note (the others by id only), so deletions can be found there.
            if (last) for (n in all) if (n !in chunk) add(buildJsonObject { put("id", n.id) })
        }.toString()
        val etag = "\"" + FakeNotesStore.md5(body) + "\""
        val lastModified = all.maxOfOrNull { it.modified }
        val ifNoneMatch = request.headers["If-None-Match"]
        val b = MockResponse.Builder().addHeader(VERSIONS, versions)
        if (level != ApiLevel.OLD) b.addHeader("ETag", etag)
        if (lastModified != null) b.addHeader("Last-Modified", httpDate(lastModified))
        if (level != ApiLevel.OLD && ifNoneMatch != null && ifNoneMatch == etag) return b.code(304).build()
        if (!last) {
            b.addHeader("X-Notes-Chunk-Cursor", encodeCursor(chunk.last().id))
            b.addHeader("X-Notes-Chunk-Pending", (full.size - chunk.size).toString())
        }
        return b.code(200).addHeader("Content-Type", "application/json; charset=utf-8").body(body).build()
    }

    private fun one(request: RecordedRequest, versions: String, idText: String): MockResponse {
        val id = idText.toLongOrNull() ?: return api(400, versions, "{\"message\":\"Invalid ID\"}")
        val n = store.get(id) ?: return api(404, versions, "{\"message\":\"Note not found\"}")
        val etag = "\"${n.etag}\""
        if (request.headers["If-None-Match"] == etag) {
            return MockResponse.Builder().code(304).addHeader(VERSIONS, versions).addHeader("ETag", etag).build()
        }
        return MockResponse.Builder().code(200).addHeader(VERSIONS, versions).addHeader("ETag", etag)
            .addHeader("Content-Type", "application/json; charset=utf-8").body(noteJson(n).toString()).build()
    }

    private fun create(request: RecordedRequest, versions: String): MockResponse {
        val b = bodyJson(request) ?: return api(400, versions, "{\"message\":\"Bad JSON\"}")
        val n = store.create(b.str("content") ?: "", b.str("title"), b.str("category") ?: "", b.bool("favorite") ?: false)
        return noteAnswer(200, versions, n)
    }

    private fun update(request: RecordedRequest, versions: String, idText: String): MockResponse {
        val id = idText.toLongOrNull() ?: return api(400, versions, "{\"message\":\"Invalid ID\"}")
        val b = bodyJson(request) ?: return api(400, versions, "{\"message\":\"Bad JSON\"}")
        val out = store.update(id, request.headers["If-Match"], b.str("content"), b.str("title"), b.str("category"), b.bool("favorite"))
        return written(out, versions)
    }

    private fun delete(versions: String, idText: String): MockResponse {
        val id = idText.toLongOrNull() ?: return api(400, versions, "{\"message\":\"Invalid ID\"}")
        return written(store.deleteNote(id), versions)
    }

    /** `GET`, `POST` (multipart field `file`) and `DELETE` on `/attachment/{id}`, like Notes 6.1. */
    private fun attachment(request: RecordedRequest, versions: String, idText: String): MockResponse {
        val id = idText.toLongOrNull() ?: return api(400, versions, "{\"message\":\"Invalid ID\"}")
        val path = request.url.queryParameter("path")
        val out = when (request.method) {
            "POST" -> {
                val part = Multipart.filePart(request.headers["Content-Type"], request.body?.toByteArray())
                    ?: return api(400, versions, "{\"message\":\"No file uploaded\"}")
                store.upload(id, part.first, part.second)
            }
            "GET" -> store.download(id, path ?: return api(400, versions, "{\"message\":\"No path\"}"))
            "DELETE" -> store.deleteFile(id, path ?: return api(400, versions, "{\"message\":\"No path\"}"))
            else -> return api(405, versions, "{\"message\":\"Method not allowed\"}")
        }
        return when (out) {
            is FakeNotesStore.FileOutcome.Stored -> api(200, versions, buildJsonObject { put("filename", out.path) }.toString())
            is FakeNotesStore.FileOutcome.Found -> MockResponse.Builder().code(200).addHeader(VERSIONS, versions)
                .addHeader("Content-Type", contentType(out.name))
                .addHeader("Content-Disposition", "attachment; filename=\"${out.name}\"")
                .body(okio.Buffer().write(out.bytes)).build()
            FakeNotesStore.FileOutcome.Deleted -> api(200, versions, "[]")
            FakeNotesStore.FileOutcome.NoteNotFound -> api(404, versions, "{\"message\":\"Note not found\"}")
            FakeNotesStore.FileOutcome.FileNotFound -> api(404, versions, "{\"message\":\"File not found\"}")
            FakeNotesStore.FileOutcome.BadName -> api(400, versions, "{\"message\":\"Invalid file name\"}")
            FakeNotesStore.FileOutcome.ReadOnly -> api(403, versions, "{\"message\":\"The note is read-only\"}")
            FakeNotesStore.FileOutcome.NotSupported -> api(405, versions, "{\"message\":\"Method not allowed\"}")
        }
    }

    private fun contentType(name: String) = when (name.substringAfterLast('.').lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        else -> "application/octet-stream"
    }

    private fun written(out: WriteOutcome, versions: String): MockResponse = when (out) {
        is WriteOutcome.Done -> out.note?.let { noteAnswer(200, versions, it) } ?: api(200, versions, "[]")
        is WriteOutcome.Conflict -> noteAnswer(412, versions, out.current)
        WriteOutcome.NotFound -> api(404, versions, "{\"message\":\"Note not found\"}")
        WriteOutcome.ReadOnly -> api(403, versions, "{\"message\":\"The note is read-only\"}")
        WriteOutcome.Locked -> api(423, versions, "{\"message\":\"The file is locked (simulated).\"}")
    }

    private fun noteAnswer(code: Int, versions: String, n: FakeNote) = MockResponse.Builder().code(code)
        .addHeader(VERSIONS, versions).addHeader("ETag", "\"${n.etag}\"")
        .addHeader("Content-Type", "application/json; charset=utf-8").body(noteJson(n).toString()).build()

    private fun bodyJson(request: RecordedRequest): JsonObject? =
        runCatching { Json.parseToJsonElement(request.body?.utf8() ?: "{}") as JsonObject }.getOrNull()

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull

    private fun noteJson(n: FakeNote): JsonObject = buildJsonObject {
        put("id", n.id)
        put("etag", n.etag)
        put("readonly", n.readonly || n.error)
        put("content", if (n.error) n.errorMessage else n.content)
        put("title", n.title)
        put("category", n.category)
        put("favorite", n.favorite)
        put("modified", n.modified)
        put("error", n.error)
        if (n.error) put("errorType", "OCP\\Files\\NotPermittedException")
        // Real servers send these too; clients must ignore them.
        put("internalPath", "/${store.notesPath}/${n.category.let { if (it.isEmpty()) "" else "$it/" }}${n.title}${store.fileSuffix}")
        put("isShared", false)
    }

    private fun authorized(request: RecordedRequest): Boolean {
        val h = request.headers["Authorization"] ?: return false
        if (!h.startsWith("Basic ")) return false
        val decoded = runCatching { String(Base64.getDecoder().decode(h.removePrefix("Basic ").trim()), Charsets.UTF_8) }.getOrNull() ?: return false
        val colon = decoded.indexOf(':')
        return colon > 0 && logins.valid(decoded.substring(0, colon), decoded.substring(colon + 1))
    }

    private fun api(code: Int, versions: String, json: String) = MockResponse.Builder().code(code)
        .addHeader(VERSIONS, versions).addHeader("Content-Type", "application/json; charset=utf-8").body(json).build()

    private fun plain(code: Int, text: String) = MockResponse.Builder().code(code)
        .addHeader("Content-Type", "text/plain; charset=utf-8").body(text).build()

    companion object {
        const val BASE = "/index.php/apps/notes/api/v1/"
        const val VERSIONS = "X-Notes-API-Versions"

        fun httpDate(seconds: Long): String =
            DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochSecond(seconds).atOffset(ZoneOffset.UTC))

        private fun encodeCursor(afterId: Long) = Base64.getUrlEncoder().withoutPadding().encodeToString("after:$afterId".toByteArray())

        private fun decodeCursor(c: String): Long? =
            runCatching { String(Base64.getUrlDecoder().decode(c)) }.getOrNull()?.removePrefix("after:")?.toLongOrNull()
    }
}
