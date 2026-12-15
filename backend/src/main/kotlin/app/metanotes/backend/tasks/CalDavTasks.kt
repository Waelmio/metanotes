package app.metanotes.backend.tasks

import app.metanotes.backend.BackendException
import app.metanotes.backend.NextcloudNotesApi
import at.bitfire.dav4jvm.Property
import at.bitfire.dav4jvm.PropertyFactory
import at.bitfire.dav4jvm.PropertyRegistry
import at.bitfire.dav4jvm.XmlReader
import at.bitfire.dav4jvm.ktor.DavCalendar
import at.bitfire.dav4jvm.ktor.DavCollection
import at.bitfire.dav4jvm.ktor.DavResource
import at.bitfire.dav4jvm.ktor.MultiStatusItem
import at.bitfire.dav4jvm.ktor.exception.DavException
import at.bitfire.dav4jvm.ktor.exception.HttpException
import at.bitfire.dav4jvm.ktor.responses
import at.bitfire.dav4jvm.property.caldav.CalDAV
import at.bitfire.dav4jvm.property.caldav.CalendarColor
import at.bitfire.dav4jvm.property.caldav.CalendarData
import at.bitfire.dav4jvm.property.caldav.CalendarHomeSet
import at.bitfire.dav4jvm.property.caldav.GetCTag
import at.bitfire.dav4jvm.property.caldav.SupportedCalendarComponentSet
import at.bitfire.dav4jvm.property.webdav.CurrentUserPrincipal
import at.bitfire.dav4jvm.property.webdav.CurrentUserPrivilegeSet
import at.bitfire.dav4jvm.property.webdav.DisplayName
import at.bitfire.dav4jvm.property.webdav.GetETag
import at.bitfire.dav4jvm.property.webdav.ResourceType
import at.bitfire.dav4jvm.property.webdav.SyncToken
import at.bitfire.dav4jvm.property.webdav.WebDAV
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.content.TextContent
import io.ktor.http.encodedPath
import io.ktor.http.headersOf
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import okhttp3.Credentials
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.xmlpull.v1.XmlPullParser

/**
 * Tasks over CalDAV (RFC 4791), with dav4jvm. Works with Nextcloud (its CalDAV address is
 * `<server>/remote.php/dav`) and, through `/.well-known/caldav`, with other CalDAV servers.
 *
 * It runs on the app's own [client] (through Ktor's OkHttp engine), so certificate approvals, timeouts and the
 * User-Agent are the same as for notes. The login is added only to requests for the account's own server
 * (scheme, host and port), never to a redirect elsewhere. [close] it after use: it has its own small set of
 * threads, which closing stops (the app's client and its connections are not closed).
 */
