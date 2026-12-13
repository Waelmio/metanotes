package app.metanotes.fakeserver

import java.util.Base64
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest

/**
 * The fake server's login endpoints, written from Nextcloud's developer documentation:
 * - Login Flow v2: `POST /index.php/login/v2` (start), the login page `GET /login/v2/flow/{token}` where you
 *   log in and tap "Grant access", and `POST /login/v2/poll` (404 until approved, then the app password once).
 * - `DELETE /ocs/v2.php/core/apppassword`: an app deletes its own app password (log out).
 * The addresses in the answers are built from the address the app used (its Host header), like Nextcloud does.
 */
class LoginPages(private val logins: FakeLogins) {
    /** The answer, or null if [request] is not a login request. */
    fun handle(request: RecordedRequest): MockResponse? {
        val path = request.url.encodedPath.removePrefix("/index.php")
        return when {
            path == "/login/v2" && request.method == "POST" -> start(request)
            path.startsWith("/login/v2/flow/") && request.method == "GET" -> page(path.removePrefix("/login/v2/flow/"), null)
            path == "/login/v2/grant" && request.method == "POST" -> grant(request)
            path == "/login/v2/poll" && request.method == "POST" -> poll(request)
            request.url.encodedPath == "/ocs/v2.php/core/apppassword" && request.method == "DELETE" -> revoke(request)
            else -> null
        }
    }

    private fun base(request: RecordedRequest) = "https://" + (request.headers["Host"] ?: "${request.url.host}:${request.url.port}")

    private fun start(request: RecordedRequest): MockResponse {
        val f = logins.startFlow(request.headers["User-Agent"] ?: "An app")
        val base = base(request)
        val body = buildJsonObject {
            put("poll", buildJsonObject {
                put("token", f.pollToken)
                put("endpoint", "$base/login/v2/poll")
            })
            put("login", "$base/login/v2/flow/${f.loginToken}")
        }
        return json(200, body.toString())
    }

    private fun grant(request: RecordedRequest): MockResponse {
        val form = ControlPage.parseForm(request.body?.utf8() ?: "")
        val token = form["token"] ?: return page("", null)
        if (logins.flow(token) == null) return page(token, null)
        return if (logins.grant(token, form["user"].orEmpty(), form["password"].orEmpty())) done()
        else page(token, "Wrong login or password.")
    }

    private fun poll(request: RecordedRequest): MockResponse {
        val token = ControlPage.parseForm(request.body?.utf8() ?: "")["token"].orEmpty()
        val password = logins.poll(token) ?: return json(404, "[]")
        return json(200, buildJsonObject {
            put("server", base(request))
            put("loginName", logins.user)
            put("appPassword", password)
        }.toString())
    }

    private fun revoke(request: RecordedRequest): MockResponse {
        if (request.headers["OCS-APIRequest"] != "true") return json(412, """{"message":"CSRF check failed"}""")
        val decoded = request.headers["Authorization"]?.removePrefix("Basic ")?.let {
            runCatching { String(Base64.getDecoder().decode(it.trim()), Charsets.UTF_8) }.getOrNull()
        } ?: return json(401, """{"message":"Current user is not logged in"}""")
        val colon = decoded.indexOf(':')
        if (colon < 0) return json(401, """{"message":"Current user is not logged in"}""")
        val user = decoded.substring(0, colon)
        val password = decoded.substring(colon + 1)
        if (user == logins.user && password == logins.webPassword) return json(403, """{"ocs":{"meta":{"status":"failure","statuscode":403,"message":"Password confirmation is required"},"data":[]}}""")
        if (!logins.valid(user, password)) return json(401, """{"message":"Current user is not logged in"}""")
        logins.revoke(password)
        return json(200, """{"ocs":{"meta":{"status":"ok","statuscode":200,"message":"OK"},"data":[]}}""")
    }

    private fun page(token: String, error: String?): MockResponse {
        val f = logins.flow(token)
        val body = if (f == null) {
            "<h1>Link expired</h1><p>This login link is no longer valid. Go back to the app and try again.</p>"
        } else buildString {
            append("<h1>Connect to your account</h1>")
            append("<p><b>${ControlPage.esc(f.appName)}</b> wants access to your account.</p>")
            if (error != null) append("<p class=err>${ControlPage.esc(error)}</p>")
            append("<form method=post action='/login/v2/grant'><input type=hidden name=token value='${ControlPage.esc(token)}'>")
            append("<label>Login<input name=user value='${ControlPage.esc(logins.user)}' autocapitalize=off autocorrect=off></label>")
            append("<label>Password<input name=password type=password autofocus></label>")
            append("<button>Grant access</button></form>")
            append("<p class=meta>Fake server: the web password is <b>${ControlPage.esc(logins.webPassword)}</b>. You can also grant access on the control page.</p>")
        }
        return html(body)
    }

    private fun done() = html("<h1>Account connected</h1><p>The app can now use your account. You can close this page and go back to the app.</p>")

    private fun html(content: String) = MockResponse.Builder().code(200).addHeader("Content-Type", "text/html; charset=utf-8").body(
        "<!DOCTYPE html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>" +
            "<title>metanotes fake server</title><style>body{font:16px system-ui,sans-serif;margin:0;background:#0082c9;color:#222}" +
            "main{background:#fff;max-width:420px;margin:40px auto;padding:24px;border-radius:12px}" +
            "label{display:block;margin:12px 0;font-weight:600}input{display:block;width:100%;box-sizing:border-box;font:16px system-ui;padding:10px;margin-top:4px;border:1px solid #999;border-radius:8px}" +
            "button{width:100%;padding:12px;font:700 16px system-ui;border:0;border-radius:24px;background:#0082c9;color:#fff;margin-top:8px}" +
            ".err{color:#b3261e;font-weight:600}.meta{color:#666;font-size:13px}.top{color:#fff;text-align:center;margin-top:24px;font-weight:700}</style></head>" +
            "<body><div class=top>metanotes fake server</div><main>$content</main></body></html>",
    ).build()

    private fun json(code: Int, body: String) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json; charset=utf-8").body(body).build()
}
