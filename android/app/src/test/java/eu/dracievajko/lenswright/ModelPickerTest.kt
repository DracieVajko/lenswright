package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPickerTest {

    private fun asset(id: String) = ModelAsset(
        id = id,
        kind = "audio",
        label = id,
        files = emptyList(),
    )

    private fun pc(id: String, installed: Boolean) = PcModel(
        id = id,
        kind = "audio",
        label = id,
        engine = "faster-whisper",
        installed = installed,
        available = true,
        sizeMb = 0,
        installState = if (installed) "done" else "idle",
        installProgress = if (installed) 100 else 0,
        downloadable = true,
    )

    @Test
    fun emptyPickerDisablesAction() {
        val r = ModelPicker.build(emptyList(), emptyList(), "local", { false }, null)
        assertTrue(r.empty)
        assertNull(r.selectedId)
    }

    @Test
    fun remotePickerUsesPcInstalledFlag() {
        val r = ModelPicker.build(
            emptyList(),
            listOf(pc("turbo", true), pc("large", false)),
            "remote",
            { false },
            null,
        )
        assertEquals(listOf("turbo"), r.choices.map { it.id })
    }

    @Test
    fun previousSelectionPreservedWhenStillInstalled() {
        val r = ModelPicker.build(
            listOf(asset("a"), asset("b")),
            emptyList(),
            "local",
            { it == "b" },
            "b",
        )
        assertEquals("b", r.selectedId)
    }

    @Test
    fun autoMergesPcAndLocalWithoutDuplicates() {
        val r = ModelPicker.build(
            listOf(asset("local"), asset("shared")),
            listOf(pc("shared", true), pc("pc-only", true)),
            "auto",
            { it == "local" || it == "shared" },
            null,
        )
        assertEquals(listOf("shared", "pc-only", "local"), r.choices.map { it.id })
    }
}
