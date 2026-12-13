package app.metanotes.fakeserver

import app.metanotes.backend.BackendException
import app.metanotes.backend.CertificateTrust
import app.metanotes.backend.NextcloudLogin
import app.metanotes.backend.NextcloudNotesApi
import app.metanotes.backend.NextcloudQr
import app.metanotes.backend.QrResult
import app.metanotes.backend.RevokeResult
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.tls.HandshakeCertificates

/** The app's login code against the fake server's Login Flow v2, app passwords and self-signed address, over HTTPS. */
class FakeLoginTest {
    private val ca = FakeServer.testCa()
    private val server = FakeServer(FakeNotesStore().apply { seed() }, ca = ca, selfSigned = FakeServer.selfSigned("A") to FakeServer.selfSigned("B"))
        .apply { start() }
    private val approvals = mutableMapOf<String, String>()
    private val trust = CertificateTrust({ approvals[it] }, HandshakeCertificates.Builder().addTrustedCertificate(ca.certificate).build().trustManager)
    private val client = trust.applyTo(OkHttpClient.Builder().followRedirects(false)).build()
    private val login = NextcloudLogin(client)

    @AfterTest fun stop() = server.close()

    private fun get(url: String) = client.newCall(Request.Builder().url(url).build()).execute().use { it.code to it.body.string() }

    private fun post(url: String, vararg form: Pair<String, String>) =
        client.newCall(Request.Builder().url(url).post(FormBody.Builder().apply { form.forEach { add(it.first, it.second) } }.build()).build())
            .execute().use { it.body.string() }

    @Test fun browserLoginGivesAWorkingAppPassword(): Unit = runBlocking {
        val flow = login.start(server.apiUrl)
        assertTrue(flow.loginUrl.startsWith(server.apiUrl + "/login/v2/flow/"))
        assertNull(login.poll(flow))
        val (code, page) = get(flow.loginUrl)
        assertEquals(200, code)
        assertTrue("Grant access" in page)
        val token = flow.loginUrl.substringAfterLast('/')
        // A wrong web password is refused on the page; the app keeps waiting.
        assertTrue("Wrong login or password" in post(server.apiUrl + "/login/v2/grant", "token" to token, "user" to "alex", "password" to "nope"))
        assertNull(login.poll(flow))
        assertTrue("Account connected" in post(server.apiUrl + "/login/v2/grant", "token" to token, "user" to "alex", "password" to FakeLogins.DEFAULT_WEB_PASSWORD))
        val c = assertNotNull(login.poll(flow))
        assertEquals("alex", c.loginName)
        assertEquals(server.apiUrl, c.server)
        // The new app password works for the Notes API; the flow is used up.
        NextcloudNotesApi(client, server.apiUrl, c.loginName, c.appPassword).checkServer()
        assertNull(login.poll(flow))
        // Log out: the app deletes its app password, which then stops working.
        assertEquals(RevokeResult.Revoked, login.revokeAppPassword(server.apiUrl, c.loginName, c.appPassword))
        assertFailsWith<BackendException.Unauthorized> { NextcloudNotesApi(client, server.apiUrl, c.loginName, c.appPassword).checkServer() }
        assertEquals(RevokeResult.AlreadyGone, login.revokeAppPassword(server.apiUrl, c.loginName, c.appPassword))
        assertEquals(RevokeResult.NotAnAppPassword, login.revokeAppPassword(server.apiUrl, "alex", FakeLogins.DEFAULT_WEB_PASSWORD))
    }

    @Test fun grantFromTheControlPageAndWaiting(): Unit = runBlocking {
        val flow = login.start(server.apiUrl)
        val waiting = server.logins.waiting().single()
        assertTrue(server.logins.grant(waiting.loginToken))
        val c = login.waitForApproval(flow)
        NextcloudNotesApi(client, server.apiUrl, c.loginName, c.appPassword).checkServer()
    }

    @Test fun revokedOnTheControlPage(): Unit = runBlocking {
        val api = NextcloudNotesApi(client, server.apiUrl, FakeServer.DEFAULT_USER, FakeServer.DEFAULT_PASSWORD)
        api.checkServer()
        server.logins.revoke(FakeServer.DEFAULT_PASSWORD)
        assertFailsWith<BackendException.Unauthorized> { api.checkServer() }
    }

    @Test fun qrCodeTextIsWhatTheAppReads() {
        val p = server.logins.newAppPassword("QR")
        val text = FakeLogins.qrText("alex", p, "https://10.0.2.2:8443")
        val read = NextcloudQr.parse(text) as QrResult.Login
        assertEquals("https://10.0.2.2:8443", read.credentials.server)
        assertEquals(p, read.credentials.appPassword)
        assertTrue(FakeLogins.qrSvg(text).startsWith("<svg"))
    }

    @Test fun selfSignedAddressNeedsApprovalAndAChangeAsksAgain(): Unit = runBlocking {
        val api = NextcloudNotesApi(client, server.selfSignedUrl, FakeServer.DEFAULT_USER, FakeServer.DEFAULT_PASSWORD)
        val e = assertFailsWith<BackendException.Untrusted> { api.checkServer() }
        val refused = assertNotNull(e.refused)
        assertEquals(server.fingerprint(server.selfSignedCertificates!!.first), refused.certificate.sha256)
        approvals[refused.server!!] = refused.certificate.sha256
        api.checkServer()
        // Login Flow on the approved address works too.
        login.start(server.selfSignedUrl)
        // The server's certificate changes: refused again, and the app can tell it changed.
        server.switchSelfSigned()
        val changed = assertFailsWith<BackendException.Untrusted> { api.checkServer() }
        assertEquals(refused.certificate.sha256, changed.refused?.approvedBefore)
        assertEquals(server.fingerprint(server.selfSignedCertificates!!.second), changed.refused?.certificate?.sha256)
        // A refused certificate isn't approved by anything else: the CA-signed address still works as usual.
        NextcloudNotesApi(client, server.apiUrl, FakeServer.DEFAULT_USER, FakeServer.DEFAULT_PASSWORD).checkServer()
        assertEquals(CertificateTrust.serverKey(server.selfSignedUrl), refused.server)
    }

    @Test fun controlPageShowsLoginsAndTheQrCode() {
        val control = OkHttpClient()
        val page = { control.newCall(Request.Builder().url(server.controlUrl).build()).execute().use { it.body.string() } }
        assertTrue("App passwords" in page())
        control.newCall(Request.Builder().url(server.controlUrl + "/apppassword/qr").post(FormBody.Builder().add("server", "self").build()).build()).execute().close()
        val withQr = page()
        assertTrue("<svg" in withQr)
        assertTrue("nc://login/user:alex&amp;password:" in withQr)
        assertEquals(2, server.logins.appPasswords().size)
    }

    @Test fun qrPictureReadsBack() {
        val text = FakeLogins.qrText("alex", "Abc-def", "https://10.0.2.2:8443")
        val img = javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(FakeLogins.qrPng(text)))
        val pixels = IntArray(img.width * img.height).also { img.getRGB(0, 0, img.width, img.height, it, 0, img.width) }
        val bitmap = com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(com.google.zxing.RGBLuminanceSource(img.width, img.height, pixels)))
        assertEquals(text, com.google.zxing.MultiFormatReader().decode(bitmap).text)
    }
}
