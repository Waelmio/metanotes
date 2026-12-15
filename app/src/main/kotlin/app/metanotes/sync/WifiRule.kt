package app.metanotes.sync

import app.metanotes.data.AppSettings
import app.metanotes.di.ApplicationScope
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Whether the app may use the network **by itself** now. With "Only on Wi-Fi" on, it may only on Wi-Fi (or another
 * network that isn't metered): every sync the user didn't tap for, and loading a note's pictures, ask here first.
 * What the user does directly (log in, Manage lists, the notes folder) doesn't ask.
 */
interface AutoNetwork {
    suspend fun allowedNow(): Boolean

    /** [allowedNow], and each change of it. */
    val allowed: Flow<Boolean>

    /** Not allowed only because of "Only on Wi-Fi" (there is a network): asking the user makes sense. */
    suspend fun waitingNow(): Boolean

    /** No rule (tests, and simple callers). */
    object Always : AutoNetwork {
        override suspend fun allowedNow() = true
        override val allowed: Flow<Boolean> = MutableStateFlow(true)
        override suspend fun waitingNow() = false
    }
}

/** Runs [block] as long as the network may be used; null if it may not, or no longer (then [block] was cancelled). */
suspend fun <T : Any> AutoNetwork.whileAllowed(block: suspend () -> T): T? {
    if (!allowedNow()) return null
    return coroutineScope {
        val work = async { block() }
        val watch = launch {
            allowed.first { !it }
            work.cancel()
        }
        try {
            work.join()
            if (work.isCancelled && watch.isCompleted) null else work.await()
        } finally {
            watch.cancel()
        }
    }
}

/** "Only on Wi-Fi", from Settings and the phone's network. */
@Singleton
class WifiRule @Inject constructor(
    settings: AppSettings,
    private val network: NetworkMonitor,
    @ApplicationScope scope: CoroutineScope,
) : AutoNetwork {
    /** The setting. */
    val wifiOnly: Flow<Boolean> = settings.syncWifiOnly.distinctUntilChanged()

    override suspend fun allowedNow(): Boolean = !wifiOnly.first() || network.now().unmetered

    override val allowed: Flow<Boolean> =
        combine(wifiOnly, network.changes) { wifi, net -> !wifi || net.unmetered }.distinctUntilChanged()

    /** Online, but not on Wi-Fi, and the setting says to wait for it: what the screens explain. */
    val waiting: StateFlow<Boolean> =
        combine(wifiOnly, network.changes) { wifi, net -> wifi && net.online && !net.unmetered }
            .distinctUntilChanged()
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), false)

    override suspend fun waitingNow(): Boolean = wifiOnly.first() && network.now().let { it.online && !it.unmetered }
}
