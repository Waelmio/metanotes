package app.metanotes.fakeserver

import javax.xml.parsers.DocumentBuilderFactory
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import org.w3c.dom.Element

/**
 * The fake Nextcloud's CalDAV, for tasks, written from RFC 4791 (CalDAV), RFC 6578 (sync-collection) and what
 * Nextcloud answers: `/remote.php/dav/` → principal `/remote.php/dav/principals/users/<user>/` → calendar home
 * `/remote.php/dav/calendars/<user>/` → one collection per list → one `.ics` per task. PROPFIND (depth 0 and 1),
 * REPORT `sync-collection` / `calendar-query` / `calendar-multiget`, GET, PUT (`If-Match`, `If-None-Match: *`,
 * 412), DELETE (`If-Match`). `/.well-known/caldav` redirects like Nextcloud's.
 *
 * Login and the "revoked", "locked" and "slow" switches are checked by [NotesApiDispatcher] before this runs.
 */
class CalDavDispatcher(private val tasks: FakeTasksStore, private val user: String) {
    private val principal = "$ROOT/principals/users/$user/"
    private val home = "$ROOT/calendars/$user/"

    fun handles(path: String) = path.startsWith(ROOT) || path.startsWith("/.well-known/caldav")

    fun handle(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        if (path.startsWith("/.well-known/caldav")) return MockResponse.Builder().code(301).addHeader("Location", "$ROOT/").build()
        val body = request.body?.utf8() ?: ""
        return when (request.method) {
            "PROPFIND" -> propfind(path, request.headers["Depth"] ?: "1", body)
            "REPORT" -> report(path, body)
            "GET" -> get(path)
            "PUT" -> put(path, request, body)
            "DELETE" -> delete(path, request)
            "MKCALENDAR" -> mkcalendar(path, body)
            "PROPPATCH" -> proppatch(path, body)
            "OPTIONS" -> MockResponse.Builder().code(200).addHeader("DAV", "1, 3, access-control, calendar-access, extended-mkcol").build()
            else -> text(405, "Method not allowed")
        }
    }

    // ---- PROPFIND ----

    private fun propfind(path: String, depth: String, body: String): MockResponse {
        val wanted = requestedProps(body)
        val p = path.ifEmpty { "/" }.let { if (it.endsWith("/") || it.endsWith(".ics")) it else "$it/" }
        val responses = StringBuilder()
        when {
            p == "$ROOT/" -> responses.append(response(p, wanted, rootProps()))
            p == principal -> responses.append(response(p, wanted, principalProps()))
            p == home -> {
                responses.append(response(p, wanted, collectionProps()))
                if (depth != "0") {
                    for (l in tasks.lists()) responses.append(response(listPath(l), wanted, listProps(l)))
                    // Nextcloud also has scheduling collections and a trash bin here: not calendars, the app must skip them.
                    responses.append(response("${home}inbox/", wanted, mapOf("d:resourcetype" to "<d:collection/><cal:schedule-inbox/>")))
                    responses.append(response("${home}trashbin/", wanted, mapOf("d:resourcetype" to "<d:collection/>")))
                }
            }
            p.startsWith(home) -> {
                val (listId, name) = split(p) ?: return text(404, "Not found")
                val l = tasks.list(listId) ?: return text(404, "Not found")
                if (name == null) {
                    responses.append(response(listPath(l), wanted, listProps(l)))
                    if (depth != "0") for (o in tasks.objects(listId)) responses.append(response(listPath(l) + o.name, wanted, objectProps(o, false)))
                } else {
                    val o = tasks.get(listId, name) ?: return text(404, "Not found")
                    responses.append(response(listPath(l) + o.name, wanted, objectProps(o, false)))
                }
            }
            else -> return text(404, "Not found")
        }
        return multistatus(responses.toString())
    }

    private fun rootProps() = mapOf(
        "d:resourcetype" to "<d:collection/>",
        "d:current-user-principal" to "<d:href>$principal</d:href>",
    )

    private fun principalProps() = mapOf(
        "d:resourcetype" to "<d:principal/>",
        "d:displayname" to esc(user),
        "d:current-user-principal" to "<d:href>$principal</d:href>",
        "cal:calendar-home-set" to "<d:href>$home</d:href>",
    )

    private fun collectionProps() = mapOf("d:resourcetype" to "<d:collection/>")

