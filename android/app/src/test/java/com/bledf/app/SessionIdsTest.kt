package com.bledf.app

import com.bledf.app.util.SessionIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionIdsTest {
    @Test
    fun linksPageSessionId() {
        val linked = SessionIds.nativeLinked("s-20261130-040000-abcd1234")
        assertEquals("s-20261130-040000-abcd1234-native", linked)
        assertTrue(SessionIds.isValid(linked))
    }

    @Test
    fun doesNotDoubleSuffix() {
        val already = "s-20261130-040000-abcd1234-native"
        assertEquals(already, SessionIds.nativeLinked(already))
    }

    @Test
    fun sanitizesIllegalCharacters() {
        val cleaned = SessionIds.sanitize("s/2026 11 30")
        assertTrue(SessionIds.isValid(cleaned))
        assertFalse(cleaned.contains("/"))
        assertFalse(cleaned.contains(" "))
    }

    @Test
    fun nativeIdsAreValid() {
        val id = SessionIds.newNativeId()
        assertTrue(id.startsWith("n-"))
        assertTrue(SessionIds.isValid(id))
    }
}
