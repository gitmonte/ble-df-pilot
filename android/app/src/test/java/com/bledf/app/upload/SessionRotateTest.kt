package com.bledf.app.upload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionRotateTest {
    private data class Closed(val id: String, val hasContent: Boolean)

    private class Fake {
        var current: String? = "idle-1"
        val content = mutableSetOf("idle-1")
        val events = mutableListOf<String>()
        val rotator = SessionRotate(
            snapshotAndClose = { done ->
                val cur = current
                current = null
                if (cur == null) {
                    events.add("close:none")
                    done(null)
                } else {
                    events.add("close:$cur")
                    done(Closed(cur, content.contains(cur)))
                }
            },
            start = { id, linked ->
                current = id
                content.add(id)
                events.add("start:$id" + if (linked != null) " linked=$linked" else "")
            },
            upload = { closed: Closed -> events.add("upload:${closed.id}") },
            hasContent = { it.hasContent },
            newIdleId = { "idle-2" }
        )
    }

    @Test
    fun rotateClosesAndUploadsPreviousThenStartsLinked() {
        val f = Fake()
        f.rotator.rotateTo("s-page-native", "s-page")
        assertEquals(
            listOf("close:idle-1", "upload:idle-1", "start:s-page-native linked=s-page"),
            f.events
        )
        assertEquals("s-page-native", f.current)
    }

    @Test
    fun closeDuringPageSessionUploadsLinkedThenStartsIdle() {
        val f = Fake()
        f.rotator.rotateTo("s-page-native", "s-page")
        f.events.clear()
        f.rotator.closeAndUploadThenIdle()
        assertEquals(
            listOf("close:s-page-native", "upload:s-page-native", "start:idle-2"),
            f.events
        )
        assertEquals("idle-2", f.current)
    }

    @Test
    fun closeWhenNoCurrentStillStartsIdle() {
        val f = Fake()
        f.current = null
        f.events.clear()
        f.rotator.closeAndUploadThenIdle()
        assertEquals(listOf("close:none", "start:idle-2"), f.events)
        assertEquals("idle-2", f.current)
    }

    @Test
    fun emptySessionIsClosedButNotUploaded() {
        val f = Fake()
        f.content.remove("idle-1")
        f.rotator.rotateTo("linked", "page")
        assertEquals(listOf("close:idle-1", "start:linked linked=page"), f.events)
    }

    @Test
    fun twoClosesDoNotDropThePageSession() {
        val f = Fake()
        f.rotator.rotateTo("s-page-native", "s-page")
        f.events.clear()
        f.rotator.closeAndUploadThenIdle()
        val afterFirst = f.current
        f.rotator.closeAndUploadThenIdle()
        assertEquals("s-page-native", f.events.first { it.startsWith("upload:") }.removePrefix("upload:"))
        assertEquals("idle-2", afterFirst)
        assertNull(f.events.find { it == "upload:idle-1" && f.events.indexOf(it) > 0 })
    }
}