class CalDavTasks(
    client: OkHttpClient,
    serverUrl: String,
    userName: String,
    password: String,
    /** Where to start looking; default: Nextcloud's address. */
    davPath: String = NEXTCLOUD_DAV_PATH,
) : TasksBackend, AutoCloseable {
    private val server = serverUrl.trimEnd('/').toHttpUrl()
    private val start: Url = Url(serverUrl.trimEnd('/') + davPath)
    private val auth = Credentials.basic(userName, password, Charsets.UTF_8)

    private val http: HttpClient = HttpClient(OkHttp) {
        engine {
            preconfigured = client.newBuilder()
                // Own threads: Ktor stops them when this client is closed; the app's client keeps its own.
                .dispatcher(Dispatcher())
                .addInterceptor { chain ->
                    val r = chain.request()
                    val sameServer = r.url.scheme == server.scheme && r.url.host == server.host && r.url.port == server.port
                    chain.proceed(if (sameServer && r.header("Authorization") == null) r.newBuilder().header("Authorization", auth).build() else r)
                }
                .build()
        }
        // dav4jvm follows redirects itself (and refuses https → http).
        followRedirects = false
        expectSuccess = false
    }

    /** The calendar home, found once. */
    private var home: Url? = null

    /** The logged-in user's principal path, to tell their own calendars from shared ones. */
    private var principalPath: String? = null

    init {
        registerExtraProperties()
    }

    override suspend fun lists(): List<RemoteTaskList> = call {
        val homeUrl = homeUrl()
        DavCollection(http, homeUrl).propfind(1, *LIST_PROPS).responses().toList()
            .filter { it.isSuccess() && it[ResourceType::class.java]?.types?.contains(CalDAV.Calendar) == true }
            .map { toList(it) }
    }

    private suspend fun homeUrl(): Url = home ?: findHome().also { home = it }

    private fun toList(r: at.bitfire.dav4jvm.ktor.Response): RemoteTaskList {
        val comps = r[SupportedCalendarComponentSet::class.java]
        val privileges = r[CurrentUserPrivilegeSet::class.java]
        val ownerPath = r[OwnerPrincipal::class.java]?.path?.trim('/')
        val mine = principalPath
        val shared = ownerPath != null && mine != null && !mine.trim('/').endsWith(ownerPath)
        return RemoteTaskList(
            href = collectionPath(r.href),
            name = r[DisplayName::class.java]?.displayName?.takeIf { it.isNotBlank() } ?: r.hrefName(),
            color = r[CalendarColor::class.java]?.color?.let { "#%06X".format(it and 0xFFFFFF) },
            ctag = r[GetCTag::class.java]?.cTag,
            syncToken = r[SyncToken::class.java]?.token,
            // A server that doesn't say is taken as allowing it (it refuses with 403 if not).
            writable = privileges == null || privileges.mayWriteContent,
            // No component set = every kind (RFC 4791 5.2.3).
            takesTasks = comps == null || comps.supportsTasks,
            order = r[CalendarOrder::class.java]?.order,
            sharedBy = if (shared) r[OwnerDisplayName::class.java]?.name?.takeIf { it.isNotBlank() } ?: ownerPath!!.substringAfterLast('/') else null,
        )
    }

    override suspend fun createList(name: String, color: String?, order: Int?): RemoteTaskList = call {
        val homeUrl = homeUrl()
        val slug = slug(name)
        val body = mkcalendarBody(name, color, order)
        var made: String? = null
        // Like Nextcloud's own apps, the address comes from the name; one already taken (405) gets a number.
        for (attempt in 0 until 5) {
            val candidate = homeUrl.encodedPath.trimEnd('/') + "/" + (if (attempt == 0) slug else "$slug-${attempt + 1}") + "/"
            try {
                DavResource(http, url(candidate)).mkCol(body, "MKCALENDAR", headersOf()) { }
                made = candidate
                break
            } catch (e: HttpException) {
                if (e.statusCode != 405) throw e
            }
        }
        val href = made ?: throw BackendException.BadAnswer(405, "Every address tried for the new list is taken")
        DavResource(http, url(href)).propfind(0, *LIST_PROPS).responses().toList().firstOrNull { it.isSuccess() }?.let { toList(it) }
            ?: RemoteTaskList(href, name, color, null, null, writable = true, takesTasks = true, order = order)
    }

    override suspend fun updateList(href: String, name: String?, color: String?, order: Int?): Unit = call {
        val set = buildMap {
            if (name != null) put(WebDAV.DisplayName, name)
            if (color != null) put(CalDAV.CalendarColor, color)
            if (order != null) put(CALENDAR_ORDER, order.toString())
        }
        if (set.isEmpty()) return@call
        val answers = DavResource(http, url(href)).proppatch(set, emptyList()).responses().toList()
        // A multistatus can say "refused" for each property even when the request itself succeeded.
        val refused = answers.flatMap { it.propstat }.firstOrNull { it.status.value !in 200..299 }
        if (refused != null) throw when (refused.status.value) {
            403, 401 -> BackendException.NotWritable()
            else -> BackendException.BadAnswer(refused.status.value, "The server didn't keep the list's changes")
        }
    }

    override suspend fun deleteList(href: String): Unit = call {
        require(href.endsWith("/")) { "Not a list: $href" }
        DavResource(http, url(href)).delete(headersOf()) { }
    }

    private fun mkcalendarBody(name: String, color: String?, order: Int?): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
        append("<c:mkcalendar xmlns:d=\"DAV:\" xmlns:c=\"urn:ietf:params:xml:ns:caldav\" xmlns:x1=\"http://apple.com/ns/ical/\">")
        append("<d:set><d:prop>")
        append("<d:displayname>").append(xmlText(name)).append("</d:displayname>")
        if (color != null) append("<x1:calendar-color>").append(xmlText(color)).append("</x1:calendar-color>")
        if (order != null) append("<x1:calendar-order>").append(order).append("</x1:calendar-order>")
        append("<c:supported-calendar-component-set><c:comp name=\"VTODO\"/></c:supported-calendar-component-set>")
        append("</d:prop></d:set></c:mkcalendar>")
    }

    private suspend fun findHome(): Url {
        val principal = try {
            principalAt(start)
        } catch (e: HttpException) {
            if (e.statusCode != 404 && e.statusCode != 405) throw e
            principalAt(Url(URLBuilder(start).apply { encodedPath = "/.well-known/caldav" }.build().toString()))
        } ?: throw BackendException.BadAnswer(200, "The server didn't say who is logged in (no current-user-principal)")
        principalPath = principal.encodedPath
        val homes = DavResource(http, principal).propfind(0, CalDAV.CalendarHomeSet).responses().toList()
            .firstNotNullOfOrNull { it[CalendarHomeSet::class.java]?.hrefs?.firstOrNull() }
            ?: throw BackendException.BadAnswer(200, "The server has no calendars for this user (no calendar-home-set)")
        return resolve(principal, homes)
    }

    private suspend fun principalAt(url: Url): Url? {
        val href = DavResource(http, url).propfind(0, WebDAV.CurrentUserPrincipal).responses().toList()
            .firstNotNullOfOrNull { it[CurrentUserPrincipal::class.java]?.href } ?: return null
        return resolve(url, href)
    }

    override suspend fun changes(list: String, syncToken: String?): TaskChanges = call {
        if (syncToken != null) {
            try {
                return@call delta(list, syncToken)
            } catch (e: HttpException) {
                // 403 / 409 with "valid-sync-token": the server no longer knows that token. Start again from the full list.
                if (e.statusCode != 403 && e.statusCode != 409 && e.statusCode != 400) throw e
            }
        }
        full(list)
    }

    private suspend fun delta(list: String, token: String): TaskChanges {
        val changed = ArrayList<TaskRef>()
        val removed = ArrayList<String>()
        var next: String? = null
        DavCollection(http, url(list)).reportChanges(token, false, null, WebDAV.GetETag).collect { item ->
            when (item) {
                is MultiStatusItem.ExtraProperty -> (item.property as? SyncToken)?.token?.let { next = it }
                is MultiStatusItem.Response -> {
                    val r = item.response
                    val path = r.href.encodedPath
                    if (path.trimEnd('/') == list.trimEnd('/')) return@collect
                    if (r.status?.value == 404 || r.status?.value == 410) removed += path
                    else if (r.isSuccess()) changed += TaskRef(path, r[GetETag::class.java]?.eTag)
                }
            }
        }
        return TaskChanges(changed, removed, full = false, syncToken = next)
    }

    private suspend fun full(list: String): TaskChanges {
        // The token first: anything changed after it is reported again next time, so nothing is missed.
        val token = DavResource(http, url(list)).propfind(0, WebDAV.SyncToken).responses().toList()
            .firstNotNullOfOrNull { it[SyncToken::class.java]?.token }
        val refs = DavCalendar(http, url(list)).calendarQuery("VTODO", null, null).responses().toList()
            .filter { it.isSuccess() && it.href.encodedPath.trimEnd('/') != list.trimEnd('/') }
            .map { TaskRef(it.href.encodedPath, it[GetETag::class.java]?.eTag) }
        return TaskChanges(refs, emptyList(), full = true, syncToken = token)
    }

    override suspend fun fetch(list: String, hrefs: List<String>): List<RemoteTask> = call {
        val out = ArrayList<RemoteTask>()
        for (group in hrefs.distinct().chunked(MULTIGET_SIZE)) {
            DavCalendar(http, url(list)).multiget(group.map { url(it) }).responses().collect { r ->
                val data = r[CalendarData::class.java]?.iCalendar
                if (r.isSuccess() && data != null) out += RemoteTask(r.href.encodedPath, r[GetETag::class.java]?.eTag, data)
            }
        }
        out
    }

    override suspend fun create(list: String, fileName: String, ics: String): CreateResult = call {
        val href = list.trimEnd('/') + "/" + fileName
        try {
            DavResource(http, url(href)).put(body(ics), headersOf(HttpHeaders.IfNoneMatch, "*")) { response ->
                CreateResult.Created(href, GetETag.fromHttpResponse(response)?.eTag)
            }
        } catch (e: HttpException) {
            if (e.statusCode == 412) CreateResult.Taken(href) else throw e
        }
    }

    override suspend fun update(href: String, ics: String, ifMatch: String): TaskUpdateResult = call {
        try {
            DavResource(http, url(href)).put(body(ics), headersOf(HttpHeaders.IfMatch, quoted(ifMatch))) { response ->
                TaskUpdateResult.Saved(GetETag.fromHttpResponse(response)?.eTag)
            }
        } catch (e: HttpException) {
            when (e.statusCode) {
                412 -> TaskUpdateResult.Conflict
                404, 410 -> TaskUpdateResult.Gone
                else -> throw e
            }
        }
    }

    override suspend fun delete(href: String, ifMatch: String?): TaskDeleteResult = call {
        try {
            DavResource(http, url(href)).delete(ifMatch?.let { headersOf(HttpHeaders.IfMatch, quoted(it)) }) { TaskDeleteResult.Deleted }
        } catch (e: HttpException) {
            when (e.statusCode) {
                412 -> TaskDeleteResult.Changed
                404, 410 -> TaskDeleteResult.Gone
                else -> throw e
            }
        }
    }

    override fun close() {
        http.close()
    }

    private fun body(ics: String) = TextContent(ics, ContentType.parse("text/calendar; charset=utf-8"))

    /** A path on this server as a full address. */
    private fun url(path: String): Url = URLBuilder(start).apply { encodedPath = path }.build()

    private fun resolve(base: Url, href: String): Url =
        if (href.startsWith("http://") || href.startsWith("https://")) Url(href) else URLBuilder(base).apply { encodedPath = href }.build()

    private fun collectionPath(u: Url): String = u.encodedPath.let { if (it.endsWith("/")) it else "$it/" }

    /** Runs [block], turning dav4jvm's and the network's failures into [BackendException]s. */
    private suspend fun <T> call(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: BackendException) {
        throw e
    } catch (e: HttpException) {
        throw when (e.statusCode) {
            401 -> BackendException.Unauthorized()
            403 -> BackendException.NotWritable()
            404, 410 -> BackendException.NotFound()
            423 -> BackendException.Locked()
            405, 501 -> BackendException.Unsupported("HTTP ${e.statusCode}")
            else -> BackendException.BadAnswer(e.statusCode, e.message ?: "")
        }
    } catch (e: DavException) {
        throw BackendException.BadAnswer(e.statusCode ?: 0, e.message ?: "Not a CalDAV answer")
    } catch (e: IOException) {
        throw NextcloudNotesApi.networkError(e)
    }

    companion object {
        /** Nextcloud's WebDAV/CalDAV address, after the server address. */
        const val NEXTCLOUD_DAV_PATH = "/remote.php/dav/"

        /** Tasks fetched per request. */
        const val MULTIGET_SIZE = 50

        private fun quoted(etag: String) = if (etag.startsWith("\"") || etag.startsWith("W/")) etag else "\"$etag\""

        /** Apple's / Nextcloud's list order (`<x1:calendar-order>`), not built into dav4jvm. */
        val CALENDAR_ORDER = Property.Name(CalDAV.NS_APPLE_ICAL, "calendar-order")

        /** Nextcloud's owner of a calendar (`<oc:owner-principal>`, e.g. `principals/users/sam`) and their name. */
        val OWNER_PRINCIPAL = Property.Name("http://owncloud.org/ns", "owner-principal")
        val OWNER_DISPLAY_NAME = Property.Name("http://nextcloud.com/ns", "owner-displayname")

        private val LIST_PROPS = arrayOf(
            WebDAV.ResourceType, WebDAV.DisplayName, CalDAV.CalendarColor, CalDAV.SupportedCalendarComponentSet,
            CalDAV.GetCTag, WebDAV.SyncToken, WebDAV.CurrentUserPrivilegeSet, CALENDAR_ORDER, OWNER_PRINCIPAL, OWNER_DISPLAY_NAME,
        )

        /** A list's address from its name: lower case letters, digits and dashes (Nextcloud's own apps do the same). */
        fun slug(name: String): String {
            val plain = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            val s = plain.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).trim('-')
            return s.ifEmpty { "list" }
        }

        private fun xmlText(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

        @Volatile private var registered = false

        private fun registerExtraProperties() {
            if (registered) return
            synchronized(this) {
                if (!registered) {
                    PropertyRegistry.register(CalendarOrder.Factory)
                    PropertyRegistry.register(OwnerPrincipal.Factory)
                    PropertyRegistry.register(OwnerDisplayName.Factory)
                    registered = true
                }
            }
        }
    }
}

