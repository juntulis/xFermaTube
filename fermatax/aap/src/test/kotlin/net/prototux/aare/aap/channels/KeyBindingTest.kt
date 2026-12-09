package net.prototux.aare.aap.channels

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyBindingTest {
    @Test
    fun addsTheVoiceKeysTheCarDidNotList() {
        assertEquals(listOf(3, 4, 65536, 84, 231), InputChannel.bindKeycodes(listOf(3, 4, 65536)))
    }

    @Test
    fun keepsTheCarsOrderWithoutDuplicates() {
        assertEquals(listOf(84, 3, 231), InputChannel.bindKeycodes(listOf(84, 3, 231)))
        assertEquals(listOf(84, 231), InputChannel.bindKeycodes(emptyList()))
    }
}
