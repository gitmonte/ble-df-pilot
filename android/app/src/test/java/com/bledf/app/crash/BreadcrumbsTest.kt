package com.bledf.app.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BreadcrumbsTest {

    @Before
    fun reset() {
        Breadcrumbs.reset()
    }

    @Test
    fun actionsKeepOnlyLast20() {
        repeat(25) { i -> Breadcrumbs.action("action-$i") }
        val snap = Breadcrumbs.snapshot()
        assertEquals(20, snap.actions.size)
        assertEquals("action-5", snap.actions.first().text)
        assertEquals("action-24", snap.actions.last().text)
    }

    @Test
    fun historyCoalescesRepeatedSteps() {
        Breadcrumbs.step("page_push", "ble:1")
        Breadcrumbs.step("page_push", "ble:2")
        Breadcrumbs.step("page_push", "ble:3")
        Breadcrumbs.step("other")
        val snap = Breadcrumbs.snapshot()
        assertEquals(2, snap.history.size)
        assertEquals("page_push", snap.history[0].name)
        assertEquals(3, snap.history[0].count)
        assertEquals("other", snap.history[1].name)
    }

    @Test
    fun currentStepUpdates() {
        Breadcrumbs.step("app_start")
        Breadcrumbs.step("ble_scan_start", "boot")
        val snap = Breadcrumbs.snapshot()
        assertEquals("ble_scan_start", snap.current?.name)
        assertEquals("boot", snap.current?.detail)
    }
}