package app.metanotes.sync

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.Inet6Address
import java.net.InetAddress
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Whether the phone may reach a server's address. */
fun interface LocalNetworkCheck {
    /** True if [serverUrl] is on the local network and the app lacks the permission to reach it. */
    suspend fun blocked(serverUrl: String): Boolean
}

/**
 * Android 17 (API 37) blocks apps from addresses on the local network (a Nextcloud at home such as 192.168.1.20,
 * or the PC seen from the virtual phone as 10.0.2.2) unless the user allows "local network" access: the
 * ACCESS_LOCAL_NETWORK permission, in the "Nearby devices" group. Without it, connecting just times out.
 * The app asks for it only when the server's address is local.
 */
@Singleton
class LocalNetwork @Inject constructor(@param:ApplicationContext private val context: Context) : LocalNetworkCheck {
    val permissionNeededHere: Boolean get() = Build.VERSION.SDK_INT >= 37

    fun granted(): Boolean = !permissionNeededHere ||
        context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    /** True if the server's name leads to a local-network address (looking up a name is allowed without the permission). */
    suspend fun isLocal(serverUrl: String): Boolean = withContext(Dispatchers.IO) {
        val host = serverUrl.toHttpUrlOrNull()?.host ?: return@withContext false
        try {
            InetAddress.getAllByName(host).any(::isLocalAddress)
        } catch (e: Exception) {
            false // unknown name: the connection itself will say so
        }
    }

    override suspend fun blocked(serverUrl: String): Boolean = !granted() && isLocal(serverUrl)

    companion object {
        /** Private (10.x, 172.16–31.x, 192.168.x), link-local, and IPv6 unique-local (fc00::/7) addresses. */
        fun isLocalAddress(a: InetAddress): Boolean =
            a.isSiteLocalAddress || a.isLinkLocalAddress ||
                (a is Inet6Address && (a.address[0].toInt() and 0xFE) == 0xFC)
    }
}
