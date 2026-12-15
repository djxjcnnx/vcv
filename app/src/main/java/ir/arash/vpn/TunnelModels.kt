package ir.arash.vpn

data class ServerProfile(
    val id: String,
    val name: String,
    val regionCode: String,
    val regionName: String,
    val protocol: String,
    val host: String,
    val port: Int,
    val sni: String = "",
    val path: String = ""
)

data class TunnelStatus(
    val connected: Boolean,
    val state: String,
    val message: String,
    val activeServerName: String,
    val activeEndpoint: String,
    val regionCode: String,
    val regionName: String,
    val latencyMs: Long = -1L,
    val activeTcpStreams: Int = 0
)

object VpnConfig {
    const val APP_BRAND_NAME = "Arash vpn"
    const val DNS_PRIMARY = "1.1.1.1"
    const val DNS_SECONDARY = "1.0.0.1"
    const val TUN_ADDRESS = "10.66.0.2"
    const val TUN_ROUTE = "10.66.0.0"
    const val TUN_PREFIX = 24
    const val TUN_MTU = 1400
    const val DEFAULT_PORT = 443
    const val PREFS_NAME = "arash_vpn_prefs"
    const val KEY_SELECTED_ID = "selected_profile_id"
}
