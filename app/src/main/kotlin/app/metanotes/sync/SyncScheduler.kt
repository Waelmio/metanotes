package app.metanotes.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.metanotes.data.AppSettings
import app.metanotes.data.SyncRequests
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.NotesDatabase
import app.metanotes.di.ApplicationScope
import app.metanotes.pictures.PictureStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * When sync runs. Android's WorkManager runs the background work, even after the app is closed or the phone
 * restarted:
 * - every 15 minutes (or every hour, or never, as chosen in Settings) while there is a server account; 15 is
 *   the shortest Android allows;
 * - a few seconds after a change on the phone (each new change moves it back, so typing makes one request,
 *   not one per save), and only with a network: offline, it waits and runs when the network comes back;
 * - after a failed run that is worth retrying (no connection, file locked, server trouble), with growing waits.
 *
 * "Sync now", the app's start and a new login run at once instead (their result is shown on screen).
 *
 * **"Only on Wi-Fi"** ([WifiRule]) holds for all of these: the background work asks Android for an unmetered
 * network, a sync that runs stops when the Wi-Fi goes, and what is left goes out when it is back. Only a sync the
 * user asked for may run without Wi-Fi, after a question ([askWithoutWifi]).
 *
 * Requests that arrive while a sync runs don't queue up: they ask the running sync for one more round.
 */
