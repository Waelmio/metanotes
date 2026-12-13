package app.metanotes.account

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.metanotes.backend.ApprovedCertificates
import app.metanotes.backend.CertificateTrust
import javax.inject.Inject
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/** The DataStore that holds the approved certificate fingerprints. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class CertificatesStore

/**
 * Certificates you approved with "Trust this certificate": one SHA-256 fingerprint per server ("host:port").
 * Only that exact certificate is trusted, only for that server; a changed certificate asks again. Kept in its
 * own small DataStore file, and in memory for the TLS check (which can't wait for a file).
 *
 * Certificate authorities added to the phone by hand are never trusted (Android's default for apps, decided
 * 2026-12-13): the phone's normal check uses the built-in authorities only (res/xml/network_security_config.xml).
 */
@Singleton
class TrustedCertificates @Inject constructor(@param:CertificatesStore private val store: DataStore<Preferences>) : ApprovedCertificates {
    @Volatile private var approved: Map<String, String> = runBlocking(Dispatchers.IO) {
        store.data.first().asMap().mapKeys { it.key.name }.mapValues { it.value.toString() }
    }

    /** The rule every web request of the app goes through (see [CertificateTrust]). */
    val trust = CertificateTrust(this)

    override fun approved(server: String): String? = approved[server]

    /** "Trust this certificate" for [server] ("host:port"): replaces an earlier approval. */
    suspend fun approve(server: String, sha256: String) {
        store.edit { it[stringPreferencesKey(server)] = sha256 }
        approved = approved + (server to sha256)
        trust.clearRefused(server)
    }

    /** Forgets the approval for [server] (log out, a cancelled login). */
    suspend fun forget(server: String) {
        store.edit { it.remove(stringPreferencesKey(server)) }
        approved = approved - server
    }
}
