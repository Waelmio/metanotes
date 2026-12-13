package app.metanotes.backend

import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient

/** A server certificate, in the words the "Certificate not trusted" screen uses. */
data class CertificateInfo(
    /** SHA-256 fingerprint of the certificate, as `4F:2A:…` (32 pairs). */
    val sha256: String,
    /** Who it was issued to (the subject's common name, or the whole subject). */
    val issuedTo: String,
    /** Who signed it; the same as [issuedTo] for a self-signed certificate. */
    val issuedBy: String,
    /** The server names the certificate covers (subject alternative names). */
    val names: List<String>,
    /** Milliseconds since 1970. */
    val validFrom: Long,
    val validUntil: Long,
)

/** Fingerprints the user approved, by server ("host:port", see [CertificateTrust.serverKey]). */
fun interface ApprovedCertificates {
    /** The approved SHA-256 fingerprint for [server], or null. */
    fun approved(server: String): String?
}

/**
 * Thrown inside the TLS handshake when a certificate is neither trusted by the phone nor approved by the user.
 * [NextcloudNotesApi.networkError] finds it among the causes and turns it into [BackendException.Untrusted].
 */
class UntrustedCertificateException(
    val server: String?,
    val certificate: CertificateInfo,
    /** The fingerprint approved earlier for this server, if any: the certificate then *changed*. */
    val approvedBefore: String?,
    cause: Throwable?,
) : CertificateException("Certificate not trusted for $server (${certificate.sha256})", cause)

/**
 * The app's certificate rule: a certificate the phone trusts (its built-in authorities only, which is Android's
 * own setting) is accepted as usual. Any other certificate, for example a self-signed one, is accepted only if
 * the user approved **its exact SHA-256 fingerprint for this server** ("Trust this certificate"). A changed
 * certificate has another fingerprint, so it is refused until approved again.
 *
 * The approval also covers a certificate whose names don't match the address (a home server reached by its
 * number, say), because the user looked at that very certificate for that very address.
 *
 * [lastRefused] remembers the last certificate refused for each server, so the screen can show it.
 */
