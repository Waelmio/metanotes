package app.metanotes.backend

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** What a login gives: the server, the login name and an app password. The password is never printed. */
class LoginCredentials(val server: String, val loginName: String, val appPassword: String) {
    override fun toString() = "LoginCredentials(server=$server, loginName=$loginName, appPassword=…)"
    override fun equals(other: Any?) =
        other is LoginCredentials && other.server == server && other.loginName == loginName && other.appPassword == appPassword
    override fun hashCode() = (server.hashCode() * 31 + loginName.hashCode()) * 31 + appPassword.hashCode()
}

/** A started browser login: the page to open, and where to ask whether it was approved. */
data class LoginFlow(
    /** The Nextcloud page where you log in and tap "Grant access". */
    val loginUrl: String,
    val pollUrl: String,
    /** The poll token. Not a password, but it fetches one once the login is approved: kept in memory only. */
    val token: String,
) {
    override fun toString() = "LoginFlow(loginUrl=$loginUrl, pollUrl=$pollUrl, token=…)"
}

/**
 * Nextcloud's login for apps, written from Nextcloud's developer documentation ("Login Flow v2"):
 * 1. `POST <server>/index.php/login/v2` gives a login page and a poll token.
 * 2. The login page opens in the browser; you log in there and tap "Grant access". Your Nextcloud password stays
 *    in the browser.
 * 3. The app asks `POST <poll endpoint>` with the token every couple of seconds: 404 while waiting, then once the
 *    server, the login name and a new app password (named after the app's User-Agent).
 *
 * Also: revoking an app password (log out), and reading the app-password QR code ([NextcloudQr]).
 *
 * Every function may throw [BackendException]. No answer body from these calls is ever put in an error
 * message, because the poll answer holds the app password.
 */
class NextcloudLogin(private val client: OkHttpClient) {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Starts a browser login on [serverUrl] (an https address, as [ServerAddressRules.normalize] gives it).
     * Throws [BackendException.NoNextcloud] if the address answers but isn't a Nextcloud.
     */
    suspend fun start(serverUrl: String): LoginFlow {
        val server = serverUrl.toHttpUrl()
        val url = server.newBuilder().addPathSegments("index.php/login/v2").build()
        val request = Request.Builder().url(url).header("Accept", "application/json").post(ByteArray(0).toRequestBody()).build()
        client.await(request).use { r ->
            if (r.code == 404 || r.code == 405) throw BackendException.NoNextcloud("HTTP ${r.code} for the login flow")
            if (!r.isSuccessful) throw BackendException.BadAnswer(r.code, "login flow start")
            val o = runCatching { json.parseToJsonElement(r.body.string()) as? JsonObject }.getOrNull()
                ?: throw BackendException.NoNextcloud("the login flow answer is not JSON")
            val poll = o["poll"] as? JsonObject
            val login = o.string("login")
            val endpoint = poll?.string("endpoint")
            val token = poll?.string("token")
            if (login == null || endpoint == null || token.isNullOrEmpty()) throw BackendException.NoNextcloud("the login flow answer lacks its parts")
            return LoginFlow(onServer(server, login).toString(), onServer(server, endpoint).toString(), token)
        }
    }

    /** Asks once whether the login was approved: the credentials, or null while still waiting. */
    suspend fun poll(flow: LoginFlow): LoginCredentials? {
        val body = FormBody.Builder().add("token", flow.token).build()
        val request = Request.Builder().url(flow.pollUrl).header("Accept", "application/json").post(body).build()
        client.await(request).use { r ->
            if (r.code == 404) return null
            if (!r.isSuccessful) throw BackendException.BadAnswer(r.code, "login flow poll")
            val o = runCatching { json.parseToJsonElement(r.body.string()) as? JsonObject }.getOrNull()
                ?: throw BackendException.BadAnswer(r.code, "the poll answer is not a JSON object")
            val loginName = o.string("loginName")
            val password = o.string("appPassword")
            if (loginName.isNullOrEmpty() || password.isNullOrEmpty()) throw BackendException.BadAnswer(r.code, "the poll answer lacks its parts")
            return LoginCredentials(o.string("server") ?: "", loginName, password)
        }
    }

    /**
     * Asks every [interval] until the login is approved, for at most [timeout] (Nextcloud forgets the request
     * after 20 minutes): then [BackendException.LoginExpired]. A failed connection is tried again; a certificate
     * or other refusal ends the wait. Cancel the coroutine to stop.
     */
    suspend fun waitForApproval(
        flow: LoginFlow,
        interval: Duration = POLL_INTERVAL,
        timeout: Duration = POLL_TIMEOUT,
        onUnreachable: (Boolean) -> Unit = {},
    ): LoginCredentials {
        val start = TimeSource.Monotonic.markNow()
        while (true) {
            try {
                val c = poll(flow)
                onUnreachable(false)
                if (c != null) return c
            } catch (e: BackendException.Unreachable) {
                onUnreachable(true) // no network for a moment: keep asking
            }
            if (start.elapsedNow() + interval > timeout) throw BackendException.LoginExpired()
            delay(interval)
        }
    }

