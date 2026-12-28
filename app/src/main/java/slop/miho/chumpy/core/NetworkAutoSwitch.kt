package slop.miho.chumpy.core

import slop.miho.chumpy.data.ConnectionSettings

/** Physical underlying transports considered for automatic server switching. */
enum class PhysicalTransport {
    WIFI,
    CELLULAR,
}

/** Pure classification and decision rules for Wi-Fi <-> Cellular auto-switching. */
object NetworkAutoSwitch {
    const val DEBOUNCE_MILLIS = 3_000L
    const val SEED_SETTLE_MILLIS = 500L

    /**
     * Classifies a single network strictly as a physical Wi-Fi or Cellular connection.
     * VPN interfaces and networks lacking [NET_CAPABILITY_NOT_VPN] or internet are ignored.
     */
    fun classify(
        hasNotVpn: Boolean,
        hasVpnTransport: Boolean,
        hasInternet: Boolean,
        hasWifi: Boolean,
        hasCellular: Boolean,
    ): PhysicalTransport? {
        if (!hasNotVpn || hasVpnTransport || !hasInternet) return null
        return when {
            hasWifi -> PhysicalTransport.WIFI
            hasCellular -> PhysicalTransport.CELLULAR
            else -> null
        }
    }

    /** Prefers Wi-Fi when both Wi-Fi and Cellular are simultaneously connected. */
    fun resolveEffective(transports: Collection<PhysicalTransport>): PhysicalTransport? = when {
        PhysicalTransport.WIFI in transports -> PhysicalTransport.WIFI
        PhysicalTransport.CELLULAR in transports -> PhysicalTransport.CELLULAR
        else -> null
    }

    fun targetProfileId(settings: ConnectionSettings, transport: PhysicalTransport): String? =
        when (transport) {
            PhysicalTransport.WIFI -> settings.wifiProfileId
            PhysicalTransport.CELLULAR -> settings.cellularProfileId
        }?.takeIf { it.isNotBlank() }

    fun shouldSwitch(
        enabled: Boolean,
        tunnelUp: Boolean,
        currentProfileId: String?,
        targetProfileId: String?,
    ): Boolean = enabled && tunnelUp && !targetProfileId.isNullOrBlank() && targetProfileId != currentProfileId
}