class CertificateTrust(
    private val approvals: ApprovedCertificates,
    /** The phone's normal trust check. Null = the platform's default (on Android: the network security config). */
    systemTrustManager: X509TrustManager? = null,
) {
    private val system: X509TrustManager = systemTrustManager ?: defaultTrustManager()
    private val refused = ConcurrentHashMap<String, UntrustedCertificateException>()
    /**
     * "host:port fingerprint" pairs let in only by an approval, so connections can be checked again later. Kept
     * after the approval is withdrawn: a later connection may resume the old TLS session without any check.
     */
    private val byApproval = ConcurrentHashMap.newKeySet<String>()

    val trustManager: X509TrustManager = object : X509ExtendedTrustManager() {
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) {
            val session = (socket as? SSLSocket)?.handshakeSession
            check(chain, session?.peerHost, session?.peerPort ?: -1) {
                val s = system
                if (s is X509ExtendedTrustManager) s.checkServerTrusted(chain, authType, socket) else s.checkServerTrusted(chain, authType)
            }
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) {
            check(chain, engine?.peerHost, engine?.peerPort ?: -1) {
                val s = system
                if (s is X509ExtendedTrustManager) s.checkServerTrusted(chain, authType, engine) else s.checkServerTrusted(chain, authType)
            }
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            check(chain, null, -1) { system.checkServerTrusted(chain, authType) }
        }

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) =
            throw CertificateException("Client certificates are not checked here")

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) =
            throw CertificateException("Client certificates are not checked here")

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
            throw CertificateException("Client certificates are not checked here")

        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
    }

    private inline fun check(chain: Array<X509Certificate>, host: String?, port: Int, systemCheck: () -> Unit) {
        try {
            systemCheck()
        } catch (e: CertificateException) {
            val leaf = chain.firstOrNull() ?: throw e
            val key = if (host != null && port > 0) serverKey(host, port) else null
            val fingerprint = fingerprint(leaf)
            val approved = key?.let(approvals::approved)
            if (approved != null && approved.equals(fingerprint, ignoreCase = true)) {
                byApproval += "$key $fingerprint"
                return
            }
            throw UntrustedCertificateException(key, info(leaf), approved, e).also { if (key != null) refused[key] = it }
        }
    }

    /** OkHttp's normal name check; on a mismatch, the certificate passes only if it is the approved one. */
    val hostnameVerifier: HostnameVerifier = run {
        val base = OkHttpClient().hostnameVerifier
        HostnameVerifier { host, session -> base.verify(host, session) || approvedFor(host, session) }
    }

    private fun approvedFor(host: String, session: SSLSession): Boolean {
        val leaf = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }.getOrNull() ?: return false
        val key = serverKey(host, session.peerPort)
        val fingerprint = fingerprint(leaf)
        val approved = approvals.approved(key)
        if (approved != null && approved.equals(fingerprint, ignoreCase = true)) {
            byApproval += "$key $fingerprint"
            return true
        }
        refused[key] = UntrustedCertificateException(key, info(leaf), approved, null)
        return false
    }

    /** The last certificate refused for [server] ("host:port"), with what was approved before. */
    fun lastRefused(server: String): UntrustedCertificateException? = refused[server]

    /** Forgets what was refused (after an approval, or for tests). */
    fun clearRefused(server: String) {
        refused.remove(server)
    }

    /**
     * The approval is checked when a connection opens, and OkHttp keeps connections open for reuse. So before
     * each request on a connection that only an approval let in, the approval is checked again: once it is gone
     * or changed (log out, a cancelled login), the connection is closed and the request fails as untrusted. A
     * new connection that resumes an earlier TLS session (no certificate check) is caught here the same way.
     */
    val recheck: Interceptor = Interceptor { chain ->
        // From the TLS session itself: OkHttp's own list is empty when no trusted authority signed the certificate.
        val session = (chain.connection()?.socket() as? SSLSocket)?.session
        val leaf = runCatching { session?.peerCertificates?.firstOrNull() as? X509Certificate }.getOrNull()
        if (leaf != null) {
            val url = chain.request().url
            val key = serverKey(url.host, url.port)
            val fingerprint = fingerprint(leaf)
            if ("$key $fingerprint" in byApproval) {
                val approved = approvals.approved(key)
                if (approved == null || !approved.equals(fingerprint, ignoreCase = true)) {
                    // Not reused, and not resumed either: a resumed TLS session skips the certificate check.
                    runCatching { session?.invalidate() }
                    runCatching { chain.connection()?.socket()?.close() }
                    val untrusted = UntrustedCertificateException(key, info(leaf), approved, null).also { refused[key] = it }
                    throw SSLPeerUnverifiedException("Approval withdrawn for $key").apply { initCause(untrusted) }
                }
            }
        }
        chain.proceed(chain.request())
    }

    /** Puts this rule into an OkHttp client. */
    fun applyTo(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), null) }
        return builder.sslSocketFactory(context.socketFactory, trustManager).hostnameVerifier(hostnameVerifier)
            .addNetworkInterceptor(recheck)
    }

    companion object {
        /** "host:port" for a server address such as `https://Cloud.Example.org/nextcloud` → `cloud.example.org:443`. */
        fun serverKey(serverUrl: String): String? = serverUrl.toHttpUrlOrNull()?.let { serverKey(it.host, it.port) }

        fun serverKey(host: String, port: Int): String = "${host.lowercase().trim('[', ']')}:$port"

        fun fingerprint(cert: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }

        fun info(cert: X509Certificate): CertificateInfo {
            val names = runCatching { cert.subjectAlternativeNames?.mapNotNull { it.getOrNull(1) as? String } }.getOrNull().orEmpty()
            return CertificateInfo(
                sha256 = fingerprint(cert),
                issuedTo = commonName(cert.subjectX500Principal.name),
                issuedBy = commonName(cert.issuerX500Principal.name),
                names = names,
                validFrom = cert.notBefore.time,
                validUntil = cert.notAfter.time,
            )
        }

        /** "CN=cloud.example.org,O=Example" → "cloud.example.org"; the whole name if it has no CN. */
        private fun commonName(dn: String): String =
            Regex("(?:^|,)\\s*CN=((?:\\\\,|[^,])*)").find(dn)?.groupValues?.get(1)?.replace("\\,", ",")?.trim()?.ifEmpty { null } ?: dn

        private fun defaultTrustManager(): X509TrustManager {
            val f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            f.init(null as KeyStore?)
            return f.trustManagers.filterIsInstance<X509TrustManager>().first()
        }
    }
}
