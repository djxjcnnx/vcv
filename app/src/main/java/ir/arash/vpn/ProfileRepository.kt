package ir.arash.vpn

import android.content.Context
import org.json.JSONObject

class ProfileRepository(private val context: Context) {

    private val prefs = context.getSharedPreferences(VpnConfig.PREFS_NAME, Context.MODE_PRIVATE)

    fun loadProfiles(): List<ServerProfile> {
        val fromAssets = loadAssetProfiles()
        if (fromAssets.isNotEmpty()) {
            return fromAssets
        }
        return defaultFallbackProfiles()
    }

    fun getSelectedProfileId(): String {
        val profiles = loadProfiles()
        val savedId = prefs.getString(VpnConfig.KEY_SELECTED_ID, null)
        if (savedId != null && profiles.any { it.id == savedId }) {
            return savedId
        }
        return profiles.first().id
    }

    fun setSelectedProfileId(id: String) {
        prefs.edit().putString(VpnConfig.KEY_SELECTED_ID, id).apply()
    }

    fun getSelectedProfile(): ServerProfile {
        val profiles = loadProfiles()
        val selectedId = getSelectedProfileId()
        return profiles.firstOrNull { it.id == selectedId } ?: profiles.first()
    }

    fun getProfileForRegion(regionCode: String): ServerProfile {
        val profiles = loadProfiles()
        return profiles.firstOrNull { it.regionCode.equals(regionCode, ignoreCase = true) }
            ?: getSelectedProfile()
    }

    private fun loadAssetProfiles(): List<ServerProfile> {
        return try {
            val jsonText = context.assets.open("profiles/default_servers.json").bufferedReader().use { it.readText() }
            val root = JSONObject(jsonText)
            val arr = root.optJSONArray("servers") ?: return emptyList()
            val out = mutableListOf<ServerProfile>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                out.add(
                    ServerProfile(
                        id = obj.optString("id", "srv-$i"),
                        name = obj.optString("name", "Arash Node #$i"),
                        regionCode = obj.optString("region", "GB"),
                        regionName = obj.optString("regionName", "بریتانیا"),
                        protocol = obj.optString("protocol", "tcp"),
                        host = obj.optString("address", "188.114.96.1"),
                        port = obj.optInt("port", VpnConfig.DEFAULT_PORT),
                        sni = obj.optString("sni", ""),
                        path = obj.optString("path", "")
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun defaultFallbackProfiles(): List<ServerProfile> {
        return listOf(
            ServerProfile(
                id = "gb-1",
                name = "Arash Node GB #1",
                regionCode = "GB",
                regionName = "بریتانیا",
                protocol = "tcp",
                host = "188.114.96.1",
                port = 443
            ),
            ServerProfile(
                id = "de-1",
                name = "Arash Node DE #1",
                regionCode = "DE",
                regionName = "آلمان",
                protocol = "tcp",
                host = "188.114.97.1",
                port = 443
            ),
            ServerProfile(
                id = "nl-1",
                name = "Arash Node NL #1",
                regionCode = "NL",
                regionName = "هلند",
                protocol = "tcp",
                host = "188.114.98.1",
                port = 443
            )
        )
    }
}
