package app.metanotes.fakeserver

import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.util.Collections
import java.util.WeakHashMap
import javax.net.ssl.SSLSocketFactory
import java.util.concurrent.TimeUnit
import mockwebserver3.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate

/**
 * The fake Nextcloud: the Notes API over HTTPS, and the control page over plain HTTP, both on this PC only
 * (127.0.0.1). The virtual phone reaches the PC's 127.0.0.1 as 10.0.2.2, so nothing is open to the network.
 */
class FakeServer(
    val store: FakeNotesStore = FakeNotesStore(),
    /** Task lists and tasks (CalDAV); empty until [FakeTasksStore.seed] or the control page adds some. */
    val tasks: FakeTasksStore = FakeTasksStore(),
    val user: String = DEFAULT_USER,
    val password: String = DEFAULT_PASSWORD,
    private val ca: HeldCertificate,
    /** Two self-signed certificates ("A" and "B") for the second address; null = no second address. */
    private val selfSigned: Pair<HeldCertificate, HeldCertificate>? = null,
) : AutoCloseable {
    val logins = FakeLogins(user, firstAppPassword = password)
    private val api = MockWebServer()
    private var selfApi: MockWebServer? = null
    private var selfFactory: SwitchableSslSocketFactory? = null
    private val control = MockWebServer()
    private var selfPort = 0

    /** Which self-signed certificate the second address shows: false = A, true = B. */
    @Volatile var selfSignedB = false
        private set

    /** The server certificate, made fresh at each start and signed by [ca]. */
    val serverCertificate: HeldCertificate = HeldCertificate.Builder()
        .commonName("metanotes fake server")
        .addSubjectAlternativeName("10.0.2.2")
        .addSubjectAlternativeName("localhost")
        .addSubjectAlternativeName("127.0.0.1")
        .duration(30, TimeUnit.DAYS)
        .signedBy(ca)
        .build()

    fun start(apiPort: Int = 0, controlPort: Int = 0, selfSignedPort: Int = 0) {
        val certs = HandshakeCertificates.Builder().heldCertificate(serverCertificate, ca.certificate).build()
        api.useHttps(certs.sslSocketFactory())
        api.dispatcher = NotesApiDispatcher(store, logins, CalDavDispatcher(tasks, user))
        api.start(LOOPBACK, apiPort)
        if (selfSigned != null) startSelfSigned(selfSignedPort)
        control.dispatcher = ControlPage(store, logins, this)
        control.start(LOOPBACK, controlPort)
    }

    private fun startSelfSigned(port: Int) {
        val pair = selfSigned ?: return
        val factory = SwitchableSslSocketFactory(
            HandshakeCertificates.Builder().heldCertificate(pair.first).build().sslSocketFactory(),
            HandshakeCertificates.Builder().heldCertificate(pair.second).build().sslSocketFactory(),
        )
        val s = MockWebServer()
        s.useHttps(factory)
        s.dispatcher = NotesApiDispatcher(store, logins, CalDavDispatcher(tasks, user))
        s.start(LOOPBACK, port)
        selfApi = s
        selfFactory = factory
        selfPort = s.port
    }

    /**
     * Swaps the second address's certificate (A ↔ B), as if the server got a new self-signed certificate. The
     * same server keeps running (no new port); open connections are closed so the next request sees the change.
     */
    @Synchronized fun switchSelfSigned() {
        val f = selfFactory ?: return
        selfSignedB = !selfSignedB
        f.useSecond = selfSignedB
        f.closeOpen()
    }

    /** SHA-256 fingerprints, for the control page (to compare with what the app shows). */
    fun fingerprint(cert: HeldCertificate): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(cert.certificate.encoded).joinToString(":") { "%02X".format(it) }

    val selfSignedCertificates: Pair<HeldCertificate, HeldCertificate>? get() = selfSigned

    /** The server address as the PC sees it, for example `https://127.0.0.1:8443`. */
    val apiUrl: String get() = "https://127.0.0.1:${api.port}"
    /** The self-signed address as the PC sees it, for example `https://127.0.0.1:8444`. */
    val selfSignedUrl: String get() = "https://127.0.0.1:$selfPort"
    val apiPort: Int get() = api.port
    val selfSignedPort: Int get() = selfPort
    val controlUrl: String get() = "http://localhost:${control.port}"

    override fun close() {
        api.close()
        selfApi?.close()
        control.close()
    }

    companion object {
        /** 127.0.0.1 itself (Android's "loopback address" is the IPv6 one, ::1). The virtual phone's 10.0.2.2 leads here. */
        private val LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

        const val DEFAULT_USER = "alex"
        const val DEFAULT_PASSWORD = "fake-app-password"

        /** A certificate authority for tests only, kept in memory. */
        fun testCa(): HeldCertificate = HeldCertificate.Builder().certificateAuthority(0).commonName("metanotes test CA").build()

        /**
         * The certificate authority the debug app trusts, kept in [dir] (git-ignored) so it stays the same between
         * runs. Made the first time. Its private key never leaves this PC.
         */
        fun loadOrCreateCa(dir: File): HeldCertificate {
            val certFile = File(dir, CA_CERT)
            val keyFile = File(dir, "fake-server-ca-key.pem")
            if (certFile.exists() && keyFile.exists()) return HeldCertificate.decode(certFile.readText() + keyFile.readText())
            dir.mkdirs()
            val ca = HeldCertificate.Builder()
                .certificateAuthority(0)
                .commonName("metanotes fake server CA (this PC only)")
                .duration(3650, TimeUnit.DAYS)
                .build()
            certFile.writeText(ca.certificatePem())
            keyFile.writeText(ca.privateKeyPkcs8Pem())
            return ca
        }

        const val CA_CERT = "fake-server-ca.pem"

        /** A self-signed certificate for the second address, kept in [dir] (made the first time), named [name]. */
        fun loadOrCreateSelfSigned(dir: File, name: String): HeldCertificate {
            val file = File(dir, "self-signed-$name.pem")
            if (file.exists()) return HeldCertificate.decode(file.readText())
            dir.mkdirs()
            val cert = selfSigned(name, 3650)
            file.writeText(cert.certificatePem() + cert.privateKeyPkcs8Pem())
            return cert
        }

        /** A self-signed certificate for 10.0.2.2, localhost and 127.0.0.1 (no authority signs it). */
        fun selfSigned(name: String, days: Long = 30): HeldCertificate = HeldCertificate.Builder()
            .commonName("metanotes fake server (self-signed $name)")
            .addSubjectAlternativeName("10.0.2.2")
            .addSubjectAlternativeName("localhost")
            .addSubjectAlternativeName("127.0.0.1")
            .duration(days, TimeUnit.DAYS)
            .build()
    }
}

