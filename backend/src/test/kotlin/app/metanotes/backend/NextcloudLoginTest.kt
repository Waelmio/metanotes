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
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

class NextcloudLoginTest {
    private lateinit var server: MockWebServer
    private val client = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()
    private val login = NextcloudLogin(client)

    @BeforeTest fun start() {
        server = MockWebServer()
        server.start()
    }

    @AfterTest fun stop() = server.close()

    private val base get() = server.url("/").toString().trimEnd('/')

    private fun answer(code: Int = 200, body: String = "") = server.enqueue(MockResponse.Builder().code(code).body(body).build())

    private fun startAnswer(host: String = base) = """{"poll":{"token":"tok123","endpoint":"$host/login/v2/poll"},"login":"$host/login/v2/flow/abc"}"""

    @Test fun startPostsAndReadsTheFlow() = runBlocking {
        answer(200, startAnswer())
        val flow = login.start(base)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/index.php/login/v2", req.url.encodedPath)
        assertEquals("$base/login/v2/flow/abc", flow.loginUrl)
        assertEquals("$base/login/v2/poll", flow.pollUrl)
        assertEquals("tok123", flow.token)
        assertFalse("tok123" in flow.toString())
    }

    @Test fun startInASubFolder() = runBlocking {
        answer(200, startAnswer("$base/nextcloud"))
        val flow = login.start("$base/nextcloud")
        assertEquals("/nextcloud/index.php/login/v2", server.takeRequest().url.encodedPath)
        assertEquals("$base/nextcloud/login/v2/poll", flow.pollUrl)
    }

    @Test fun addressesFromTheServerStayOnTheCheckedServer() = runBlocking {
        // A server behind a proxy may name itself with plain http:// or an inside name: the path is kept, the
        // scheme, host and port are the ones the user typed.
        answer(200, startAnswer("http://internal-name:8080"))
        val flow = login.start(base)
        assertEquals("$base/login/v2/flow/abc", flow.loginUrl)
        assertEquals("$base/login/v2/poll", flow.pollUrl)
        val https = NextcloudLogin.onServer("https://cloud.example.org".toHttpUrl(), "http://cloud.example.org/login/v2/flow/x?y=1")
        assertEquals("https://cloud.example.org/login/v2/flow/x?y=1", https.toString())
    }

    @Test fun startOnSomethingElseSaysNoNextcloud(): Unit = runBlocking {
        answer(404, "Not found")
        assertFailsWith<BackendException.NoNextcloud> { login.start(base) }
        answer(200, "<html>a web page</html>")
        assertFailsWith<BackendException.NoNextcloud> { login.start(base) }
        answer(200, """{"something":"else"}""")
        assertFailsWith<BackendException.NoNextcloud> { login.start(base) }
        answer(500, "oops")
        assertFailsWith<BackendException.BadAnswer> { login.start(base) }
    }

    @Test fun pollWaitsThenGetsTheCredentials() = runBlocking {
        answer(200, startAnswer())
        val flow = login.start(base)
        server.takeRequest()
        answer(404, "[]")
        assertNull(login.poll(flow))
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/login/v2/poll", req.url.encodedPath)
        assertEquals("token=tok123", req.body?.utf8())
        answer(200, """{"server":"$base","loginName":"alex","appPassword":"s3cret&:/ä"}""")
        val c = login.poll(flow)!!
        assertEquals(LoginCredentials(base, "alex", "s3cret&:/ä"), c)
        assertFalse("s3cret" in c.toString())
    }

    @Test fun waitingEndsWhenApproved() = runBlocking {
        val flow = LoginFlow("$base/flow", "$base/poll", "t")
        repeat(3) { answer(404, "[]") }
        answer(200, """{"server":"$base","loginName":"alex","appPassword":"pw"}""")
        val c = login.waitForApproval(flow, interval = 10.milliseconds)
        assertEquals("pw", c.appPassword)
        assertEquals(4, server.requestCount)
    }

