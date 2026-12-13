package app.metanotes.backend

import java.io.IOException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.MediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.source

/**
 * The Nextcloud Notes app's API, version 1 (https://github.com/nextcloud/notes/blob/main/docs/api/v1.md).
 * Our own code, written from the API documentation. Needs API 1.2 or newer (ETags, read-only notes, settings,
 * chunks), which came with Notes 4.1 in 2021.
 *
 * Everything Nextcloud-specific stays in here: numeric ids become text, `category` becomes the folder,
 * `favorite` the favourite flag, and `modified` seconds become milliseconds.
 *
 * @param serverUrl the Nextcloud address, for example `https://cloud.example.org` or `https://example.org/nextcloud`.
 * @param password an app password (Nextcloud's own password works too, but not with two-factor login).
 */
class NextcloudNotesApi(
    private val client: OkHttpClient,
    serverUrl: String,
    private val userName: String,
    password: String,
) : NotesBackend {
    private val api: HttpUrl = apiBase(serverUrl)
    private val auth = Credentials.basic(userName, password, Charsets.UTF_8)
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun checkServer(): ServerInfo {
        val url = api.newBuilder().addPathSegment("settings").build()
        call(get(url)).use { r ->
            if (r.code == 401) throw BackendException.Unauthorized()
            if (r.code == 423) throw BackendException.Locked()
            val versions = r.header(VERSIONS_HEADER)
            if (versions == null) {
                if (r.code >= 500) throw badAnswer(r)
                throw BackendException.NoNotesApp("no $VERSIONS_HEADER header (HTTP ${r.code})")
            }
            val chosen = chooseVersion(versions) ?: throw BackendException.TooOld(versions.trim())
            if (!r.isSuccessful) throw badAnswer(r)
            val o = parse(r) as? JsonObject ?: throw BackendException.BadAnswer(r.code, "settings are not a JSON object")
            return ServerInfo(chosen, o.string("notesPath"), o.string("fileSuffix"))
        }
    }

    /**
     * Changes the Notes app's settings for this user (`PUT /settings`): the folder the notes live in, and the file
     * ending of new notes. Only the values given are sent. Returns the settings as the server now has them (it
     * may tidy the folder name). The server does not move notes: the old folder's notes stay where they are.
     */
    suspend fun updateSettings(notesPath: String? = null, fileSuffix: String? = null): ServerInfo {
        val url = api.newBuilder().addPathSegment("settings").build()
        val body = buildJsonObject {
            notesPath?.let { put("notesPath", it) }
            fileSuffix?.let { put("fileSuffix", it) }
        }.toString()
        call(send(url, "PUT", body)).use { r ->
            check(r)
            val version = r.header(VERSIONS_HEADER)?.let(::chooseVersion) ?: ""
            val o = parse(r) as? JsonObject ?: throw BackendException.BadAnswer(r.code, "settings are not a JSON object")
            return ServerInfo(version, o.string("notesPath"), o.string("fileSuffix"))
        }
    }

    override suspend fun listNotes(request: ListRequest): ListPage {
        val url = api.newBuilder().addPathSegment("notes").apply {
            if (request.chunkSize > 0) addQueryParameter("chunkSize", request.chunkSize.toString())
            request.since?.let { addQueryParameter("pruneBefore", it.toString()) }
            request.chunkCursor?.let { addQueryParameter("chunkCursor", it) }
        }.build()
        val builder = get(url).newBuilder()
        // "Nothing changed" only makes sense for the first piece: later pieces are always new.
        if (request.listEtag != null && request.chunkCursor == null) builder.header("If-None-Match", request.listEtag)
        call(builder.build()).use { r ->
            if (r.code == 304) return ListPage(true, emptyList(), null, request.listEtag, request.since)
            check(r)
            val arr = parse(r) as? JsonArray ?: throw BackendException.BadAnswer(r.code, "list is not a JSON array")
            val notes = arr.map { e ->
                val o = e as? JsonObject ?: throw BackendException.BadAnswer(r.code, "list item is not a JSON object")
                if (!o.containsKey("content") && !o.containsKey("title")) ListedNote.Unchanged(idOf(o, r.code))
                else ListedNote.Full(note(o, r.code))
            }
            return ListPage(
                notModified = false,
                notes = notes,
                nextCursor = r.header("X-Notes-Chunk-Cursor")?.takeIf { it.isNotEmpty() },
                listEtag = r.header("ETag"),
                lastModified = lastModifiedSeconds(r),
            )
        }
    }

    /**
     * How many notes the server has, for the "Connected as …" screen. Asks for the ids only (`exclude`), so even
     * a large account is a small answer.
     */
    suspend fun countNotes(): Int {
        val url = api.newBuilder().addPathSegment("notes")
            .addQueryParameter("exclude", "content,title,category,favorite,modified,etag,readonly,error,errorType")
            .build()
        call(get(url)).use { r ->
            check(r)
            val arr = parse(r) as? JsonArray ?: throw BackendException.BadAnswer(r.code, "list is not a JSON array")
            return arr.size
        }
    }

    override suspend fun fetchNote(remoteId: String): RemoteNote {
        val url = api.newBuilder().addPathSegment("notes").addPathSegment(remoteId).build()
        call(get(url)).use { r ->
            if (r.code == 404) throw BackendException.NotFound()
            check(r)
            val o = parse(r) as? JsonObject ?: throw BackendException.BadAnswer(r.code, "note is not a JSON object")
            return note(o, r.code)
        }
    }

    override suspend fun createNote(note: NoteChanges): RemoteNote {
        val url = api.newBuilder().addPathSegment("notes").build()
        call(send(url, "POST", body(note))).use { r ->
            check(r)
            val o = parse(r) as? JsonObject ?: throw BackendException.BadAnswer(r.code, "note is not a JSON object")
            return note(o, r.code)
        }
    }

    override suspend fun updateNote(remoteId: String, changes: NoteChanges, ifMatch: String): UpdateResult {
        val url = noteUrl(remoteId)
        val request = send(url, "PUT", body(changes)).newBuilder().header("If-Match", quoted(ifMatch)).build()
        call(request).use { r ->
            val conflict = r.code == 412
            if (!conflict) check(r)
            val o = parse(r) as? JsonObject ?: throw BackendException.BadAnswer(r.code, "note is not a JSON object")
            val n = note(o, r.code)
            return if (conflict) UpdateResult.Conflict(n) else UpdateResult.Saved(n)
        }
    }

    /**
     * The Notes API has no `If-Match` on DELETE (checked in its code: only updates compare ETags). So the note is
     * read first and deleted only if it is still the version the phone knew. A change on the server in the
     * short time between the two calls could still be deleted; that gap is as small as two requests.
     */
    override suspend fun deleteNote(remoteId: String, ifMatch: String?): DeleteResult {
        val current = try {
            fetchNote(remoteId)
        } catch (e: BackendException.NotFound) {
            return DeleteResult.Gone
        }
        if (ifMatch == null || current.etag != ifMatch) return DeleteResult.Changed(current)
        val request = send(noteUrl(remoteId), "DELETE", null).newBuilder().header("If-Match", quoted(ifMatch)).build()
        call(request).use { r ->
            if (r.code == 404) return DeleteResult.Gone
            check(r)
            return DeleteResult.Deleted
        }
    }

    override suspend fun uploadAttachment(
        remoteId: String,
        fileName: String,
        mimeType: String,
        file: java.io.File,
        progress: (sent: Long, total: Long) -> Unit,
    ): String {
        val url = attachmentUrl(remoteId).build()
        val part = CountingFileBody(file, mimeType.toMediaType(), progress)
        val body = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("file", fileName, part).build()
        val request = Request.Builder().url(url).header("Authorization", auth).header("Accept", "application/json").post(body).build()
        call(request).use { r ->
            if (r.code == 405) throw BackendException.Unsupported("picture upload (HTTP 405)")
            check(r)
            val o = parse(r) as? JsonObject ?: throw BackendException.BadAnswer(r.code, "upload answer is not a JSON object")
            return o.string("filename")?.takeIf { it.isNotBlank() }
                ?: throw BackendException.BadAnswer(r.code, "upload answer without a file name")
        }
    }

    override suspend fun downloadAttachment(remoteId: String, path: String, out: java.io.OutputStream) {
        val url = attachmentUrl(remoteId).addQueryParameter("path", path).build()
        val request = Request.Builder().url(url).header("Authorization", auth).build()
        call(request).use { r ->
            if (r.code == 405) throw BackendException.Unsupported("picture download (HTTP 405)")
            check(r)
            r.body.byteStream().use { it.copyTo(out) }
        }
    }

    override suspend fun deleteAttachment(remoteId: String, path: String): AttachmentDeleteResult {
        val url = attachmentUrl(remoteId).addQueryParameter("path", path).build()
        call(send(url, "DELETE", null)).use { r ->
            return when {
                r.code == 404 -> AttachmentDeleteResult.Gone
                r.code == 405 -> AttachmentDeleteResult.NotSupported
                else -> {
                    check(r)
                    AttachmentDeleteResult.Deleted
                }
            }
        }
    }

    private fun attachmentUrl(remoteId: String) = api.newBuilder().addPathSegment("attachment").addPathSegment(remoteId)

    private fun noteUrl(remoteId: String) = api.newBuilder().addPathSegment("notes").addPathSegment(remoteId).build()

    /** The fields to write, as the Notes API names them. `modified` is left to the server (see [NoteChanges]). */
    private fun body(c: NoteChanges): String = buildJsonObject {
        c.content?.let { put("content", it) }
        c.title?.let { put("title", it) }
        c.folder?.let { put("category", it) }
        c.favourite?.let { put("favorite", it) }
    }.toString()

    // ---- reading answers ----

    private fun note(o: JsonObject, code: Int): RemoteNote {
        val error = o.bool("error") == true
        val content = o.string("content") ?: ""
        return RemoteNote(
            remoteId = idOf(o, code),
            etag = o.string("etag"),
            title = o.string("title") ?: "",
            // For a note the server couldn't read, `content` holds the reason instead of the text.
            content = if (error) "" else content,
            folder = o.string("category") ?: "",
            favourite = o.bool("favorite") == true,
            modified = (o.long("modified") ?: 0L) * 1000,
            readOnly = o.bool("readonly") == true || error,
            error = error,
            errorMessage = if (error) content.ifEmpty { o.string("errorType") ?: "The server could not read this note." } else null,
        )
    }

    private fun idOf(o: JsonObject, code: Int): String =
        o.long("id")?.toString() ?: throw BackendException.BadAnswer(code, "note without a number id")

    private fun parse(r: Response): JsonElement {
        val text = r.body.string()
        return try {
            json.parseToJsonElement(text)
        } catch (e: IllegalArgumentException) { // kotlinx.serialization's SerializationException is one
            throw BackendException.BadAnswer(r.code, "not JSON: ${text.take(120)}")
        }
    }

    private fun check(r: Response) {
        when {
            r.isSuccessful -> Unit
            r.code == 401 -> throw BackendException.Unauthorized()
            r.code == 423 -> throw BackendException.Locked()
            r.code == 404 -> throw BackendException.NotFound()
            r.code == 403 -> throw BackendException.NotWritable()
            else -> throw badAnswer(r)
        }
    }

    private fun badAnswer(r: Response) = BackendException.BadAnswer(r.code, r.body.string().take(200).ifBlank { r.message })

    // ---- sending requests ----

    private fun get(url: HttpUrl) = Request.Builder().url(url)
        .header("Authorization", auth)
        .header("Accept", "application/json")
        .build()

    private fun send(url: HttpUrl, method: String, json: String?) = Request.Builder().url(url)
        .header("Authorization", auth)
        .header("Accept", "application/json")
        .method(method, json?.toRequestBody(JSON))
        .build()

    /** Nextcloud compares `If-Match` with the ETag in quotes; the note's `etag` field comes without them. */
    private fun quoted(etag: String) = if (etag.startsWith("\"")) etag else "\"$etag\""

    /** Runs the request; cancelling the coroutine cancels the request. Network failures become [BackendException]. */
    private suspend fun call(request: Request): Response = client.await(request)

    companion object {
        const val VERSIONS_HEADER = "X-Notes-API-Versions"
        private val JSON = "application/json; charset=utf-8".toMediaType()

        /** `https://host/nextcloud` → `https://host/nextcloud/index.php/apps/notes/api/v1/`. */
        fun apiBase(serverUrl: String): HttpUrl {
            val base = serverUrl.trim().trimEnd('/').toHttpUrl()
            return base.newBuilder().addPathSegments("index.php/apps/notes/api/v1").build()
        }

        /** The highest 1.x version in a header like "0.2, 1.3, 1.4"; null if it is below 1.2 (or there is no 1.x). */
        fun chooseVersion(header: String): String? {
            val best = header.split(',').map { it.trim() }
                .mapNotNull { v ->
                    val p = v.split('.')
                    val major = p.getOrNull(0)?.toIntOrNull()
                    val minor = p.getOrNull(1)?.toIntOrNull() ?: 0
                    if (major == 1) minor to v else null
                }
                .maxByOrNull { it.first } ?: return null
            return if (best.first >= 2) best.second else null
        }

        /** The `Last-Modified` time in seconds. Nextcloud sends a web date; a plain number is accepted too. */
        internal fun lastModifiedSeconds(r: Response): Long? {
            r.headers.getDate("Last-Modified")?.let { return it.time / 1000 }
            return r.header("Last-Modified")?.trim()?.toLongOrNull()
        }

        /** Sorts a network failure into "certificate not trusted" or "not reachable". */
        fun networkError(e: IOException): BackendException =
            if (certificateProblem(e, 0)) BackendException.Untrusted(e, refusedCertificate(e, 0)) else BackendException.Unreachable(e)

        /** The [UntrustedCertificateException] among the causes, if our own trust check refused the certificate. */
        private fun refusedCertificate(t: Throwable, depth: Int): UntrustedCertificateException? {
            if (depth > 8) return null
            if (t is UntrustedCertificateException) return t
            t.cause?.let { c -> refusedCertificate(c, depth + 1)?.let { return it } }
            for (s in t.suppressed) refusedCertificate(s, depth + 1)?.let { return it }
            return null
        }

        /**
         * Looks through the causes, and through the "suppressed" failures OkHttp attaches when it tried several
         * addresses (for example IPv6 refused, then IPv4 answered with an untrusted certificate).
         */
        private fun certificateProblem(t: Throwable, depth: Int): Boolean {
            if (depth > 8) return false
            if (t is SSLPeerUnverifiedException || t is CertPathValidatorException || t is CertificateException) return true
            if (t is SSLHandshakeException && t.message?.contains("trust", ignoreCase = true) == true) return true
            return t.cause?.let { certificateProblem(it, depth + 1) } == true ||
                t.suppressed.any { certificateProblem(it, depth + 1) }
        }
    }
}

private fun JsonObject.prim(key: String): JsonPrimitive? = this[key] as? JsonPrimitive
private fun JsonObject.string(key: String): String? = prim(key)?.takeIf { it.isString }?.contentOrNull
private fun JsonObject.bool(key: String): Boolean? = prim(key)?.booleanOrNull
private fun JsonObject.long(key: String): Long? = prim(key)?.longOrNull

/** A file sent in pieces, telling [progress] how much went out (OkHttp may write a body twice on a retry: counted again). */
private class CountingFileBody(
    private val file: java.io.File,
    private val type: MediaType,
    private val progress: (sent: Long, total: Long) -> Unit,
) : RequestBody() {
    override fun contentType(): MediaType = type

    override fun contentLength(): Long = file.length()

    override fun writeTo(sink: BufferedSink) {
        val total = contentLength()
        var sent = 0L
        progress(0, total)
        file.source().use { src ->
            val buffer = okio.Buffer()
            while (true) {
                val n = src.read(buffer, 64 * 1024)
                if (n == -1L) break
                sink.write(buffer, n)
                sent += n
                progress(sent, total)
            }
        }
    }
}