/** `./gradlew :fake-server:makeCa`: makes the certificate authority if it isn't there yet (the app's debug build asks for it). */
object MakeCa {
    @JvmStatic
    fun main(args: Array<String>) {
        val dir = File(args.getOrElse(0) { "local" })
        FakeServer.loadOrCreateCa(dir)
        println("Fake server certificate authority: ${File(dir, FakeServer.CA_CERT).absolutePath}")
    }
}

/**
 * `./gradlew :fake-server:run`: starts the fake server on ports 8443 (HTTPS with a certificate the debug app
 * trusts), 8444 (HTTPS with a self-signed certificate the app must be told to trust) and 8081 (control page).
 */
object Main {
    @JvmStatic
    fun main(args: Array<String>) {
        val apiPort = args.getOrNull(0)?.toIntOrNull() ?: 8443
        val controlPort = args.getOrNull(1)?.toIntOrNull() ?: 8081
        val selfPort = args.getOrNull(2)?.toIntOrNull() ?: 8444
        val store = FakeNotesStore().apply { seed() }
        val tasks = FakeTasksStore().apply { seed() }
        val dir = File("local")
        val selfSigned = FakeServer.loadOrCreateSelfSigned(dir, "A") to FakeServer.loadOrCreateSelfSigned(dir, "B")
        val server = FakeServer(store, tasks, ca = FakeServer.loadOrCreateCa(dir), selfSigned = selfSigned)
        server.start(apiPort, controlPort, selfPort)
        println("metanotes fake server is running.")
        println("  On the virtual phone: server https://10.0.2.2:$apiPort (trusted by debug builds) or https://10.0.2.2:$selfPort (self-signed)")
        println("  User ${server.user}, web password ${server.logins.webPassword}, app password ${server.password}")
        println("  Tasks (CalDAV): https://10.0.2.2:$apiPort/remote.php/dav/ with the same login")
        println("  Control page on this PC: ${server.controlUrl}")
        println("Stop it with Ctrl+C.")
        Thread.currentThread().join()
    }
}

/** Shows one of two certificates, chosen at each new connection; [closeOpen] ends the connections made so far. */
private class SwitchableSslSocketFactory(private val first: SSLSocketFactory, private val second: SSLSocketFactory) : SSLSocketFactory() {
    @Volatile var useSecond = false
    private val open: MutableSet<Socket> = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))
    private val current get() = if (useSecond) second else first

    fun closeOpen() {
        val now = synchronized(open) { open.toList().also { open.clear() } }
        for (s in now) runCatching { s.close() }
    }

    private fun <T : Socket> kept(s: T): T = s.also { open += it }

    override fun getDefaultCipherSuites(): Array<String> = current.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = current.supportedCipherSuites
    override fun createSocket(s: Socket, host: String?, port: Int, autoClose: Boolean): Socket = kept(current.createSocket(s, host, port, autoClose))
    override fun createSocket(host: String?, port: Int): Socket = kept(current.createSocket(host, port))
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = kept(current.createSocket(host, port, localHost, localPort))
    override fun createSocket(host: InetAddress?, port: Int): Socket = kept(current.createSocket(host, port))
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        kept(current.createSocket(address, port, localAddress, localPort))
}
