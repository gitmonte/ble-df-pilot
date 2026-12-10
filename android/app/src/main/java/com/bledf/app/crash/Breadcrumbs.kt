package com.bledf.app.crash

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object Breadcrumbs {
    private const val MAX_ACTIONS = 20
    private const val MAX_HISTORY = 40
    private const val MAX_ACTION_CHARS = 120

    data class Action(val text: String, val timeMs: Long)

    data class StepEntry(
        val name: String,
        val detail: String,
        val timeMs: Long,
        val count: Int,
    )

    data class CurrentStep(val name: String, val detail: String, val timeMs: Long)

    data class Snapshot(
        val current: CurrentStep?,
        val history: List<StepEntry>,
        val actions: List<Action>,
    )

    private val lock = Any()
    private val actions = ArrayDeque<Action>(MAX_ACTIONS)
    private val history = ArrayDeque<StepEntry>(MAX_HISTORY)

    @Volatile
    private var current: CurrentStep? = null

    fun action(text: String) {
        val trimmed = if (text.length <= MAX_ACTION_CHARS) text else text.take(MAX_ACTION_CHARS)
        val entry = Action(trimmed, System.currentTimeMillis())
        synchronized(lock) {
            if (actions.size >= MAX_ACTIONS) actions.removeFirst()
            actions.addLast(entry)
        }
    }

    fun step(name: String, detail: String = "") {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            current = CurrentStep(name, detail, now)
            val last = history.lastOrNull()
            if (last != null && last.name == name) {
                history.removeLast()
                history.addLast(
                    StepEntry(
                        name,
                        if (detail.isNotEmpty()) detail else last.detail,
                        now,
                        last.count + 1,
                    )
                )
            } else {
                if (history.size >= MAX_HISTORY) history.removeFirst()
                history.addLast(StepEntry(name, detail, now, 1))
            }
        }
    }

    fun snapshot(): Snapshot {
        synchronized(lock) {
            return Snapshot(
                current,
                history.toList(),
                actions.toList(),
            )
        }
    }

    fun reset() {
        synchronized(lock) {
            actions.clear()
            history.clear()
            current = null
        }
    }

    fun formatStepLine(entry: StepEntry): String {
        val time = formatTime(entry.timeMs)
        val detail = entry.detail
        val detailPart = if (detail.isEmpty()) "" else " ($detail)"
        val countPart = if (entry.count > 1) " x${entry.count}" else ""
        return "  ${entry.name}$detailPart$countPart at $time"
    }

    fun formatCurrentStep(step: CurrentStep): String {
        val time = formatTime(step.timeMs)
        val detailPart = if (step.detail.isEmpty()) "" else " (${step.detail})"
        return "${step.name}$detailPart at $time"
    }

    fun formatAction(action: Action): String {
        return "  ${formatTime(action.timeMs)}  ${action.text}"
    }

    private fun formatTime(epochMs: Long): String {
        return ISO.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
    }

    private val ISO: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")
}

fun bcAction(text: String) {
    runCatching { Breadcrumbs.action(text) }
}

fun bcStep(name: String, detail: String = "") {
    runCatching { Breadcrumbs.step(name, detail) }
    runCatching { StepTraceFile.append(name, detail) }
}