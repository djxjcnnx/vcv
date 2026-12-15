package ir.arash.vpn

import android.annotation.SuppressLint
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var repository: ProfileRepository
    private var pendingProfileId: String? = null
    private var pendingRegionCode: String = "GB"
    private var pendingRegionName: String = "بریتانیا"

    private val vpnPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                launchServiceConnect(pendingProfileId, pendingRegionCode, pendingRegionName)
                pushStateToWeb("permission_granted")
            } else {
                pushStateToWeb("permission_denied")
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        repository = ProfileRepository(this)

        webView = findViewById(R.id.arashWebView)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                pushStateToWeb("ready")
            }
        }
        webView.addJavascriptInterface(ArashVpnBridge(), "ArashVpnBridge")
        webView.loadUrl("file:///android_asset/web/index.html")
    }

    private fun requestConnect(profileId: String?, regionCode: String, regionName: String) {
        val resolvedProfile = if (!profileId.isNullOrBlank()) {
            repository.loadProfiles().firstOrNull { it.id == profileId }
        } else {
            null
        } ?: repository.getProfileForRegion(regionCode)

        repository.setSelectedProfileId(resolvedProfile.id)
        pendingProfileId = resolvedProfile.id
        pendingRegionCode = regionCode
        pendingRegionName = regionName

        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            launchServiceConnect(resolvedProfile.id, regionCode, regionName)
            pushStateToWeb("connected")
        }
    }

    private fun launchServiceConnect(profileId: String?, regionCode: String, regionName: String) {
        val intent = Intent(this, ArashVpnService::class.java).apply {
            action = ArashVpnService.ACTION_CONNECT
            if (!profileId.isNullOrBlank()) {
                putExtra(ArashVpnService.EXTRA_PROFILE_ID, profileId)
            }
            putExtra(ArashVpnService.EXTRA_REGION_CODE, regionCode)
            putExtra(ArashVpnService.EXTRA_REGION_NAME, regionName)
        }
        startService(intent)
    }

    private fun launchServiceDisconnect() {
        val intent = Intent(this, ArashVpnService::class.java).apply {
            action = ArashVpnService.ACTION_DISCONNECT
        }
        startService(intent)
        pushStateToWeb("disconnected")
    }

    private fun launchLatencyCheck(regionCode: String) {
        val profile = repository.getProfileForRegion(regionCode)
        val intent = Intent(this, ArashVpnService::class.java).apply {
            action = ArashVpnService.ACTION_MEASURE_LATENCY
            putExtra(ArashVpnService.EXTRA_PROFILE_ID, profile.id)
            putExtra(ArashVpnService.EXTRA_REGION_CODE, regionCode)
        }
        startService(intent)
        pushStateToWeb("ping_checked")
    }

    private fun buildStateJson(eventType: String): String {
        val profiles = repository.loadProfiles()
        val selectedId = repository.getSelectedProfileId()
        val selectedProfile = profiles.firstOrNull { it.id == selectedId } ?: profiles.first()
        val status = ArashVpnService.currentStatus(selectedProfile)

        val profilesArr = JSONArray()
        for (p in profiles) {
            profilesArr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("regionCode", p.regionCode)
                    put("regionName", p.regionName)
                    put("protocol", p.protocol)
                    put("host", p.host)
                    put("port", p.port)
                    put("sni", p.sni)
                    put("path", p.path)
                }
            )
        }

        return JSONObject().apply {
            put("event", eventType)
            put("appName", VpnConfig.APP_BRAND_NAME)
            put("selectedId", selectedProfile.id)
            put("connected", status.connected)
            put("state", status.state)
            put("message", status.message)
            put("activeServerName", status.activeServerName)
            put("activeEndpoint", status.activeEndpoint)
            put("regionCode", status.regionCode)
            put("regionName", status.regionName)
            put("latencyMs", status.latencyMs)
            put("profiles", profilesArr)
        }.toString()
    }

    private fun pushStateToWeb(eventType: String) {
        val jsonPayload = buildStateJson(eventType)
        runOnUiThread {
            webView.evaluateJavascript(
                "window.onArashVpnState && window.onArashVpnState($jsonPayload);",
                null
            )
        }
    }

    inner class ArashVpnBridge {
        @JavascriptInterface
        fun getInitialState() {
            pushStateToWeb("init")
        }

        @JavascriptInterface
        fun selectRegion(regionCode: String, regionName: String) {
            runOnUiThread {
                val profile = repository.getProfileForRegion(regionCode)
                repository.setSelectedProfileId(profile.id)
                pushStateToWeb("region_selected")
            }
        }

        @JavascriptInterface
        fun connect(profileId: String, regionCode: String, regionName: String) {
            runOnUiThread {
                requestConnect(profileId, regionCode, regionName)
            }
        }

        @JavascriptInterface
        fun disconnect() {
            runOnUiThread {
                launchServiceDisconnect()
            }
        }

        @JavascriptInterface
        fun checkLatency(regionCode: String) {
            runOnUiThread {
                launchLatencyCheck(regionCode)
            }
        }
    }
}