    private fun listProps(l: FakeTaskList) = mapOf(
        "d:resourcetype" to "<d:collection/><cal:calendar/>",
        "d:displayname" to esc(l.name),
        "x1:calendar-color" to "${l.color}FF",
        "x1:calendar-order" to l.order.toString(),
        "cal:supported-calendar-component-set" to l.components.joinToString("") { "<cal:comp name=\"$it\"/>" },
        "cs:getctag" to l.syncToken,
        "d:sync-token" to l.syncToken,
        "oc:owner-principal" to "principals/users/${l.owner ?: user}",
        "nc:owner-displayname" to esc(l.ownerName ?: user),
        "d:current-user-privilege-set" to (if (l.readOnly) "<d:privilege><d:read/></d:privilege>"
            else "<d:privilege><d:read/></d:privilege><d:privilege><d:write/></d:privilege><d:privilege><d:write-content/></d:privilege><d:privilege><d:write-properties/></d:privilege><d:privilege><d:bind/></d:privilege><d:privilege><d:unbind/></d:privilege>"),
    )

    private fun objectProps(o: FakeCalObject, withData: Boolean): Map<String, String> = buildMap {
        put("d:resourcetype", "")
        put("d:getetag", "\"${o.etag}\"")
        put("d:getcontenttype", "text/calendar; charset=utf-8; component=${if (o.isTask) "vtodo" else "vevent"}")
        if (withData) put("cal:calendar-data", esc(o.ics))
    }

    // ---- REPORT ----

    private fun report(path: String, body: String): MockResponse {
        val doc = parse(body) ?: return text(400, "Bad XML")
        val (listId, name) = split(path) ?: return text(404, "Not found")
        if (name != null) return text(400, "REPORT on a task")
        val l = tasks.list(listId) ?: return text(404, "Not found")
        val wanted = props(doc)
        return when (doc.localName) {
            "sync-collection" -> {
                val token = doc.getElementsByTagNameNS(DAV, "sync-token").item(0)?.textContent?.trim() ?: ""
                val (changed, removed, next) = tasks.changesSince(listId, token)
                    ?: return MockResponse.Builder().code(403).addHeader("Content-Type", XML)
                        .body("<?xml version=\"1.0\"?><d:error xmlns:d=\"DAV:\"><d:valid-sync-token/></d:error>").build()
                val out = StringBuilder()
                for (n in changed) tasks.get(listId, n)?.let { out.append(response(listPath(l) + n, wanted, objectProps(it, wanted.any { w -> w.second == "calendar-data" }))) }
                for (n in removed) out.append("<d:response><d:href>${listPath(l)}$n</d:href><d:status>HTTP/1.1 404 Not Found</d:status></d:response>")
                out.append("<d:sync-token>$next</d:sync-token>")
                multistatus(out.toString())
            }
            "calendar-query" -> {
                val compNames = (0 until doc.getElementsByTagNameNS(CAL, "comp-filter").length)
                    .map { (doc.getElementsByTagNameNS(CAL, "comp-filter").item(it) as Element).getAttribute("name") }
                val wantTasks = "VTODO" in compNames
                val wantEvents = "VEVENT" in compNames
                val out = StringBuilder()
                for (o in tasks.objects(listId)) {
                    if ((wantTasks && o.isTask) || (wantEvents && !o.isTask) || (!wantTasks && !wantEvents)) {
                        out.append(response(listPath(l) + o.name, wanted, objectProps(o, wanted.any { it.second == "calendar-data" })))
                    }
                }
                multistatus(out.toString())
            }
            "calendar-multiget" -> {
                val hrefs = doc.getElementsByTagNameNS(DAV, "href")
                val out = StringBuilder()
                for (i in 0 until hrefs.length) {
                    val h = hrefs.item(i).textContent.trim()
                    val o = split(h)?.let { (lid, n) -> if (lid == listId && n != null) tasks.get(lid, n) else null }
                    if (o == null) out.append("<d:response><d:href>${esc(h)}</d:href><d:status>HTTP/1.1 404 Not Found</d:status></d:response>")
                    else out.append(response(h, wanted, objectProps(o, true)))
                }
                multistatus(out.toString())
            }
            else -> text(501, "REPORT ${doc.localName} not supported")
        }
    }

    // ---- GET / PUT / DELETE ----

    private fun get(path: String): MockResponse {
        val (listId, name) = split(path) ?: return text(404, "Not found")
        val o = name?.let { tasks.get(listId, it) } ?: return text(404, "Not found")
        return MockResponse.Builder().code(200).addHeader("Content-Type", "text/calendar; charset=utf-8").addHeader("ETag", "\"${o.etag}\"").body(o.ics).build()
    }

    private fun put(path: String, request: RecordedRequest, body: String): MockResponse {
        val (listId, name) = split(path) ?: return text(404, "Not found")
        if (name == null) return text(405, "Not allowed on a list")
        val ifMatch = request.headers["If-Match"]?.trim()?.removePrefix("W/")?.trim('"')
        val mustBeNew = request.headers["If-None-Match"]?.trim() == "*"
        return when (val r = tasks.put(listId, name, body, ifMatch, mustBeNew)) {
            is FakeTasksStore.PutOutcome.Stored -> MockResponse.Builder().code(if (r.created) 201 else 204).addHeader("ETag", "\"${r.etag}\"").build()
            FakeTasksStore.PutOutcome.PreconditionFailed -> text(412, "Precondition failed")
            is FakeTasksStore.PutOutcome.Forbidden -> davError(403, r.why)
            is FakeTasksStore.PutOutcome.Bad -> text(400, r.why)
            FakeTasksStore.PutOutcome.NoList -> text(409, "No such calendar")
        }
    }