    /**
     * Asks Nextcloud to delete the app password (log out). [RevokeResult.AlreadyGone] if the server no longer
     * accepts it anyway; [RevokeResult.NotAnAppPassword] if it is the account's real password, which can't be revoked.
     */
    suspend fun revokeAppPassword(serverUrl: String, loginName: String, password: String): RevokeResult {
        val url = serverUrl.toHttpUrl().newBuilder().addPathSegments("ocs/v2.php/core/apppassword")
            .addQueryParameter("format", "json").build()
        val request = Request.Builder().url(url)
            .header("Authorization", Credentials.basic(loginName, password, Charsets.UTF_8))
            .header("OCS-APIRequest", "true")
            .header("Accept", "application/json")
            .delete()
            .build()
        client.await(request).use { r ->
            return when {
                r.isSuccessful -> RevokeResult.Revoked
                r.code == 401 -> RevokeResult.AlreadyGone
                r.code == 403 -> RevokeResult.NotAnAppPassword
                else -> throw BackendException.BadAnswer(r.code, "revoking the app password")
            }
        }
    }

    companion object {
        val POLL_INTERVAL: Duration = 2.seconds
        val POLL_TIMEOUT: Duration = 20.minutes

        /**
         * The page and poll addresses Nextcloud gives are put on the address the user typed and checked: same
         * https host and port, only the path taken from Nextcloud. A server behind a proxy sometimes names itself
         * with plain http:// or an inside name; this keeps the login on the address whose certificate was checked,
         * and never sends you to a plain http:// page.
         */
        fun onServer(server: HttpUrl, given: String): HttpUrl {
            val g = given.toHttpUrlOrNull() ?: server.resolve(given) ?: throw BackendException.NoNextcloud("unusable address in the login flow answer")
            return server.newBuilder().encodedPath(g.encodedPath).encodedQuery(g.encodedQuery).fragment(null).build()
        }
    }
}

enum class RevokeResult { Revoked, AlreadyGone, NotAnAppPassword }

/** What a scanned code holds. */
sealed interface QrResult {
    data class Login(val credentials: LoginCredentials) : QrResult

    /** Not a Nextcloud login code at all (some other QR code). */
    data object NotALoginCode : QrResult

    /** A Nextcloud login code with a part missing or empty. */
    data object Incomplete : QrResult

    /** The code's server address is plain http://. */
    data object PlainHttp : QrResult
}

/**
 * Nextcloud's app-password QR code ("Show QR code for mobile apps" under Settings, Security):
 * `nc://login/user:alex&password:xxxxx&server:https://cloud.example.org`. This is Nextcloud's own format, not a
 * standard. Values are not encoded, so the parts are found by their markers: the user name runs to
 * `&password:`, the password to the last `&server:`, and the server is the rest. That keeps `&` and `:` inside a
 * password or user name intact.
 */
object NextcloudQr {
    private const val PREFIX = "nc://login/"

    fun parse(text: String): QrResult {
        val t = text.trim()
        if (!t.startsWith(PREFIX, ignoreCase = true)) return QrResult.NotALoginCode
        val rest = t.substring(PREFIX.length)
        if (!rest.startsWith("user:")) return QrResult.Incomplete
        val p = rest.indexOf("&password:")
        val s = rest.lastIndexOf("&server:")
        if (p < 0 || s < 0 || s < p) return QrResult.Incomplete
        val user = rest.substring("user:".length, p)
        val password = rest.substring(p + "&password:".length, s)
        val server = rest.substring(s + "&server:".length).trim()
        if (user.isEmpty() || password.isEmpty() || server.isEmpty()) return QrResult.Incomplete
        if (server.startsWith("http://", ignoreCase = true)) return QrResult.PlainHttp
        val address = ServerAddressRules.normalize(server) ?: return QrResult.Incomplete
        return QrResult.Login(LoginCredentials(address, user, password))
    }
}

/** Reading a typed server address: https only. */
object ServerAddressRules {
    /**
     * "cloud.example.org/" → "https://cloud.example.org"; a sub-folder is kept ("example.org/nextcloud").
     * Null for plain http://, another scheme, or text that isn't an address.
     */
    fun normalize(text: String): String? {
        val t = text.trim()
        if (t.isEmpty()) return null
        val withScheme = when {
            t.startsWith("https://", ignoreCase = true) -> t
            "://" in t -> return null
            else -> "https://$t"
        }
        val url = withScheme.toHttpUrlOrNull() ?: return null
        if (url.host.isEmpty() || url.query != null || url.fragment != null || url.username.isNotEmpty()) return null
        // "…/index.php/login" pasted from the browser, or the WebDAV address Nextcloud's Files shows
        // ("…/remote.php/dav/files/alex"): the server is the part before.
        val segments = url.pathSegments.filter { it.isNotEmpty() }
        val cut = segments.indexOfFirst { it == "index.php" || it == "remote.php" }.takeIf { it >= 0 } ?: segments.size
        return url.newBuilder().encodedPath("/").apply { segments.take(cut).forEach { addPathSegment(it) } }.build()
            .toString().trimEnd('/')
    }

    /** True if [a] and [b] name the same server (same host, port and folder). */
    fun sameServer(a: String, b: String): Boolean {
        val x = normalize(a)?.toHttpUrlOrNull() ?: return false
        val y = normalize(b)?.toHttpUrlOrNull() ?: return false
        return x.host == y.host && x.port == y.port && x.encodedPath.trimEnd('/') == y.encodedPath.trimEnd('/')
    }
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
