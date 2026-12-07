package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceBudgetTest {

    @Test
    fun `fits when needed plus reserve is available`() {
        val d = ResourceBudget.decide(neededMb = 1000, freeMb = 1600)
        assertTrue(d.ok)
    }

    @Test
    fun `refuses with real numbers and a reserve`() {
        val d = ResourceBudget.decide(neededMb = 1500, freeMb = 1600, reserveMb = 256)
        assertFalse(d.ok)
        assertEquals(1500, d.neededMb)
        assertEquals(1600, d.freeMb)
        assertTrue(d.reason.contains("1500"))
        assertTrue(d.reason.contains("1600"))
        assertTrue(d.reason.contains("256"))
    }

    @Test
    fun `weights estimate adds runtime overhead`() {
        assertEquals(1600, ResourceBudget.estimateModelMb(weightsMb = 1000))
        assertEquals(2000, ResourceBudget.estimateModelMb(weightsMb = 1000, overheadFactor = 2.0))
        assertEquals(0, ResourceBudget.estimateModelMb(weightsMb = 0))
    }

    @Test
    fun `unknown free memory never blocks`() {
        assertTrue(ResourceBudget.decide(neededMb = 9999, freeMb = Long.MAX_VALUE).ok)
    }
}