@Singleton
class SyncScheduler @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val sync: NotesSync,
    private val db: NotesDatabase,
    private val settings: AppSettings,
    private val auto: AutoNetwork,
    @param:ApplicationScope private val scope: CoroutineScope,
    private val pictures: PictureStore,
) : SyncRequests {
    private val work: WorkManager get() = WorkManager.getInstance(context)

    override fun changed() = requestSoon()

    /** Syncs [delaySeconds] from now, once there is a network (Wi-Fi, if so chosen). A newer request replaces a waiting one. */
    fun requestSoon(delaySeconds: Long = SOON_SECONDS) {
        if (sync.runAgainIfRunning()) return
        scope.launch { enqueue(ExistingWorkPolicy.REPLACE, delaySeconds) }
    }

    private suspend fun enqueue(policy: ExistingWorkPolicy, delaySeconds: Long) {
        work.enqueueUniqueWork(SOON, policy, oneTime(delaySeconds, settings.syncWifiOnly.first()))
    }

    private val _askWithoutWifi = MutableStateFlow(false)

    /** True while the question "You're not on Wi-Fi. Sync once anyway?" is to be shown. */
    val askWithoutWifi: StateFlow<Boolean> = _askWithoutWifi

    /**
     * The user asked for a sync ("Sync now", or a login that needs one): runs now, outside WorkManager (the result
     * shows on screen). Waiting for Wi-Fi, it asks first; offline it just tries, so the answer says what is wrong.
     */
    fun syncNow(): Job = scope.launch { refresh() }

    /** [syncNow], waiting for its result; null if the question about Wi-Fi is asked instead. */
    suspend fun refresh(): SyncResult? {
        if (auto.waitingNow()) {
            _askWithoutWifi.value = true
            return null
        }
        return run(fromWorker = false, anyNetwork = true)
    }

    /** The answer to [askWithoutWifi]. Yes: this one sync may use any network. */
    fun answerWithoutWifi(yes: Boolean) {
        _askWithoutWifi.value = false
        if (yes) scope.launch { run(fromWorker = false, anyNetwork = true) }
    }

    /** The sync when the app opens: now, or once there is Wi-Fi. */
    fun syncOnOpen(): Job = scope.launch { run(fromWorker = false) }

    /**
     * One sync, plus what it leaves to do: a request it couldn't serve, or a retry when the network is back. Without
     * [anyNetwork] it keeps to "Only on Wi-Fi": [SyncResult.WaitsForWifi] when it may not run, or had to stop.
     */
    suspend fun run(fromWorker: Boolean, anyNetwork: Boolean = false): SyncResult {
        val r = if (anyNetwork) sync.sync() else auto.whileAllowed { sync.sync() } ?: SyncResult.WaitsForWifi
        when {
            // (The worker waits by its own rule and tries again.)
            r == SyncResult.WaitsForWifi -> if (!fromWorker) enqueue(ExistingWorkPolicy.KEEP, 0)
            sync.takeLeftover() -> requestSoon()
            // (The worker retries by itself, with growing waits.)
            !fromWorker && SyncWork.retryable(r) -> {
                val offline = r is SyncResult.Failed && r.reason == SyncFailure.OFFLINE
                enqueue(ExistingWorkPolicy.KEEP, if (offline) 0 else RETRY_SECONDS)
            }
        }
        // After the sync, not in it: many pictures take a while, and changes must not wait for them.
        if ((r is SyncResult.Done || r == SyncResult.NothingNew) && settings.downloadAllPictures.first()) {
            db.accounts().current()?.let { pictures.downloadAll(it.id) }
        }
        return r
    }

    /** Follows the account: background sync while there is a server account, none otherwise. Called once by the app. */
    fun start() {
        scope.launch {
            val server = db.accounts().observeCurrent().map { it?.type == AccountType.NEXTCLOUD }
            var wifiBefore: Boolean? = null
            combine(server, settings.syncWifiOnly, settings.syncInterval) { s, wifi, every -> Triple(s, wifi, every) }
                .distinctUntilChanged()
                .collect { (hasServer, wifiOnly, every) ->
                    val minutes = every.minutes
                    if (hasServer && minutes == null) {
                        // "Sync in background: Off": no periodic sync. Changes are still sent soon after you make them.
                        work.cancelUniqueWork(PERIODIC)
                    } else if (hasServer) {
                        val periodic = PeriodicWorkRequestBuilder<SyncWorker>(minutes!!, TimeUnit.MINUTES)
                            .setConstraints(network(wifiOnly))
                            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_SECONDS, TimeUnit.SECONDS)
                            .build()
                        work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, periodic)
                    } else {
                        work.cancelUniqueWork(PERIODIC)
                        work.cancelUniqueWork(SOON)
                    }
                    // "Only on Wi-Fi" switched: what waits to be sent follows the new choice.
                    if (hasServer && wifiBefore != null && wifiBefore != wifiOnly) {
                        work.enqueueUniqueWork(SOON, ExistingWorkPolicy.REPLACE, oneTime(0, wifiOnly))
                    }
                    wifiBefore = wifiOnly
                }
        }
    }

    private fun oneTime(delaySeconds: Long, wifiOnly: Boolean) = OneTimeWorkRequestBuilder<SyncWorker>()
        .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
        .setConstraints(network(wifiOnly))
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_SECONDS, TimeUnit.SECONDS)
        .build()

    private fun network(wifiOnly: Boolean) =
        Constraints.Builder().setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build()

    companion object {
        const val SOON = "sync-soon"
        const val PERIODIC = "sync-periodic"
        /** After the editor saved (itself 1 s after typing stops): about 4 s after you stop typing. */
        const val SOON_SECONDS = 3L
        /** First wait before a retry; WorkManager doubles it each time (up to 5 hours). */
        const val RETRY_SECONDS = 30L
    }
}

/** Which results are worth trying again later by themselves; the others need you (log in again, allow access). */
object SyncWork {
    const val MAX_ATTEMPTS = 8

    fun retryable(r: SyncResult): Boolean = when (r) {
        is SyncResult.Done -> r.notSent > 0
        is SyncResult.Failed -> r.reason == SyncFailure.OFFLINE || r.reason == SyncFailure.LOCKED || r.reason == SyncFailure.SERVER
        SyncResult.WaitsForWifi -> true
        SyncResult.NothingNew, SyncResult.NoServer -> false
    }
}

/** The background job: one sync. Gets the app's parts through Hilt's entry point (no extra library needed). */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val scheduler = EntryPointAccessors.fromApplication(applicationContext, SyncEntryPoint::class.java).syncScheduler()
        val r = scheduler.run(fromWorker = true)
        return if (SyncWork.retryable(r) && runAttemptCount < SyncWork.MAX_ATTEMPTS) Result.retry() else Result.success()
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface SyncEntryPoint {
    fun syncScheduler(): SyncScheduler
}
