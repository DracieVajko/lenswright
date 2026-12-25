package eu.dracievajko.lenswright

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class NavModelTest {
    @Before
    @After
    fun defaults() = NavModel.reset()

    @Test
    fun pinnedScreensMapToTheirOwnItemAndBack() {
        for (screen in listOf(0, 5, 4, 1)) {
            val item = NavModel.bottomItemFor(screen)
            assertEquals(NavModel.itemIdFor(screen), item)
            assertEquals(screen, NavModel.screenFor(item))
        }
    }

    @Test
    fun otherScreensFallUnderMore() {
        for (screen in listOf(2, 3, 6, 7, 8, 9, 10, 11, 12)) {
            assertEquals(R.id.tab_more, NavModel.bottomItemFor(screen))
        }
        assertNull(NavModel.screenFor(R.id.tab_more))
    }

    @Test
    fun savedSlotsAreRestoredAndBadEntriesIgnored() {
        NavModel.load("7, 2,2,99,-1,x,3,8,9")
        assertEquals(listOf(7, 2, 3, 8), NavModel.slots)
        NavModel.load(NavModel.encode())
        assertEquals(listOf(7, 2, 3, 8), NavModel.slots)
        NavModel.load("99,x")
        assertEquals(listOf(0, 5, 4, 1), NavModel.slots)
    }

    @Test
    fun theBarNeverOverflowsOrBecomesEmpty() {
        assertEquals(NavModel.PinResult.FULL, NavModel.togglePin(7))
        for (screen in listOf(0, 5, 4)) {
            assertEquals(NavModel.PinResult.UNPINNED, NavModel.togglePin(screen))
        }
        assertEquals(NavModel.PinResult.KEEP_ONE, NavModel.togglePin(1))
        assertEquals(NavModel.PinResult.PINNED, NavModel.togglePin(7))
        assertEquals(listOf(1, 7), NavModel.slots)
    }
}
