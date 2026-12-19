package me.aap.fermata.projection.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BitrateHotStatusTest {
    @Test
    fun cableCapsOnlyFromSevere() {
        val r = BitrateController(5_000_000, 0)
        assertNull(r.onThermal(BitrateController.THERMAL_MODERATE, 1_000))
        assertEquals(3_000_000, r.onThermal(BitrateController.THERMAL_SEVERE, 2_000))
    }

    @Test
    fun wifiCapsFromModerate() {
        val r = BitrateController(5_000_000, 0).apply { hotStatus = BitrateController.THERMAL_MODERATE }
        assertEquals(3_000_000, r.onThermal(BitrateController.THERMAL_MODERATE, 1_000))
    }
}
