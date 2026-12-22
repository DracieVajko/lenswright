package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NavModelTest {
    @Test
    fun primaryScreensMapToTheirDestination() {
        assertEquals(R.id.tab_home, NavModel.bottomItemFor(0))
        assertEquals(R.id.tab_create, NavModel.bottomItemFor(1))
        assertEquals(R.id.tab_media, NavModel.bottomItemFor(3))
        assertEquals(R.id.tab_tools, NavModel.bottomItemFor(7))
    }

    @Test
    fun secondaryScreensFallUnderMore() {
        for (index in listOf(4, 5, 6, 9, 10, 11, 12)) {
            assertEquals(R.id.tab_more, NavModel.bottomItemFor(index))
        }
    }

    @Test
    fun destinationsResolveBackToScreens() {
        assertEquals(0, NavModel.screenFor(R.id.tab_home))
        assertEquals(1, NavModel.screenFor(R.id.tab_create))
        assertEquals(3, NavModel.screenFor(R.id.tab_media))
        assertEquals(7, NavModel.screenFor(R.id.tab_tools))
        assertNull(NavModel.screenFor(R.id.tab_more))
    }
}
