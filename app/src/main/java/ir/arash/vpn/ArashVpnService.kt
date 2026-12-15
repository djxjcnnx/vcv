package ir.arash.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class ArashVpnService : VpnService() {

    private var vpnInterface: ParcelFileDescriptor? = null
    private var packetEngine: ActivePacketEngine? = null
    private lateinit var repository: ProfileRepository

    override fun onCreate() {
        super.onCreate()
        repository = ProfileRepository(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return when (intent?.action) {
            ACTION_DISCONNECT -> {
                disconnectTunnel()
                START_NOT_STICKY
            }
            ACTION_MEASURE_LATENCY -> {
                val regionCode = intent.getStringExtra(EXTRA_REGION_CODE)
                val profile = intent.getStringExtra(EXTRA_PROFILE_ID)?.let { id ->
                    repository.loadProfiles().firstOrNull { it.id == id }
                } ?: if (!regionCode.isNullOrBlank()) {
                    repository.getProfileForRegion(regionCode)
                } else {
                    repository.getSelectedProfile()
                }
                measureEndpointLatency(profile)
                START_STICKY
            }
            else -> {
                val regionCode = intent?.getStringExtra(EXTRA_REGION_CODE)
                val regionName = intent?.getStringExtra(EXTRA_REGION_NAME)
                val baseProfile = intent?.getStringExtra(EXTRA_PROFILE_ID)?.let { id ->
                    repository.loadProfiles().firstOrNull { it.id == id }
                } ?: if (!regionCode.isNullOrBlank()) {
                    repository.getProfileForRegion(regionCode)
                } else {
                    repository.getSelectedProfile()
                }

                val targetProfile = baseProfile.copy(
                    regionCode = regionCode ?: baseProfile.regionCode,
                    regionName = regionName ?: baseProfile.regionName
                )
                connectTunnel(targetProfile)
                START_STICKY
            }
        }
    }

    private fun connectTunnel(profile: ServerProfile) {
        stopTunnelInternal()
        isConnectedFlag.set(true)
        currentProfileRef.set(profile)

        val builder = Builder()
            .setSession("${VpnConfig.APP_BRAND_NAME} - ${profile.regionName}")
            .addAddress(VpnConfig.TUN_ADDRESS, 32)
            .addRoute(VpnConfig.TUN_ROUTE, VpnConfig.TUN_PREFIX)
            .addRoute(VpnConfig.DNS_PRIMARY, 32)
            .addRoute(VpnConfig.DNS_SECONDARY, 32)
            .addDnsServer(VpnConfig.DNS_PRIMARY)
            .addDnsServer(VpnConfig.DNS_SECONDARY)
            .setMtu(VpnConfig.TUN_MTU)

        try {
            builder.addDisallowedApplication(packageName)
        } catch (_: Exception) {
        }

        val pfd = builder.establish()
        if (pfd == null) {
            isConnectedFlag.set(false)
            lastErrorMessage.set("ساخت رابط VPN توسط سیستم رد شد.")
            return
        }

        vpnInterface = pfd
        val engine = ActivePacketEngine(
            vpnService = this,
            upstreamHost = profile.host,
            upstreamPort = profile.port,
            dnsServer = VpnConfig.DNS_PRIMARY
        )
        packetEngine = engine
        engine.start(pfd.fileDescriptor)

        showForegroundNotification(profile)
        measureEndpointLatency(profile)
    }

    private fun measureEndpointLatency(profile: ServerProfile) {
        Thread({
            val start = System.nanoTime()
            var probeSocket: Socket? = null
            try {
                probeSocket = Socket()
                protect(probeSocket)
                probeSocket.connect(InetSocketAddress(profile.host, profile.port), 2200)
                val elapsedMs = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
                lastLatencyMs = elapsedMs
                lastErrorMessage.set("")
            } catch (_: Exception) {
                lastLatencyMs = -1L
                lastErrorMessage.set("پاسخ TCP از ${profile.host}:${profile.port} دریافت نشد.")
            } finally {
                try {
                    probeSocket?.close()
                } catch (_: Exception) {
                }
            }
        }, "ArashLatencyProbe").apply {
            isDaemon = true
            start()
        }
    }

    private fun disconnectTunnel() {
        stopTunnelInternal()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopTunnelInternal() {
        isConnectedFlag.set(false)
        packetEngine?.stop()
        packetEngine = null
        try {
            vpnInterface?.close()
        } catch (_: Exception) {
        } finally {
            vpnInterface = null
        }
    }

    private fun showForegroundNotification(profile: ServerProfile) {
        val channelId = "arash_vpn_active_channel"
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }
        val text = "${VpnConfig.APP_BRAND_NAME} • ${profile.regionName} (${profile.host}:${profile.port})"
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(R.string.notif_connected_title))
            .setContentText(text)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .build()
        startForeground(2001, notification)
    }

    override fun onDestroy() {
        stopTunnelInternal()
        super.onDestroy()
    }

    companion object {
        const val ACTION_CONNECT = "ir.arash.vpn.ACTION_CONNECT"
        const val ACTION_DISCONNECT = "ir.arash.vpn.ACTION_DISCONNECT"
        const val ACTION_MEASURE_LATENCY = "ir.arash.vpn.ACTION_MEASURE_LATENCY"
        const val EXTRA_PROFILE_ID = "extra_profile_id"
        const val EXTRA_REGION_CODE = "extra_region_code"
        const val EXTRA_REGION_NAME = "extra_region_name"

        val isConnectedFlag = AtomicBoolean(false)
        val currentProfileRef = AtomicReference<ServerProfile?>(null)
        val lastErrorMessage = AtomicReference("")
        @Volatile
        var lastLatencyMs: Long = -1L

        fun currentStatus(fallbackProfile: ServerProfile): TunnelStatus {
            val connected = isConnectedFlag.get()
            val activeProfile = currentProfileRef.get() ?: fallbackProfile
            val err = lastErrorMessage.get()
            val msg = when {
                connected && err.isNotBlank() -> "تونل فعال ولی خطا در مسیر: $err"
                connected -> "متصل به ${activeProfile.regionName} (${activeProfile.host}:${activeProfile.port})"
                else -> "قطع شده — آماده اتصال با Arash vpn"
            }
            return TunnelStatus(
                connected = connected,
                state = if (connected) "connected" else "disconnected",
                message = msg,
                activeServerName = activeProfile.name,
                activeEndpoint = "${activeProfile.host}:${activeProfile.port}",
                regionCode = activeProfile.regionCode,
                regionName = activeProfile.regionName,
                latencyMs = lastLatencyMs
            )
        }
    }
}
