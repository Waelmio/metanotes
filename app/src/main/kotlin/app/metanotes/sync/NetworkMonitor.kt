package app.metanotes.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.metanotes.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The phone's network. [unmetered]: Wi-Fi, or another network Android doesn't count as metered (as WorkManager's test). */
data class NetworkNow(val online: Boolean, val unmetered: Boolean)

/**
 * Whether the phone has a network at all, for the "You're offline" banner, and whether it is an unmetered one, for
 * "Only on Wi-Fi" ([WifiRule]). "Has a network" means Android has a default network that can carry internet
 * traffic; whether it actually reaches the server is for sync to find out (a home Wi-Fi without internet still
 * counts, as a Nextcloud may be on it).
 */
@Singleton
class NetworkMonitor @Inject constructor(
    @param:ApplicationContext context: Context,
    @param:ApplicationScope scope: CoroutineScope,
) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    /** The network now, then each change. */
    val changes: Flow<NetworkNow> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                trySend(caps.toNow())
            }

            override fun onLost(network: Network) {
                trySend(NONE)
            }
        }
        trySend(now())
        connectivity.registerDefaultNetworkCallback(callback)
        awaitClose { connectivity.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()

    val online: StateFlow<Boolean> = changes.map { it.online }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), true)

    fun now(): NetworkNow = connectivity.activeNetwork?.let(connectivity::getNetworkCapabilities)?.toNow() ?: NONE

    private fun NetworkCapabilities.toNow(): NetworkNow {
        val online = hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        return NetworkNow(online, online && hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
    }

    private companion object {
        val NONE = NetworkNow(online = false, unmetered = false)
    }
}
