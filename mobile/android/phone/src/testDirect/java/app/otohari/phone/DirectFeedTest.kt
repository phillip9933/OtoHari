package app.otohari.phone

import io.github.phillip9933.appupdater.AndroidUpdateChannel
import io.github.phillip9933.appupdater.AndroidUpdateFeed
import io.github.phillip9933.appupdater.UpdatePolicy
import org.junit.Assert.*
import org.junit.Test

class DirectFeedTest {
    private val stable = "2.1.0"
    private val beta = "2.2.0-beta.2"
    private val digest = "a".repeat(64)
    private val phone = "otohari-android-$stable.apk"
    private val tv = "otohari-android-tv-$stable.apk"

    private fun apk(name: String, version: String = stable, file: String = name, sha: String? = digest,
                    size: Long = 1024): String {
        val url = "https://github.com/phillip9933/OtoHari/releases/download/android-v$version/$file"
        val checksum = sha?.let { "\"sha256:$it\"" } ?: "null"
        return """{"name":"$name","browser_download_url":"$url","size":$size,"digest":$checksum}"""
    }

    private fun row(vararg assets: String, tag: String = "android-v$stable", prerelease: Boolean = false): String {
        val files = assets.joinToString(",")
        return """{"tag_name":"$tag","draft":false,"prerelease":$prerelease,"assets":[$files]}"""
    }

    private fun select(vararg rows: String, channel: AndroidUpdateChannel = AndroidUpdateChannel.STABLE) =
        AndroidUpdateFeed.select(rows.joinToString(",", "[", "]"), channel, dnUpdateConfig)

    @Test fun exactPhoneAssetWinsInEitherOrderAndOnLegacyReleases() {
        val direct = apk(phone)
        val television = apk(tv)
        for (release in listOf(row(direct), row(television, direct), row(direct, television),
                    row(direct, apk("otohari-android-tv-$stable.zip")))) {
            val selected = requireNotNull(select(release))
            assertEquals(phone, selected.assetName)
            assertEquals(digest, selected.sha256)
            assertTrue(UpdatePolicy(dnUpdateConfig).validRelease(selected))
        }
        // A single historical phone APK may predate GitHub's digest field.
        assertEquals(phone, select(row(apk(phone, sha = null)))?.assetName)
    }

    @Test fun channelsOnlyAcceptTheirOwnReleaseIdentity() {
        val next = "otohari-android-$beta.apk"
        val combined = row(apk("otohari-android-tv-$beta.apk", beta), apk(next, beta),
            tag = "android-v$beta", prerelease = true)
        val release = row(apk(phone))
        val separateTV = row(apk(tv), tag = "android-tv-v$stable")
        assertEquals(phone, select(combined, separateTV, release)?.assetName)
        assertEquals(next, select(release, combined, separateTV, channel = AndroidUpdateChannel.BETA)?.assetName)
        assertNull(select(combined))
        assertNull(select(separateTV, channel = AndroidUpdateChannel.BETA))
        assertNull(select(row(apk(phone), tag = "ios-v$stable")))
    }

    @Test fun missingAmbiguousOrInvalidMatchesStayUnavailable() {
        for (release in listOf(
            row(), row(apk(tv)), row(apk(tv), apk("otohari-android-$stable-debug.apk")),
            row(apk(tv), apk(phone), apk(phone)), row(apk(phone), apk(phone.uppercase())),
            row(apk(phone), apk(phone, file = tv)), row(apk(phone.uppercase()), apk(tv)),
            row(apk(phone, file = tv), apk(tv)), row(apk(phone, size = 0), apk(tv)),
            row(apk(phone, sha = "wrong"), apk(tv)), row(apk(phone, sha = null), apk(tv))
        )) {
            assertNull(release, select(release))
            assertNull(release, select(release, channel = AndroidUpdateChannel.BETA))
        }
    }

    @Test fun combinedReleaseStillRequiresPackageDigestVersionAndSignerChecks() {
        val release = requireNotNull(select(row(apk(tv), apk(phone))))
        val policy = UpdatePolicy(dnUpdateConfig)
        val signers = listOf(byteArrayOf(1, 2, 3))
        val installed = UpdatePolicy.InstalledApk(80, signers)
        val target = UpdatePolicy.CandidateApk("app.droppedneedle.mobile", 85, stable, 26, false, signers)
        fun check(candidate: UpdatePolicy.CandidateApk) =
            policy.validApkMetadata(release, target.packageName, installed, candidate, 35)
        assertNull(check(target))
        assertFalse(policy.matchingHash("b".repeat(64), release.sha256))
        assertEquals(UpdatePolicy.MetadataError.WRONG_PACKAGE, check(target.copy(packageName = "app.otohari.tv")))
        assertEquals(UpdatePolicy.MetadataError.SIGNATURE_MISMATCH, check(target.copy(signers = listOf(byteArrayOf(3)))))
        assertEquals(UpdatePolicy.MetadataError.VERSION_MISMATCH, check(target.copy(versionName = beta)))
        assertEquals(UpdatePolicy.MetadataError.OLD_VERSION, check(target.copy(versionCode = 80)))
        assertEquals(UpdatePolicy.MetadataError.DEBUG_APK, check(target.copy(debuggable = true)))
        assertEquals(UpdatePolicy.MetadataError.INCOMPATIBLE_SDK, check(target.copy(minSdk = 36)))
    }
}
