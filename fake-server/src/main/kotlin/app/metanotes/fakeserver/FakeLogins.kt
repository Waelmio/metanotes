package app.metanotes.fakeserver

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.security.SecureRandom
import java.time.LocalTime

/**
 * The fake server's logins, like Nextcloud's: one user with a web password (typed on the browser login page),
 * and any number of app passwords (what apps use). Browser logins follow Nextcloud's "Login Flow v2":
 * a flow is started, approved on its web page, and polled for once. Unapproved flows end after 20 minutes.
 */
class FakeLogins(
    val user: String = FakeServer.DEFAULT_USER,
    val webPassword: String = DEFAULT_WEB_PASSWORD,
    firstAppPassword: String = FakeServer.DEFAULT_PASSWORD,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    data class AppPassword(val password: String, val name: String, val made: String)

    /** A browser login waiting for approval. [loginToken] is in the page's address; [pollToken] is the app's. */
    data class Flow(val loginToken: String, val pollToken: String, val appName: String, val started: Long, val granted: AppPassword? = null)

    private val appPasswords = linkedMapOf(firstAppPassword to AppPassword(firstAppPassword, "Made at start", LocalTime.now().withNano(0).toString()))
    private val flows = linkedMapOf<String, Flow>()
    private val random = SecureRandom()

    /** The last app-password QR code made on the control page (the `nc://login/…` text), until hidden. */
    @Volatile var lastQr: String? = null

    @Synchronized fun valid(user: String, password: String) = user == this.user && password in appPasswords

    @Synchronized fun appPasswords(): List<AppPassword> = appPasswords.values.toList()

    @Synchronized fun newAppPassword(name: String): String {
        val p = (1..5).joinToString("-") { (1..5).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("") }
        appPasswords[p] = AppPassword(p, name, LocalTime.now().withNano(0).toString())
        return p
    }

    /** Deletes an app password, like "Revoke" in Nextcloud's Settings, Security (or the app logging out). */
    @Synchronized fun revoke(password: String): Boolean = appPasswords.remove(password) != null

    @Synchronized fun startFlow(appName: String): Flow {
        expire()
        val f = Flow(token(), token(), appName, clock())
        flows[f.loginToken] = f
        return f
    }

    @Synchronized fun flow(loginToken: String): Flow? {
        expire()
        return flows[loginToken]
    }

    @Synchronized fun waiting(): List<Flow> {
        expire()
        return flows.values.filter { it.granted == null }
    }

    /** "Grant access" on the login page (with the web password) or on the control page (no password needed). */
    @Synchronized fun grant(loginToken: String, user: String? = null, webPassword: String? = null): Boolean {
        val f = flow(loginToken) ?: return false
        if (user != null && (user != this.user || webPassword != this.webPassword)) return false
        if (f.granted == null) {
            val p = newAppPassword(f.appName)
            flows[loginToken] = f.copy(granted = appPasswords.getValue(p))
        }
        return true
    }

    /** The app asks: the new app password once approved (the flow is then gone), or null while waiting. */
    @Synchronized fun poll(pollToken: String): String? {
        expire()
        val f = flows.values.firstOrNull { it.pollToken == pollToken } ?: return null
        val granted = f.granted ?: return null
        flows.remove(f.loginToken)
        return granted.password
    }

    private fun expire() {
        val now = clock()
        flows.values.removeAll { now - it.started > FLOW_LIFETIME_MS }
    }

    private fun token() = (1..64).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")

    companion object {
        const val DEFAULT_WEB_PASSWORD = "fake-web-password"
        const val FLOW_LIFETIME_MS = 20 * 60 * 1000L
        private const val ALPHABET = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"

        /** Nextcloud's app-password QR code text. */
        fun qrText(user: String, password: String, server: String) = "nc://login/user:$user&password:$password&server:$server"

        /** [text] as a QR code in SVG (black squares on white, a quiet zone around), for the control page. */
        /** The QR code as a PNG picture (black on white, [scale] pixels per square). */
        fun qrPng(text: String, scale: Int = 8): ByteArray {
            val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 4))
            val w = m.width * scale
            val h = m.height * scale
            // A plain 8-bit greyscale PNG, written by hand (no java.awt: this code also runs on the phone in tests).
            val raw = java.io.ByteArrayOutputStream()
            for (y in 0 until h) {
                raw.write(0) // no filter
                for (x in 0 until w) raw.write(if (m[x / scale, y / scale]) 0 else 255)
            }
            val out = java.io.ByteArrayOutputStream()
            out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
            fun chunk(type: String, data: ByteArray) {
                val d = java.io.DataOutputStream(out)
                d.writeInt(data.size)
                val typed = type.toByteArray(Charsets.US_ASCII) + data
                d.write(typed)
                d.writeInt(java.util.zip.CRC32().apply { update(typed) }.value.toInt())
            }
            val header = java.nio.ByteBuffer.allocate(13).putInt(w).putInt(h).put(8).put(0).put(0).put(0).put(0).array()
            chunk("IHDR", header)
            val z = java.io.ByteArrayOutputStream()
            java.util.zip.DeflaterOutputStream(z).use { it.write(raw.toByteArray()) }
            chunk("IDAT", z.toByteArray())
            chunk("IEND", ByteArray(0))
            return out.toByteArray()
        }

        fun qrSvg(text: String, scale: Int = 6): String {
            val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 4))
            val path = StringBuilder()
            for (y in 0 until m.height) for (x in 0 until m.width) if (m[x, y]) path.append("M$x ${y}h1v1h-1z")
            val w = m.width
            return "<svg xmlns='http://www.w3.org/2000/svg' width='${w * scale}' height='${m.height * scale}' viewBox='0 0 $w ${m.height}' shape-rendering='crispEdges'>" +
                "<rect width='$w' height='${m.height}' fill='#fff'/><path d='$path' fill='#000'/></svg>"
        }
    }
}
