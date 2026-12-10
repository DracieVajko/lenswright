package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Test

class LocalLlmEngineTest {
    @Test
    fun removesACompleteThinkingBlock() {
        val (thinking, answer) = LocalLlmEngine.splitThinking(
            "<think>The user greets me.</think>\n\nAhoj!",
        )
        assertEquals("The user greets me.", thinking)
        assertEquals("Ahoj!", answer)
    }

    @Test
    fun handlesAClosingTagFromTheGenerationPrompt() {
        val (thinking, answer) = LocalLlmEngine.splitThinking(
            "We need to answer in Slovak.\n</think>\n\nAhoj!",
        )
        assertEquals("We need to answer in Slovak.", thinking)
        assertEquals("Ahoj!", answer)
    }

    @Test
    fun leavesAPlainAnswerAlone() {
        val (thinking, answer) = LocalLlmEngine.splitThinking("Just an answer.")
        assertEquals("", thinking)
        assertEquals("Just an answer.", answer)
    }
}
