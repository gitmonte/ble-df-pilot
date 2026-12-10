package com.bledf.app.util

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * targetSdk 36 forces edge-to-edge, so content draws under the status and
 * navigation bars unless the root view pads itself by the system insets.
 */
object SystemBarInsets {
    data class Edges(val left: Int, val top: Int, val right: Int, val bottom: Int)

    /** Base padding plus the system bars, with the keyboard replacing the nav bar when taller. */
    fun paddingFor(base: Edges, bars: Edges, imeBottom: Int): Edges = Edges(
        left = base.left + bars.left,
        top = base.top + bars.top,
        right = base.right + bars.right,
        bottom = base.bottom + maxOf(bars.bottom, imeBottom)
    )

    fun applyTo(root: View) {
        val base = Edges(root.paddingLeft, root.paddingTop, root.paddingRight, root.paddingBottom)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val padded = paddingFor(base, Edges(bars.left, bars.top, bars.right, bars.bottom), ime.bottom)
            view.setPadding(padded.left, padded.top, padded.right, padded.bottom)
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(root)
    }
}