    private fun delete(path: String, request: RecordedRequest): MockResponse {
        val (listId, name) = split(path) ?: return text(404, "Not found")
        if (name == null) return when (tasks.deleteList(listId)) {
            FakeTasksStore.ListOutcome.Done -> MockResponse.Builder().code(204).build()
            FakeTasksStore.ListOutcome.NotFound -> text(404, "Not found")
            else -> davError(403, "need-privileges")
        }
        val ifMatch = request.headers["If-Match"]?.trim()?.removePrefix("W/")?.trim('"')
        return when (tasks.delete(listId, name, ifMatch)) {
            FakeTasksStore.DeleteOutcome.Deleted -> MockResponse.Builder().code(204).build()
            FakeTasksStore.DeleteOutcome.NotFound -> text(404, "Not found")
            FakeTasksStore.DeleteOutcome.PreconditionFailed -> text(412, "Precondition failed")
            FakeTasksStore.DeleteOutcome.Forbidden -> davError(403, "need-privileges")
        }
    }

    // ---- lists: MKCALENDAR / PROPPATCH ----

    private fun mkcalendar(path: String, body: String): MockResponse {
        val (listId, name) = split(path) ?: return text(403, "Not under the calendar home")
        if (name != null) return text(405, "Not a collection address")
        val doc = if (body.isBlank()) null else parse(body) ?: return text(400, "Bad XML")
        val values = doc?.let { setValues(it) } ?: emptyMap()
        val comps = doc?.getElementsByTagNameNS(CAL, "comp")?.let { n -> (0 until n.length).map { (n.item(it) as Element).getAttribute("name") }.toSet() }
            ?.ifEmpty { null } ?: setOf("VEVENT", "VTODO")
        val displayName = values[DAV to "displayname"] ?: listId
        return when (tasks.createList(listId, displayName, values[APPLE to "calendar-color"]?.let(::sixDigits), values[APPLE to "calendar-order"]?.trim()?.toDoubleOrNull()?.toInt(), comps)) {
            FakeTasksStore.ListOutcome.Done -> MockResponse.Builder().code(201).build()
            // Like sabre/dav: the address is taken.
            else -> text(405, "The resource you tried to create already exists")
        }
    }

    private fun proppatch(path: String, body: String): MockResponse {
        val (listId, name) = split(path) ?: return text(404, "Not found")
        if (name != null) return text(403, "Only lists here")
        val doc = parse(body) ?: return text(400, "Bad XML")
        val values = setValues(doc)
        val outcome = tasks.updateList(
            listId,
            values[DAV to "displayname"],
            values[APPLE to "calendar-color"]?.let(::sixDigits),
            values[APPLE to "calendar-order"]?.trim()?.toDoubleOrNull()?.toInt(),
        )
        if (outcome == FakeTasksStore.ListOutcome.NotFound) return text(404, "Not found")
        val status = if (outcome == FakeTasksStore.ListOutcome.Done) "HTTP/1.1 200 OK" else "HTTP/1.1 403 Forbidden"
        val props = values.keys.joinToString("") { (ns, n) -> PREFIXES[ns]?.let { "<$it:$n/>" } ?: "<x:$n xmlns:x=\"${esc(ns)}\"/>" }
        return multistatus("<d:response><d:href>${esc(path)}</d:href><d:propstat><d:prop>$props</d:prop><d:status>$status</d:status></d:propstat></d:response>")
    }

    /** The (namespace, name) → text of every property inside `<d:set><d:prop>`. */
    private fun setValues(doc: Element): Map<Pair<String, String>, String> {
        val out = LinkedHashMap<Pair<String, String>, String>()
        val sets = doc.getElementsByTagNameNS(DAV, "set")
        for (i in 0 until sets.length) {
            val prop = (sets.item(i) as Element).getElementsByTagNameNS(DAV, "prop").item(0) as? Element ?: continue
            val kids = prop.childNodes
            for (k in 0 until kids.length) {
                val e = kids.item(k) as? Element ?: continue
                out[(e.namespaceURI ?: "") to e.localName] = e.textContent
            }
        }
        return out
    }

    /** `#RRGGBBAA` (Apple's form) → `#RRGGBB`. */
    private fun sixDigits(c: String) = c.trim().let { if (it.length == 9 && it.startsWith("#")) it.take(7) else it }

