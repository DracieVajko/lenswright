package eu.dracievajko.lenswright

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScultaArgsTest {

    @Test
    fun `eval passes every path as its own argument`() {
        val args = ScultaArgs.eval(
            script = File("/tmp/model.sculta"),
            outGlb = File("/tmp/model.glb"),
            outPng = File("/tmp/model.png"),
            outSvg = File("/tmp/model.svg"),
        )
        assertEquals(listOf(
            "eval", "--strict",
            "--out", File("/tmp/model.glb").absolutePath,
            "--render", File("/tmp/model.png").absolutePath,
            "--draw", File("/tmp/model.svg").absolutePath,
            File("/tmp/model.sculta").absolutePath,
        ), args)
    }

    @Test
    fun `optional outputs are omitted`() {
        val args = ScultaArgs.eval(File("a.sculta"), File("a.glb"), null, null)
        assertFalse(args.contains("--render"))
        assertFalse(args.contains("--draw"))
        assertEquals(File("a.sculta").absolutePath, args.last())
    }

    @Test
    fun `script length is bounded`() {
        assertTrue(ScultaArgs.validScript("box(1, 1, 1)"))
        assertFalse(ScultaArgs.validScript(""))
        assertFalse(ScultaArgs.validScript("x".repeat(ScultaArgs.MAX_SCRIPT_CHARS + 1)))
    }
}
