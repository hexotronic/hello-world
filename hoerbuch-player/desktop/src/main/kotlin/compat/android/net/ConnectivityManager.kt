package android.net

/** A PC is taken to be on a wired or WLAN connection without data limits. */
class ConnectivityManager {
    val activeNetwork: Network? get() = Network
    fun getNetworkCapabilities(network: Network?): NetworkCapabilities? = network?.let { NetworkCapabilities() }
    val isActiveNetworkMetered: Boolean get() = false
}

object Network

class NetworkCapabilities {
    fun hasTransport(transportType: Int): Boolean = transportType == TRANSPORT_ETHERNET
    fun hasCapability(capability: Int): Boolean = true

    companion object {
        const val TRANSPORT_CELLULAR = 0
        const val TRANSPORT_WIFI = 1
        const val TRANSPORT_BLUETOOTH = 2
        const val TRANSPORT_ETHERNET = 3
        const val TRANSPORT_VPN = 4
        const val NET_CAPABILITY_INTERNET = 12
        const val NET_CAPABILITY_NOT_METERED = 11
        const val NET_CAPABILITY_VALIDATED = 16
    }
}