    @Test fun waitingExpires(): Unit = runBlocking {
        val flow = LoginFlow("$base/flow", "$base/poll", "t")
        repeat(20) { answer(404, "[]") }
        assertFailsWith<BackendException.LoginExpired> { login.waitForApproval(flow, interval = 10.milliseconds, timeout = 50.milliseconds) }
    }

    @Test fun waitingCanBeCancelled() = runBlocking {
        val flow = LoginFlow("$base/flow", "$base/poll", "t")
        repeat(50) { answer(404, "[]") }
        val job = async { login.waitForApproval(flow, interval = 10.milliseconds) }
        delay(60)
        job.cancel()
        val asked = server.requestCount
        delay(60)
        assertEquals(asked, server.requestCount)
        assertTrue(job.isCancelled)
    }

    @Test fun waitingCarriesOnThroughAMomentWithoutNetwork() = runBlocking {
        // The server is gone for a moment (connection refused), then answers on the same port again.
        val port = server.port
        val flow = LoginFlow("$base/flow", "$base/poll", "t")
        server.close()
        var unreachable = false
        val waiting = async { login.waitForApproval(flow, interval = 30.milliseconds) { unreachable = it || unreachable } }
        delay(100)
        server = MockWebServer()
        server.enqueue(MockResponse.Builder().code(200).body("""{"server":"x","loginName":"alex","appPassword":"pw"}""").build())
        server.start(port)
        val c = withTimeout(5_000) { waiting.await() }
        assertEquals("pw", c.appPassword)
        assertTrue(unreachable)
    }

    @Test fun aBrokenPollAnswerNeverShowsItsText() = runBlocking {
        val flow = LoginFlow("$base/flow", "$base/poll", "t")
        answer(200, """{"loginName":"alex","appPassword":"leak-me""")
        val e = assertFailsWith<BackendException.BadAnswer> { login.poll(flow) }
        assertFalse("leak-me" in e.message.orEmpty())
        answer(500, "leak-me-too")
        val e2 = assertFailsWith<BackendException.BadAnswer> { login.poll(flow) }
        assertFalse("leak-me" in e2.message.orEmpty())
    }

    @Test fun revokeDeletesTheAppPassword(): Unit = runBlocking {
        answer(200, """{"ocs":{"meta":{"status":"ok","statuscode":200},"data":[]}}""")
        assertEquals(RevokeResult.Revoked, login.revokeAppPassword(base, "alex", "pw"))
        val req = server.takeRequest()
        assertEquals("DELETE", req.method)
        assertEquals("/ocs/v2.php/core/apppassword", req.url.encodedPath)
        assertEquals("true", req.headers["OCS-APIRequest"])
        assertEquals(okhttp3.Credentials.basic("alex", "pw", Charsets.UTF_8), req.headers["Authorization"])
        answer(401, "")
        assertEquals(RevokeResult.AlreadyGone, login.revokeAppPassword(base, "alex", "pw"))
        answer(403, "")
        assertEquals(RevokeResult.NotAnAppPassword, login.revokeAppPassword(base, "alex", "pw"))
        answer(500, "")
        assertFailsWith<BackendException.BadAnswer> { login.revokeAppPassword(base, "alex", "pw") }
    }
}

class NextcloudQrTest {
    private fun creds(text: String) = (NextcloudQr.parse(text) as QrResult.Login).credentials

    @Test fun readsAGoodCode() {
        val c = creds("nc://login/user:alex&password:Ab12-cd34-EF56&server:https://cloud.example.org")
        assertEquals(LoginCredentials("https://cloud.example.org", "alex", "Ab12-cd34-EF56"), c)
    }

    @Test fun serverWithSlashFolderAndPort() {
        assertEquals("https://cloud.example.org", creds("nc://login/user:a&password:p&server:https://cloud.example.org/").server)
        assertEquals("https://example.org:8443/nextcloud", creds("nc://login/user:a&password:p&server:https://example.org:8443/nextcloud/").server)
        assertEquals("https://example.org", creds("nc://login/user:a&password:p&server:example.org").server)
    }

