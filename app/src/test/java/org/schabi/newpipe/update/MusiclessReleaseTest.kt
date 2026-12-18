package org.schabi.newpipe.update

import org.junit.Assert.assertEquals
import org.junit.Test
import org.schabi.newpipe.BuildConfig
import org.schabi.newpipe.update.WizeStreamUpdateRepository.VersionComparison

class MusiclessReleaseTest {
    @Test
    fun installedVersionCodeMatchesSafaaBaseAndRun() {
        val match = Regex("^(\\d+)\\.(\\d+)\\.(\\d+)-(?:safaa\\.)?(\\d+)$")
            .matchEntire(BuildConfig.VERSION_NAME)!!
        val (major, minor, _, build) = match.destructured
        assertEquals("9", major)
        assertEquals("0", minor)
        assertEquals(9_000_000 + build.toInt(), BuildConfig.VERSION_CODE)
    }

    @Test
    fun newComparatorOrdersForkRevisionsNumericallyAfterTheUnsuffixedVersion() {
        for ((installed, latest) in listOf(
            "1.55.0" to "v1.55.0-sawn.1",
            "1.55.0-musicless.1" to "v1.55.0-sawn.2",
            "1.55.0-sawn.2" to "v1.55.0-sawn.10",
            "1.55.0-sawn.99" to "v1.55.1-sawn.1"
        )) {
            assertEquals(VersionComparison.NEWER, WizeStreamUpdateRepository.compareInstalledToLatest(installed, latest))
            assertEquals(VersionComparison.SAME_OR_OLDER, WizeStreamUpdateRepository.compareInstalledToLatest(latest, installed))
        }
        assertEquals(
            VersionComparison.SAME_OR_OLDER,
            WizeStreamUpdateRepository.compareInstalledToLatest("1.55.0-sawn.1", "v1.55.0-sawn.1")
        )
    }

    @Test
    fun firstRecognizedAbiSelectsItsSplitAndMetadata() {
        val base = "wizestream_v1.51.0"
        val digest = "ab".repeat(32)
        fun parse(abis: List<String>, suffixes: List<String>): WizeStreamUpdateRepository.Release {
            val assets = suffixes.joinToString(",") { suffix ->
                val size = if (suffix == "_arm64-v8a") 111 else 222
                """{"name":"$base$suffix.apk","browser_download_url":"https://example.invalid/$base$suffix.apk","size":$size,"digest":"sha256:$digest"}"""
            }
            return WizeStreamUpdateRepository.parseReleases("""[{"tag_name":"v1.51.0","assets":[$assets]}]""", abis).single()
        }

        for (assets in listOf(listOf("", "_armeabi-v7a", "_arm64-v8a", "_x86_64"), listOf("_arm64-v8a", "_armeabi-v7a", ""))) {
            for ((abis, abi, size) in listOf(
                Triple(listOf("arm64-v8a", "armeabi-v7a"), "arm64-v8a", 111L),
                Triple(listOf("armeabi-v7a"), "armeabi-v7a", 222L),
                Triple(listOf("armeabi-v7a", "arm64-v8a"), "armeabi-v7a", 222L)
            )) {
                val release = parse(abis, assets)
                assertEquals("${base}_$abi.apk", release.apkName)
                assertEquals(size, release.apkSize)
                assertEquals(digest, release.apkSha256)
            }
        }
        assertEquals("$base.apk", parse(listOf("arm64-v8a", "x86_64"), listOf("_x86_64", "")).apkName)
        assertEquals("$base.apk", parse(listOf("arm64-v8a"), listOf("_armeabi-v7a", "")).apkName)
        assertEquals(null, parse(listOf("arm64-v8a"), listOf("_armeabi-v7a")).apkName)
    }

    @Test
    fun newAssetPrefixIsPreferredAndArmUniversalRemainsAnArmOnlyFallback() {
        val version = "1.59.0-sawn.1"
        val base = "sawn_v$version"
        fun parse(abi: String, names: List<String>): WizeStreamUpdateRepository.Release {
            val assets = names.joinToString(",") { """{"name":"$it","browser_download_url":"https://example.invalid/$it"}""" }
            return WizeStreamUpdateRepository.parseReleases(
                """[{"tag_name":"v$version","assets":[$assets]}]""",
                listOf(abi)
            ).single()
        }
        for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86_64")) {
            val expected = "${base}_$abi.apk"
            assertEquals(expected, parse(abi, listOf("wizestream_v${version}_$abi.apk", "$base.apk", expected)).apkName)
            assertEquals(expected, parse(abi, listOf(expected)).apkName)
            assertEquals("wizestream_v${version}_$abi.apk", parse(abi, listOf("wizestream_v${version}_$abi.apk")).apkName)
        }
        assertEquals("$base.apk", parse("arm64-v8a", listOf("$base.apk")).apkName)
        assertEquals("$base.apk", parse("armeabi-v7a", listOf("$base.apk")).apkName)
        assertEquals(null, parse("x86_64", listOf("$base.apk")).apkName)
        assertEquals("Safaa_arm64-v8a.apk", parse("arm64-v8a", listOf("Safaa.apk", "Safaa_arm64-v8a.apk")).apkName)
        assertEquals("Safaa.apk", parse("armeabi-v7a", listOf("Safaa.apk")).apkName)
        assertEquals(null, parse("x86_64", listOf("Safaa.apk")).apkName)
    }
}
