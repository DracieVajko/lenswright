package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrphanAssetsTest {

    private val manifest = """
        {"id":"whisper-large-v3-turbo-q5_0","kind":"audio","engine":"whisper.cpp",
         "files":[{"path":"ggml-large-v3-turbo-q5_0.bin","size":574041195,"sha256":""}]}
    """.trimIndent()

    @Test
    fun `an obsolete installed model is still usable`() {
        val asset = OrphanAssets.fromManifest("whisper-large-v3-turbo-q5_0", manifest)!!
        assertEquals("audio", asset.kind)
        assertEquals("whisper.cpp", asset.engine)
        assertTrue(asset.custom)
        assertTrue("obsolete" in asset.note.lowercase())
        assertTrue("Q5_0" in asset.title || "q5_0" in asset.title)
    }

    @Test
    fun `bad manifests are ignored`() {
        assertNull(OrphanAssets.fromManifest("x", "not json"))
        assertNull(OrphanAssets.fromManifest("x", """{"files":[]}"""))
        assertNull(OrphanAssets.fromManifest("", manifest))
    }
}
