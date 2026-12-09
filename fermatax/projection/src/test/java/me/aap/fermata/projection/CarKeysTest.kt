package me.aap.fermata.projection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarKeysTest {
    @Test
    fun shortPress() {
        val d = CarKeys.map(4, down = true, longPress = false)
        assertEquals(CarKeys.ACTION_DOWN, d.action)
        assertEquals(0, d.repeat)
        assertFalse(d.longPress)
        val u = CarKeys.map(4, down = false, longPress = false)
        assertEquals(CarKeys.ACTION_UP, u.action)
        assertEquals(4, u.keyCode)
    }

    @Test
    fun longPressIsMarked() {
        val d = CarKeys.map(84, down = true, longPress = true)
        assertTrue(d.down)
        assertTrue(d.longPress)
        assertEquals(1, d.repeat)
        val u = CarKeys.map(84, down = false, longPress = true)
        assertFalse(u.down)
        assertTrue(u.longPress)
        assertEquals(0, u.repeat)
    }

    @Test
    fun voiceKeys() {
        assertTrue(CarKeys.isVoiceKey(84))
        assertTrue(CarKeys.isVoiceKey(231))
        assertTrue(CarKeys.isVoiceKey(219))
        assertFalse(CarKeys.isVoiceKey(4))
        assertTrue(CarKeys.voiceKeysBound(listOf(3, 4, 84)))
        assertFalse(CarKeys.voiceKeysBound(listOf(3, 4, 65536)))
    }

    @Test
    fun rotary() {
        assertEquals(2, CarKeys.rotarySteps(listOf(65536 to 1, 65536 to 1, 5 to 7)))
        assertEquals(-1, CarKeys.rotarySteps(listOf(65536 to -1)))
        assertEquals(0, CarKeys.rotarySteps(emptyList()))
    }
}
