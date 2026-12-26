package eu.dracievajko.lenswright

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateTest {
    private val base = "https://github.com/${AppUpdate.REPOSITORY}/releases/download/android-v0.9.4/"

    private fun release(
        tag: String = "android-v0.9.4", name: String = "Lenswright-0.9.4-android.apk", url: String = base + name,
        digest: String = "sha256:" + "a".repeat(64), size: Long = 1000, extra: JSONObject.() -> Unit = {},
    ) = JSONObject().put("tag_name", tag).put("body", "Notes").put("assets", JSONArray().put(
        JSONObject().put("name", name).put("browser_download_url", url).put("digest", digest).put("size", size)))
        .apply(extra).toString()

    @Test fun readsACompleteRelease() {
        val found = AppUpdate.parse(release())!!
        assertEquals("0.9.4", found.version)
        assertEquals("a".repeat(64), found.sha256)
        assertEquals("Notes", found.notes)
    }

    @Test fun refusesIncompleteOrForeignReleases() {
        assertNull(AppUpdate.parse("not json"))
        assertNull(AppUpdate.parse(release(tag = "v0.9.4")))
        assertNull(AppUpdate.parse(release(name = "other.apk")))
        assertNull(AppUpdate.parse(release(url = "https://evil.example/Lenswright-0.9.4-android.apk")))
        assertNull(AppUpdate.parse(release(digest = "")))
        assertNull(AppUpdate.parse(release(size = 0)))
        assertNull(AppUpdate.parse(release { put("prerelease", true) }))
        assertNull(AppUpdate.parse(release { put("draft", true) }))
    }

    @Test fun comparesVersionsAsNumbers() {
        assertTrue(AppUpdate.isNewer("0.10.0", "0.9.3"))
        assertTrue(AppUpdate.isNewer("0.9.4", "0.9.3-dev"))
        assertFalse(AppUpdate.isNewer("0.9.3", "0.9.3"))
        assertFalse(AppUpdate.isNewer("0.9.2", "0.9.3"))
    }

    @Test fun followsOnlyGitHubOverHttps() {
        assertTrue(AppUpdate.isTrustedUrl("https://release-assets.githubusercontent.com/x"))
        for (url in listOf("http://github.com/x", "https://github.com.evil.example/x", "https://github.com@evil.example/x",
            "https://evilgithubusercontent.com/x", "https://github.com:8443/x", "file:///x", ""))
            assertFalse(url, AppUpdate.isTrustedUrl(url))
    }

    @Test fun apkMustBeTheSameAppSignedByTheSameKey() {
        fun check(pkg: String?, code: Long, signers: Set<String>) = AppUpdate.compare("app", 4, setOf("k"), pkg, code, signers)
        assertNull(check("app", 5, setOf("k")))
        assertEquals(AppUpdate.ApkProblem.OTHER_APP, check("x", 5, setOf("k")))
        assertEquals(AppUpdate.ApkProblem.NOT_NEWER, check("app", 4, setOf("k")))
        assertEquals(AppUpdate.ApkProblem.OTHER_SIGNER, check("app", 5, setOf("z")))
        assertEquals(AppUpdate.ApkProblem.OTHER_SIGNER, check("app", 5, setOf("k", "z")))
        assertNotNull(AppUpdate.compare("app", 4, emptySet(), "app", 5, emptySet()))
    }
}
