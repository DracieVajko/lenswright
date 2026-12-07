package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceProfileTest {

    @Test
    fun `cloning requires consent and a language`() {
        assertFalse(VoiceProfiles.valid(name = "Me", language = "sk", consent = false))
        assertFalse(VoiceProfiles.valid(name = "", language = "sk", consent = true))
        assertFalse(VoiceProfiles.valid(name = "Me", language = "", consent = true))
        assertTrue(VoiceProfiles.valid(name = "Me", language = "sk", consent = true))
    }

    @Test
    fun `emotion presets say what is actually applied`() {
        val byId = VoiceProfiles.emotions.associateBy { it.id }
        assertEquals("backend", byId["neutral"]!!.applies)
        assertEquals("speed_pitch", byId["cheerful"]!!.applies)
        assertEquals("unsupported", byId["whisper"]!!.applies)
        assertTrue(VoiceProfiles.emotions.any { it.id == "sad" })
    }

    @Test
    fun `profiles round trip and reject path traversal`() {
        val profile = VoiceProfile(
            id = "v1", name = "Me", language = "sk", source = "cloned",
            referenceFile = "reference.wav", consent = true,
        )
        val decoded = VoiceProfiles.decode(VoiceProfiles.encode(listOf(profile)))
        assertEquals("Me", decoded.single().name)
        assertFalse(VoiceProfile(id = "v2", name = "x", language = "sk",
            source = "cloned", referenceFile = "../../secret", consent = true).isValid())
    }

    @Test
    fun `unsafe ids are rejected`() {
        assertFalse(VoiceProfile(id = "../x", name = "x", language = "sk",
            source = "preset", referenceFile = "", consent = true).isValid())
    }
}
