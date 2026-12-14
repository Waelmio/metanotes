package app.metanotes.fakeserver

import java.net.URLDecoder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest

/**
 * The fake server's control page, on plain http://localhost only: see the notes "on the server" and change
 * them, to make the phone follow, and to make conflicts and errors on demand (lock one note, revoke the login, slow answers). Plain HTML forms,
 * no JavaScript. Every form posts and comes back to the page.
 */
class ControlPage(private val store: FakeNotesStore, private val logins: FakeLogins, private val server: FakeServer) : Dispatcher() {
    private val tasks get() = server.tasks
    private val apiUrl get() = "https://10.0.2.2:${server.apiPort}"
    private val selfUrl get() = "https://10.0.2.2:${server.selfSignedPort}"

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        if (request.method == "GET" && path == "/") return html(page())
        if (request.method == "GET" && path == "/qr.png") {
            // The QR code as a picture, to put on the phone for "Read it from a picture" (adb push).
            val qr = logins.lastQr ?: return MockResponse.Builder().code(404).body("No QR code made yet").build()
            return MockResponse.Builder().addHeader("Content-Type", "image/png").body(okio.Buffer().write(FakeLogins.qrPng(qr))).build()
        }
        if (request.method == "GET" && path == "/file") {
            // A picture "on the server", to look at from the control page.
            val name = request.url.queryParameter("path") ?: ""
            val bytes = store.fileBytes(name) ?: return MockResponse.Builder().code(404).body("No such file").build()
            val type = when (name.substringAfterLast('.').lowercase()) {
                "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "gif" -> "image/gif"; "webp" -> "image/webp"
                else -> "application/octet-stream"
            }
            return MockResponse.Builder().addHeader("Content-Type", type).body(okio.Buffer().write(bytes)).build()
        }
        if (request.method != "POST") return MockResponse.Builder().code(404).body("Not found").build()
        val form = parseForm(request.body?.utf8() ?: "")
        val id = form["id"]?.toLongOrNull()
        when (path) {
            "/note/save" -> if (id != null) {
                store.setLocked(id, form["locked"] == "on")
                val old = store.get(id)
                val changed = old != null && (
                    (form["content"] ?: old.content).replace("\r\n", "\n") != old.content ||
                        FakeNotesStore.tidyCategory(form["category"] ?: old.category) != old.category ||
                        (form["favorite"] == "on") != old.favorite || (form["readonly"] == "on") != old.readonly ||
                        (form["error"] == "on") != old.error
                    )
                // Only a real change gets a new time and ETag (ticking "locked" alone changes nothing on the note).
                if (changed) store.change(id) {
                    it.copy(
                        content = (form["content"] ?: it.content).replace("\r\n", "\n"),
                        category = form["category"] ?: it.category,
                        favorite = form["favorite"] == "on",
                        readonly = form["readonly"] == "on",
                        error = form["error"] == "on",
                    )
                }
            }
            "/note/delete" -> if (id != null) store.delete(id)
            "/file/delete" -> form["path"]?.let { store.removeFile(it) }
            "/login/grant" -> form["token"]?.let { logins.grant(it) }
            "/apppassword/revoke" -> form["password"]?.let { logins.revoke(it) }
            "/apppassword/qr" -> {
                val p = logins.newAppPassword("QR code (made on the control page)")
                val to = if (form["server"] == "self") selfUrl else apiUrl
                logins.lastQr = FakeLogins.qrText(logins.user, p, to)
            }
            "/qr/hide" -> logins.lastQr = null
            "/selfsigned/switch" -> server.switchSelfSigned()
            "/note/add" -> store.add((form["content"] ?: "").replace("\r\n", "\n"), form["category"] ?: "")
            "/fill" -> store.addMany(form["count"]?.toIntOrNull()?.coerceIn(1, 5000) ?: 50)
            "/clear" -> store.clear()
            "/task/save" -> {
                val list = form["list"] ?: ""
                val name = form["name"] ?: ""
                val old = tasks.get(list, name)
                if (old != null) {
                    val summary = form["summary"] ?: ""
                    if (summary != (FakeIcs.value(old.ics, "SUMMARY") ?: "").replace("\\,", ",").replace("\\;", ";")) tasks.setSummary(list, name, summary)
                    val done = form["done"] == "on"
                    if (done != (FakeIcs.value(old.ics, "STATUS") == "COMPLETED")) tasks.setDone(list, name, done)
                    if ((form["due"] ?: "").trim() != (form["dueWas"] ?: "").trim()) tasks.setDue(list, name, form["due"] ?: "")
                }
            }
            "/task/raw" -> tasks.replace(form["list"] ?: "", form["name"] ?: "", form["ics"] ?: "")
            "/task/delete" -> tasks.delete(form["list"] ?: "", form["name"] ?: "", null)
            "/task/add" -> tasks.addTask(form["list"] ?: "", form["summary"]?.ifBlank { null } ?: "New task from the server")
            "/tasklist/save" -> {
                val id = form["list"] ?: ""
                tasks.setReadOnly(id, form["readonly"] == "on")
                form["name"]?.takeIf { it.isNotBlank() && it != tasks.list(id)?.name }?.let { tasks.rename(id, it) }
            }
            "/tasklist/add" -> form["name"]?.takeIf { it.isNotBlank() }?.let { n ->
                val id = n.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "list" } + "-" + (tasks.lists().size + 1)
                tasks.addList(id, n, form["color"]?.takeIf { it.matches(Regex("#[0-9A-Fa-f]{6}")) } ?: "#0082C9")
            }
            "/tasklist/remove" -> tasks.removeList(form["list"] ?: "")
            "/tasks/seed" -> tasks.seed()
            "/tasks/clear" -> tasks.clear()
            "/switches" -> {
                store.revoked = form["revoked"] == "on"
                store.locked = form["locked"] == "on"
                store.slowMillis = form["slow"]?.toLongOrNull()?.coerceIn(0, 60_000) ?: 0
                store.oldPictureNames = form["oldPictures"] == "on"
                tasks.tokensExpired = form["tokensExpired"] == "on"
                store.apiLevel = form["api"]?.let { runCatching { ApiLevel.valueOf(it) }.getOrNull() } ?: ApiLevel.CURRENT
            }
            else -> return MockResponse.Builder().code(404).body("Not found").build()
        }
        return MockResponse.Builder().code(303).addHeader("Location", "/").build()
    }

    private fun page(): String = buildString {
        append("<!DOCTYPE html><html><head><meta charset=utf-8><title>metanotes fake server</title><style>")
        append("body{font:15px system-ui,sans-serif;max-width:900px;margin:24px auto;padding:0 16px;color:#1b1b1f}")
        append("fieldset{border:1px solid #ccc;border-radius:10px;margin:14px 0;padding:10px 14px}")
        append("textarea{width:100%;height:110px;font:13px ui-monospace,monospace}input[type=text]{width:220px}")
        append(".meta{color:#666;font-size:13px}button{margin-right:6px}</style></head><body>")
        append("<h1>metanotes fake server</h1>")
        append("<p class=meta>On the phone: <b>${esc(apiUrl)}</b> (the debug app trusts its certificate)")
        if (server.selfSignedCertificates != null) append(" or <b>${esc(selfUrl)}</b> (self-signed)")
        append(" · user <b>${esc(logins.user)}</b> · web password <b>${esc(logins.webPassword)}</b></p>")
        logins.lastQr?.let { qr ->
            append("<fieldset><legend>App password QR code (like Nextcloud's Settings, Security, “Show QR code for mobile apps”)</legend>")
            append(FakeLogins.qrSvg(qr))
            append("<p class=meta>${esc(qr)} · <a href=/qr.png>as a picture</a></p><form method=post action=/qr/hide><button>Hide</button></form></fieldset>")
        }
        append("<fieldset><legend>Logins</legend>")
        val waiting = logins.waiting()
        if (waiting.isNotEmpty()) {
            append("<p><b>Browser logins waiting for approval</b></p>")
            for (f in waiting) {
                append("<form method=post action=/login/grant style='margin:4px 0'><input type=hidden name=token value='${esc(f.loginToken)}'>")
                append("${esc(f.appName)} · started ${java.time.Instant.ofEpochMilli(f.started).atZone(ZoneId.systemDefault()).toLocalTime().withNano(0)} <button>Grant access</button></form>")
            }
        }
        append("<p><b>App passwords</b> (Revoke = the app's login stops working: 401)</p>")
        for (a in logins.appPasswords()) {
            append("<form method=post action=/apppassword/revoke style='margin:4px 0'><input type=hidden name=password value='${esc(a.password)}'>")
            append("<code>${esc(a.password.take(5))}…</code> ${esc(a.name)} · made ${esc(a.made)} <button>Revoke</button></form>")
        }
        append("<form method=post action=/apppassword/qr>New app password with a QR code for <select name=server><option value=api>${esc(apiUrl)}</option>")
        if (server.selfSignedCertificates != null) append("<option value=self>${esc(selfUrl)}</option>")
        append("</select> <button>Make</button></form>")
        server.selfSignedCertificates?.let { (a, b) ->
            val now = if (server.selfSignedB) "B" else "A"
            append("<p><b>Self-signed certificate on ${esc(selfUrl)}</b>: now <b>$now</b>")
            append("<br><span class=meta>A: ${server.fingerprint(a)}<br>B: ${server.fingerprint(b)}</span></p>")
            append("<form method=post action=/selfsigned/switch><button>Switch to ${if (now == "A") "B" else "A"} (the server's certificate changes)</button></form>")
        }
        append("</fieldset>")
        append("<form method=post action=/switches><fieldset><legend>Server behaviour</legend>")
        append("<label><input type=checkbox name=revoked ${if (store.revoked) "checked" else ""}> Login revoked (401)</label><br>")
        append("<label><input type=checkbox name=locked ${if (store.locked) "checked" else ""}> Files locked (423)</label><br>")
        append("<label>Slow: wait <input type=text name=slow value=${store.slowMillis} style='width:70px'> ms before each answer</label><br>")
        append("<label>Notes app: <select name=api>")
        for (l in ApiLevel.entries) {
            val name = when (l) {
                ApiLevel.CURRENT -> "current (API 1.4)"
                ApiLevel.NO_PICTURES -> "4.1 to 4.12.2 (API 1.3: no pictures)"
                ApiLevel.OLD -> "too old (API 1.1)"
                ApiLevel.NONE -> "not installed"
            }
            append("<option value=${l.name} ${if (store.apiLevel == l) "selected" else ""}>$name</option>")
        }
        append("</select></label><br>")
        append("<label><input type=checkbox name=oldPictures ${if (store.oldPictureNames) "checked" else ""}> Notes 6.0 or older: pictures get a random name next to the note, and can't be deleted one by one</label><br>")
        append("<span class=meta>Notes app settings (changed from the app): folder <b>${esc(store.notesPath)}</b>, new notes end in <b>${esc(store.fileSuffix)}</b></span><br>")
        append("<label><input type=checkbox name=tokensExpired ${if (tasks.tokensExpired) "checked" else ""}> Tasks: sync tokens expired (the app must read whole lists again)</label><br>")
        append("<button>Apply</button></fieldset></form>")
        append("<form method=post action=/note/add><fieldset><legend>New note</legend>")
        append("<textarea name=content placeholder='First line is the title'></textarea>")
        append("Folder <input type=text name=category> <button>Add</button></fieldset></form>")
        append("<form method=post action=/fill style='display:inline'><input type=text name=count value=50 style='width:60px'> <button>Add test notes</button></form>")
        append("<form method=post action=/clear style='display:inline'><button>Delete all notes</button></form>")
        val log = store.recentRequests()
        append("<details><summary>Last ${log.size} requests from the app</summary><pre class=meta>")
        for (l in log) append(esc(l)).append('\n')
        append("</pre></details>")
        taskSection()
        val notes = store.all()
        val files = store.allFiles()
        if (files.isNotEmpty()) {
            append("<h2>${files.size} pictures and files</h2><p class=meta>Paths inside the notes folder <b>${esc(store.notesPath)}</b>.</p>")
            for ((f, size) in files) {
                append("<form method=post action=/file/delete style='margin:4px 0'><input type=hidden name=path value='${esc(f)}'>")
                append("<a href='/file?path=${java.net.URLEncoder.encode(f, Charsets.UTF_8)}'>${esc(f)}</a> <span class=meta>${size / 1024} KB</span> <button>Delete</button></form>")
            }
        }
        append("<h2>${notes.size} notes</h2>")
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
        for (n in notes.sortedByDescending { it.modified }) {
            append("<form method=post action=/note/save><fieldset><legend>#${n.id} ${esc(n.title)}</legend>")
            append("<input type=hidden name=id value=${n.id}>")
            append("<textarea name=content>${esc(n.content)}</textarea>")
            append("Folder <input type=text name=category value='${esc(n.category)}'> ")
            append("<label><input type=checkbox name=favorite ${if (n.favorite) "checked" else ""}> favourite</label> ")
            append("<label><input type=checkbox name=readonly ${if (n.readonly) "checked" else ""}> read-only</label> ")
            append("<label><input type=checkbox name=error ${if (n.error) "checked" else ""}> server can't read it</label> ")
            append("<label><input type=checkbox name=locked ${if (store.isLocked(n.id)) "checked" else ""}> file locked (writes get 423)</label><br>")
            append("<span class=meta>file name “${esc(n.title)}” · changed ${fmt.format(Instant.ofEpochSecond(n.modified))} · etag ${n.etag.take(8)}</span><br>")
            append("<button>Save</button><button formaction=/note/delete>Delete</button>")
            append("</fieldset></form>")
        }
        append("</body></html>")
    }

    /** Task lists and tasks (CalDAV), as Nextcloud Tasks would see them. */
    private fun StringBuilder.taskSection() {
        val lists = tasks.lists()
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())
        append("<h2>Tasks: ${lists.size} calendars</h2>")
        append("<p class=meta>CalDAV at ${esc(apiUrl)}/remote.php/dav/ with the same login. Due: <code>2026-12-14 18:00</code> (this PC's time), <code>2026-12-14</code> (all day) or empty.</p>")
        append("<form method=post action=/tasks/seed style='display:inline'><button>Reset to the sample tasks</button></form>")
        append("<form method=post action=/tasks/clear style='display:inline'><button>Delete all calendars</button></form>")
        append("<form method=post action=/tasklist/add style='display:inline'> <input type=text name=name placeholder='New list name' style='width:140px'> <input type=text name=color value='#0082C9' style='width:70px'> <button>Add list</button></form>")
        for (l in lists) {
            append("<fieldset><legend><span style='color:${esc(l.color)}'>●</span> ${esc(l.name)} <span class=meta>(${esc(l.id)} · takes ${l.components.joinToString()} · ${esc(l.syncToken)})</span></legend>")
            append("<form method=post action=/tasklist/save><input type=hidden name=list value='${esc(l.id)}'>Name <input type=text name=name value='${esc(l.name)}'> ")
            append("<label><input type=checkbox name=readonly ${if (l.readOnly) "checked" else ""}> read-only for the app</label> <button>Save list</button><button formaction=/tasklist/remove>Remove list</button></form>")
            for (o in tasks.objects(l.id)) {
                if (!o.isTask) {
                    append("<p class=meta>Event ${esc(o.name)}: ${esc(FakeIcs.value(o.ics, "SUMMARY") ?: "")}</p>")
                    continue
                }
                val summary = (FakeIcs.value(o.ics, "SUMMARY") ?: "").replace("\\,", ",").replace("\\;", ";").replace("\\n", " ")
                val done = FakeIcs.value(o.ics, "STATUS") == "COMPLETED"
                val due = dueText(o.ics, fmt)
                val parent = FakeIcs.value(o.ics, "RELATED-TO")
                append("<form method=post action=/task/save style='margin:6px 0;padding-left:${if (parent != null) 28 else 0}px'>")
                append("<input type=hidden name=list value='${esc(l.id)}'><input type=hidden name=name value='${esc(o.name)}'><input type=hidden name=dueWas value='${esc(due)}'>")
                append("<label><input type=checkbox name=done ${if (done) "checked" else ""}></label> ")
                append("<input type=text name=summary value='${esc(summary)}' style='width:260px'> due <input type=text name=due value='${esc(due)}' style='width:130px'> ")
                append("<button>Save</button><button formaction=/task/delete>Delete</button> <span class=meta>etag ${o.etag.take(8)}</span>")
                append("<details><summary class=meta>Text (${esc(o.name)})</summary><textarea name=ics style='height:220px'>${esc(o.ics)}</textarea><button formaction=/task/raw>Save text as is</button></details>")
                append("</form>")
            }
            append("<form method=post action=/task/add><input type=hidden name=list value='${esc(l.id)}'><input type=text name=summary placeholder='New task' style='width:260px'> <button>Add task</button></form>")
            append("</fieldset>")
        }
    }

    /** The task's due date as typed on this page. */
    private fun dueText(ics: String, fmt: DateTimeFormatter): String {
        val unfolded = ics.replace("\r\n ", "")
        val line = unfolded.lineSequence().map { it.trimEnd('\r') }.firstOrNull { it.startsWith("DUE:") || it.startsWith("DUE;") } ?: return ""
        val v = line.substringAfter(':')
        return when {
            v.length == 8 -> "${v.substring(0, 4)}-${v.substring(4, 6)}-${v.substring(6, 8)}"
            v.endsWith("Z") -> fmt.format(java.time.LocalDateTime.parse(v.removeSuffix("Z"), DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")).toInstant(java.time.ZoneOffset.UTC))
            else -> {
                val zone = Regex("TZID=([^;:]+)").find(line)?.groupValues?.get(1)?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
                fmt.format(java.time.LocalDateTime.parse(v, DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")).atZone(zone))
            }
        }
    }

    private fun html(s: String) = MockResponse.Builder().code(200).addHeader("Content-Type", "text/html; charset=utf-8").body(s).build()

    companion object {
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

        fun parseForm(body: String): Map<String, String> = body.split('&').filter { it.isNotEmpty() }.associate { p ->
            val i = p.indexOf('=')
            val k = if (i < 0) p else p.substring(0, i)
            val v = if (i < 0) "" else p.substring(i + 1)
            URLDecoder.decode(k, Charsets.UTF_8) to URLDecoder.decode(v, Charsets.UTF_8)
        }
    }
}
