package app.metanotes.backend

import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate

/** The certificate rule: the phone's trusted authorities as usual; anything else only by its approved fingerprint. */
class CertificateTrustTest {
    private val ca = HeldCertificate.Builder().certificateAuthority(0).commonName("Trusted test CA").build()
    private val servers = mutableListOf<MockWebServer>()
    private val approvals = mutableMapOf<String, String>()
    private val trust = CertificateTrust(
        { approvals[it] },
        // "The phone's built-in authorities" for this test: only [ca].
        HandshakeCertificates.Builder().addTrustedCertificate(ca.certificate).build().trustManager,
    )
    private val client = trust.applyTo(OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS)).build()

    @AfterTest fun stop() = servers.forEach { it.close() }

    private fun serve(cert: HeldCertificate, vararg chain: java.security.cert.X509Certificate): MockWebServer {
        val s = MockWebServer()
        s.useHttps(HandshakeCertificates.Builder().heldCertificate(cert, *chain).build().sslSocketFactory())
        s.start()
        repeat(5) { s.enqueue(MockResponse.Builder().code(200).addHeader("X-Notes-API-Versions", "1.4").body("{}").build()) }
        servers += s
        return s
    }

    private fun check(s: MockWebServer) = runBlocking { NextcloudNotesApi(client, s.url("/").toString(), "a", "p").checkServer() }

    private fun key(s: MockWebServer) = CertificateTrust.serverKey(s.hostName, s.port)

    private fun selfSigned(name: String = "localhost") =
        HeldCertificate.Builder().commonName(name).addSubjectAlternativeName("localhost").addSubjectAlternativeName("127.0.0.1").build()

    @Test fun certificateFromATrustedAuthorityWorksAsUsual() {
        val cert = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").addSubjectAlternativeName("127.0.0.1").signedBy(ca).build()
        check(serve(cert, ca.certificate))
    }

    @Test fun selfSignedIsRefusedWithItsFingerprint() {
        val cert = selfSigned("cloud.example.org")
        val s = serve(cert)
        val e = assertFailsWith<BackendException.Untrusted> { check(s) }
        val refused = assertNotNull(e.refused)
        assertEquals(CertificateTrust.fingerprint(cert.certificate), refused.certificate.sha256)
        assertEquals(95, refused.certificate.sha256.length) // 32 pairs with colons
        assertEquals("cloud.example.org", refused.certificate.issuedTo)
        assertEquals("cloud.example.org", refused.certificate.issuedBy)
        assertTrue("localhost" in refused.certificate.names)
        assertNull(refused.approvedBefore)
        assertEquals(key(s), refused.server)
        assertEquals(refused.certificate, trust.lastRefused(key(s))?.certificate)
    }

    @Test fun approvedFingerprintIsTrustedForThatServerOnly() {
        val cert = selfSigned()
        val s = serve(cert)
        approvals[key(s)] = CertificateTrust.fingerprint(cert.certificate).lowercase() // case doesn't matter
        check(s)
        // The same certificate on another port (another server) is not covered by the approval.
        val other = serve(cert)
        assertFailsWith<BackendException.Untrusted> { check(other) }
    }

    @Test fun changedCertificateIsRefusedAndSaysWhatWasApproved() {
        val old = selfSigned()
        val s = serve(selfSigned())
        approvals[key(s)] = CertificateTrust.fingerprint(old.certificate)
        val e = assertFailsWith<BackendException.Untrusted> { check(s) }
        assertEquals(CertificateTrust.fingerprint(old.certificate), e.refused?.approvedBefore)
    }

    @Test fun wrongNameIsRefusedUnlessThatCertificateWasApproved() {
        // Signed by a trusted authority, but for another name: refused by the name check, and remembered.
        val cert = HeldCertificate.Builder().commonName("cloud.example.org").addSubjectAlternativeName("cloud.example.org").signedBy(ca).build()
        val s = serve(cert, ca.certificate)
        assertFailsWith<BackendException.Untrusted> { check(s) }
        val refused = assertNotNull(trust.lastRefused(key(s)))
        assertEquals(CertificateTrust.fingerprint(cert.certificate), refused.certificate.sha256)
        approvals[key(s)] = refused.certificate.sha256
        check(s)
    }

    @Test fun serverKeys() {
        assertEquals("cloud.example.org:443", CertificateTrust.serverKey("https://Cloud.Example.org/nextcloud"))
        assertEquals("10.0.2.2:8444", CertificateTrust.serverKey("https://10.0.2.2:8444"))
    }

    /** OkHttp reuses open connections without a new handshake: a withdrawn approval must still stop them. */
    @Test fun withdrawnApprovalStopsAnOpenConnection() {
        val cert = selfSigned()
        val s = serve(cert)
        approvals[key(s)] = CertificateTrust.fingerprint(cert.certificate)
        check(s)
        assertEquals(1, client.connectionPool.connectionCount()) // kept open for reuse
        approvals.remove(key(s))
        val e = assertFailsWith<BackendException.Untrusted> { check(s) }
        assertEquals(CertificateTrust.fingerprint(cert.certificate), e.refused?.certificate?.sha256)
        // A new connection asks again too, and approving again works.
        assertFailsWith<BackendException.Untrusted> { check(s) }
        approvals[key(s)] = CertificateTrust.fingerprint(cert.certificate)
        check(s)
    }
}