/** `calendar-order`: a number (sometimes written with decimals); null when it isn't one. */
internal data class CalendarOrder(val order: Int?) : Property {
    object Factory : PropertyFactory {
        override fun getName() = CalDavTasks.CALENDAR_ORDER
        override fun create(parser: XmlPullParser) = CalendarOrder(XmlReader(parser).readText()?.trim()?.toDoubleOrNull()?.toInt())
    }
}

/** Nextcloud's `owner-principal`: plain text (`principals/users/sam`), or an href inside. */
internal data class OwnerPrincipal(val path: String?) : Property {
    object Factory : PropertyFactory {
        override fun getName() = CalDavTasks.OWNER_PRINCIPAL
        override fun create(parser: XmlPullParser): OwnerPrincipal {
            // Text, or a <d:href> child: read everything inside as text.
            val depth = parser.depth
            val text = StringBuilder()
            var type = parser.eventType
            while (!(type == XmlPullParser.END_TAG && parser.depth == depth)) {
                if (type == XmlPullParser.TEXT) text.append(parser.text)
                type = parser.next()
            }
            return OwnerPrincipal(text.toString().trim().ifEmpty { null })
        }
    }
}

/** Nextcloud's `owner-displayname`. */
internal data class OwnerDisplayName(val name: String?) : Property {
    object Factory : PropertyFactory {
        override fun getName() = CalDavTasks.OWNER_DISPLAY_NAME
        override fun create(parser: XmlPullParser) = OwnerDisplayName(XmlReader(parser).readText()?.trim())
    }
}