    @Test fun specialCharactersStayIntact() {
        val c = creds("nc://login/user:alex.smith@example.org&password:a&b:c%20d+é/&server:https://cloud.example.org")
        assertEquals("alex.smith@example.org", c.loginName)
        assertEquals("a&b:c%20d+é/", c.password())
        val spaces = creds("nc://login/user:Alex Smith&password: x y &server:https://cloud.example.org\n")
        assertEquals("Alex Smith", spaces.loginName)
        assertEquals(" x y ", spaces.appPassword)
    }

    private fun LoginCredentials.password() = appPassword

    @Test fun missingPartsAndOtherCodes() {
        assertEquals(QrResult.NotALoginCode, NextcloudQr.parse("https://example.org"))
        assertEquals(QrResult.NotALoginCode, NextcloudQr.parse("WIFI:S:home;T:WPA;P:x;;"))
        assertEquals(QrResult.Incomplete, NextcloudQr.parse("nc://login/user:alex&server:https://x.org"))
        assertEquals(QrResult.Incomplete, NextcloudQr.parse("nc://login/password:p&user:alex&server:https://x.org"))
        assertEquals(QrResult.Incomplete, NextcloudQr.parse("nc://login/user:&password:p&server:https://x.org"))
        assertEquals(QrResult.Incomplete, NextcloudQr.parse("nc://login/user:a&password:&server:https://x.org"))
        assertEquals(QrResult.Incomplete, NextcloudQr.parse("nc://login/user:a&password:p&server:"))
        assertEquals(QrResult.Incomplete, NextcloudQr.parse("nc://login/user:a&password:p"))
        assertEquals(QrResult.PlainHttp, NextcloudQr.parse("nc://login/user:a&password:p&server:http://x.org"))
    }
}

class ServerAddressRulesTest {
    @Test fun addsHttpsAndTrims() {
        assertEquals("https://cloud.example.org", ServerAddressRules.normalize("  cloud.example.org/ "))
        assertEquals("https://cloud.example.org", ServerAddressRules.normalize("HTTPS://Cloud.Example.org"))
        assertEquals("https://example.org/nextcloud", ServerAddressRules.normalize("example.org/nextcloud/"))
        assertEquals("https://10.0.2.2:8443", ServerAddressRules.normalize("https://10.0.2.2:8443"))
        assertEquals("https://example.org/nextcloud", ServerAddressRules.normalize("https://example.org/nextcloud/remote.php/dav/files/alex/"))
    }

    @Test fun pastedBrowserAddressesLoseTheirPage() {
        assertEquals("https://cloud.example.org", ServerAddressRules.normalize("https://cloud.example.org/index.php/login"))
        assertEquals("https://example.org/nc", ServerAddressRules.normalize("example.org/nc/index.php/apps/notes/"))
    }

    @Test fun refusesPlainHttpAndNonsense() {
        assertNull(ServerAddressRules.normalize("http://cloud.example.org"))
        assertNull(ServerAddressRules.normalize("ftp://cloud.example.org"))
        assertNull(ServerAddressRules.normalize(""))
        assertNull(ServerAddressRules.normalize("   "))
        assertNull(ServerAddressRules.normalize("https://"))
        assertNull(ServerAddressRules.normalize("cloud.example.org/?x=1"))
        assertNull(ServerAddressRules.normalize("not an address"))
        assertNull(ServerAddressRules.normalize("https://user:pw@cloud.example.org"))
    }

    @Test fun sameServer() {
        assertTrue(ServerAddressRules.sameServer("cloud.example.org", "https://Cloud.example.org/"))
        assertTrue(ServerAddressRules.sameServer("https://cloud.example.org:443", "cloud.example.org"))
        assertFalse(ServerAddressRules.sameServer("cloud.example.org", "cloud.example.org:8443"))
        assertFalse(ServerAddressRules.sameServer("example.org/a", "example.org/b"))
        assertFalse(ServerAddressRules.sameServer("example.org", "other.org"))
    }
}
