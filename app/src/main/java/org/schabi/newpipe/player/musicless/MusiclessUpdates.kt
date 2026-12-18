package org.schabi.newpipe.player.musicless

import com.grack.nanojson.JsonArray
import com.grack.nanojson.JsonObject

internal object MusiclessUpdates {
    const val RELEASES_URL = "https://api.github.com/repos/ssssshyu53/safaa-youtube/releases"
    val revisionPattern = Regex("^v?(\\d+)\\.(\\d+)\\.(\\d+)-(?:(?:m|(?:safaa|sawn|musicless)\\.)?(\\d+))$")

    fun selectApk(assets: JsonArray, version: String, supportedAbis: List<String>): JsonObject? {
        val abi = supportedAbis.firstOrNull { it in setOf("arm64-v8a", "armeabi-v7a", "x86_64") } ?: return null
        val releaseVersion = version.trim().removePrefix("v").removePrefix("V")
        val baseNames = listOf(
            "safaa_v$releaseVersion",
            "sawn_v$releaseVersion",
            "wizestream-musicless_v$releaseVersion",
            "wizestream_v$releaseVersion"
        )
        // Match Safaa's direct release asset names first, then versioned split/universal names.
        val expectedNames = buildList {
            if (abi != "x86_64") {
                add("Safaa_$abi.apk")
            }
            baseNames.forEach { baseName ->
                if (abi == "x86_64") {
                    add("${baseName}_$abi.apk")
                } else {
                    add("${baseName}_$abi.apk")
                    add("$baseName.apk")
                }
            }
            if (abi != "x86_64") {
                add("Safaa.apk")
            }
        }
        return expectedNames.firstNotNullOfOrNull { expectedName ->
            assets.filterIsInstance<JsonObject>().firstOrNull { asset ->
                asset.getString("name", "")?.equals(expectedName, ignoreCase = true) == true
            }
        }
    }
}
