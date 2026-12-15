package app.metanotes.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import app.metanotes.BuildConfig
import app.metanotes.account.CertificatesStore
import app.metanotes.account.TrustedCertificates
import app.metanotes.backend.NextcloudLogin
import app.metanotes.data.CredentialsStore
import app.metanotes.data.DeleteHolds
import app.metanotes.data.SyncRequests
import app.metanotes.data.UndoDelete
import app.metanotes.sync.AccountBackends
import app.metanotes.sync.BackendProvider
import app.metanotes.sync.LocalNetwork
import app.metanotes.sync.LocalNetworkCheck
import app.metanotes.sync.SyncScheduler
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import okhttp3.OkHttpClient

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    /**
     * One web client for the whole app. It trusts what Android's own setting trusts
     * (res/xml/network_security_config.xml: the phone's built-in certificate authorities, and in debug builds also
     * the fake server's), plus each certificate you approved by its fingerprint for its server
     * ([TrustedCertificates]). A redirect from https to plain http is never followed. The User-Agent is also the
     * name Nextcloud gives the app password ("MetaNotes/0.1 (Android)" under Settings, Security).
     */
    @Provides
    @Singleton
    fun okHttp(certificates: TrustedCertificates): OkHttpClient = certificates.trust.applyTo(OkHttpClient.Builder())
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", "MetaNotes/${BuildConfig.VERSION_NAME} (Android)").build())
        }
        .build()

    @Provides
    @Singleton
    fun nextcloudLogin(client: OkHttpClient): NextcloudLogin = NextcloudLogin(client)

    /** Approved certificate fingerprints, in their own file. */
    @Provides
    @Singleton
    @CertificatesStore
    fun certificatesDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create { context.preferencesDataStoreFile("trusted_certificates") }

    /** Encrypted passwords only, in their own file (left out of backups, see res/xml/data_extraction_rules.xml). */
    @Provides
    @Singleton
    @CredentialsStore
    fun credentialsDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create { context.preferencesDataStoreFile("credentials") }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class BackendModule {
    @Binds
    abstract fun backendProvider(impl: AccountBackends): BackendProvider

    @Binds
    abstract fun localNetworkCheck(impl: LocalNetwork): LocalNetworkCheck

    @Binds
    abstract fun syncRequests(impl: SyncScheduler): SyncRequests

    @Binds
    abstract fun autoNetwork(impl: app.metanotes.sync.WifiRule): app.metanotes.sync.AutoNetwork

    @Binds
    abstract fun deleteHolds(impl: UndoDelete): DeleteHolds

    @Binds
    abstract fun tasksBackendProvider(impl: AccountBackends): app.metanotes.sync.TasksBackendProvider

    @Binds
    abstract fun tasksSyncStep(impl: app.metanotes.sync.TasksSync): app.metanotes.sync.TasksSyncStep

    @Binds
    abstract fun taskDeleteHolds(impl: app.metanotes.data.TaskUndo): app.metanotes.data.TaskDeleteHolds
}
