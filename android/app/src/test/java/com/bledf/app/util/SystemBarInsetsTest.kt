package com.bledf.app.util

import com.bledf.app.util.SystemBarInsets.Edges
import org.junit.Assert.assertEquals
import org.junit.Test

class SystemBarInsetsTest {
    @Test
    fun statusAndNavigationBarsAddToBasePadding() {
        val padded = SystemBarInsets.paddingFor(Edges(0, 0, 0, 0), Edges(0, 96, 0, 48), imeBottom = 0)
        assertEquals(Edges(0, 96, 0, 48), padded)
    }

    @Test
    fun keyboardReplacesNavigationBarWhenTaller() {
        val padded = SystemBarInsets.paddingFor(Edges(12, 12, 12, 12), Edges(0, 96, 0, 48), imeBottom = 600)
        assertEquals(Edges(12, 108, 12, 612), padded)
    }

    @Test
    fun cutoutSidesArePadded() {
        val padded = SystemBarInsets.paddingFor(Edges(0, 0, 0, 0), Edges(80, 96, 80, 0), imeBottom = 0)
        assertEquals(Edges(80, 96, 80, 0), padded)
    }
}
