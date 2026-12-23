package com.zuby.app

import com.zuby.app.agent.WakeWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordTest {
    @Test fun matchesDefaultWakePhrases() {
        assertTrue(WakeWord.matches("hey zuby"))
        assertTrue(WakeWord.matches("Zuby"))
        assertTrue(WakeWord.matches("okay zuby open youtube"))
        assertTrue(WakeWord.matches("hey zooby scroll down"))
        assertFalse(WakeWord.matches("open youtube please"))
        assertFalse(WakeWord.matches(""))
    }

    @Test fun matchesCustomWakePhrase() {
        assertTrue(WakeWord.matches("hey nova", "hey nova"))
        assertTrue(WakeWord.matches("nova open camera", "hey nova"))
        assertTrue(WakeWord.matches("zuby", "hey nova"))
        assertFalse(WakeWord.matches("hello there", "hey nova"))
    }

    @Test fun stripsWakePrefixAndReturnsCommand() {
        assertEquals("", WakeWord.stripCommand("Hey Zuby"))
        assertEquals("open YouTube", WakeWord.stripCommand("Hey Zuby, open YouTube"))
        assertEquals("scroll down", WakeWord.stripCommand("zuby scroll down"))
        assertEquals("open maps", WakeWord.stripCommand("Hey Nova open maps", "hey nova"))
    }
}