    // ---- XML ----

    private fun listPath(l: FakeTaskList) = "$home${l.id}/"

    /** (list id, file name or null) for a path under the calendar home. */
    private fun split(path: String): Pair<String, String?>? {
        if (!path.startsWith(home)) return null
        val rest = path.removePrefix(home).trim('/')
        if (rest.isEmpty()) return null
        val parts = rest.split('/')
        return when (parts.size) {
            1 -> parts[0] to null
            2 -> parts[0] to java.net.URLDecoder.decode(parts[1], Charsets.UTF_8)
            else -> null
        }
    }

    private fun requestedProps(body: String): List<Pair<String, String>> {
        if (body.isBlank()) return ALL
        val doc = parse(body) ?: return ALL
        if (doc.getElementsByTagNameNS(DAV, "allprop").length > 0) return ALL
        return props(doc)
    }

    /** The (namespace, name) pairs inside the request's `<d:prop>`. */
    private fun props(doc: Element): List<Pair<String, String>> {
        val prop = doc.getElementsByTagNameNS(DAV, "prop").item(0) as? Element ?: return ALL
        val out = ArrayList<Pair<String, String>>()
        val kids = prop.childNodes
        for (i in 0 until kids.length) {
            val k = kids.item(i) as? Element ?: continue
            out += (k.namespaceURI ?: "") to k.localName
        }
        return out
    }

    /** One `<d:response>`: the wanted properties this resource has (200), and the ones it hasn't (404). */
    private fun response(href: String, wanted: List<Pair<String, String>>, have: Map<String, String>): String {
        val found = StringBuilder()
        val missing = StringBuilder()
        for ((ns, name) in wanted) {
            val prefix = PREFIXES[ns]
            val key = "$prefix:$name"
            val value = if (prefix != null) have[key] else null
            if (value != null) found.append("<$key>$value</$key>")
            else missing.append(if (prefix != null) "<$key/>" else "<x:$name xmlns:x=\"${esc(ns)}\"/>")
        }
        return buildString {
            append("<d:response><d:href>").append(esc(href)).append("</d:href>")
            if (found.isNotEmpty()) append("<d:propstat><d:prop>").append(found).append("</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>")
            if (missing.isNotEmpty()) append("<d:propstat><d:prop>").append(missing).append("</d:prop><d:status>HTTP/1.1 404 Not Found</d:status></d:propstat>")
            append("</d:response>")
        }
    }

    private fun multistatus(inner: String) = MockResponse.Builder().code(207).addHeader("Content-Type", XML)
        .body("<?xml version=\"1.0\" encoding=\"utf-8\"?><d:multistatus xmlns:d=\"DAV:\" xmlns:cal=\"$CAL\" xmlns:cs=\"$CS\" xmlns:x1=\"$APPLE\" xmlns:oc=\"$OC\" xmlns:nc=\"$NC\">$inner</d:multistatus>")
        .build()

    private fun davError(code: Int, condition: String) = MockResponse.Builder().code(code).addHeader("Content-Type", XML)
        .body("<?xml version=\"1.0\"?><d:error xmlns:d=\"DAV:\" xmlns:cal=\"$CAL\"><${if (condition.startsWith("need")) "d" else "cal"}:$condition/></d:error>").build()

    private fun text(code: Int, s: String) = MockResponse.Builder().code(code).addHeader("Content-Type", "text/plain; charset=utf-8").body(s).build()

    private fun parse(xml: String): Element? = runCatching {
        val f = DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = true
        // Not offered by Android's parser (the fake server also runs inside the phone tests), which reads no
        // outside entities anyway.
        runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        f.newDocumentBuilder().parse(xml.byteInputStream()).documentElement
    }.getOrNull()

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    companion object {
        const val ROOT = "/remote.php/dav"
        const val DAV = "DAV:"
        const val CAL = "urn:ietf:params:xml:ns:caldav"
        const val CS = "http://calendarserver.org/ns/"
        const val APPLE = "http://apple.com/ns/ical/"
        const val OC = "http://owncloud.org/ns"
        const val NC = "http://nextcloud.com/ns"
        const val XML = "application/xml; charset=utf-8"
        private val PREFIXES = mapOf(DAV to "d", CAL to "cal", CS to "cs", APPLE to "x1", OC to "oc", NC to "nc")
        private val ALL = listOf(
            DAV to "resourcetype", DAV to "displayname", DAV to "getetag", DAV to "getcontenttype", DAV to "current-user-principal",
            CAL to "calendar-home-set", CAL to "supported-calendar-component-set", CS to "getctag", DAV to "sync-token",
            APPLE to "calendar-color", APPLE to "calendar-order", DAV to "current-user-privilege-set",
            OC to "owner-principal", NC to "owner-displayname",
        )
    }
}
