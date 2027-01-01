package me.aap.fermata.projection.video

import me.aap.fermata.projection.ProjectionLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which car a car screen kept from the last link is shown to again (cable to Wi-Fi and back). */
class KeptScreenTest {
    private val layout = ProjectionLayout(1920, 1080, 0, 180, 0, 180)

    private fun mismatch(sameCar: Boolean = true, w: Int = 1920, h: Int = 1080, dpi: Int = 160, l: ProjectionLayout = layout) =
        KeptScreen.mismatch(sameCar, 1920, 1080, 160, layout, w, h, dpi, l)

    @Test
    fun theSameCarGoesOnWithIt() {
        assertNull(mismatch())
        assertNull(mismatch(l = layout.copy()))
    }

    @Test
    fun anythingElseGetsANewScreen() {
        assertEquals("another car", mismatch(sameCar = false))
        assertEquals("1920x1080, now 1280x720", mismatch(w = 1280, h = 720))
        assertEquals("160 dpi, now 200", mismatch(dpi = 200))
        assertEquals("other margins", mismatch(l = layout.copy(marginTop = 0)))
    }
}
