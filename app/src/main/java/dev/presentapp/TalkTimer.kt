package dev.presentapp

/** Times are milliseconds from the same monotonic clock, never wall-clock timestamps. */
data class TimerState(
    val durationMs: Long,
    val accumulatedMs: Long,
    val runningSinceMs: Long?,
)

/** The caller must reject restored running origins later than [nowMs]. */
fun elapsedMs(state: TimerState, nowMs: Long): Long =
    state.accumulatedMs + (state.runningSinceMs?.let { nowMs - it } ?: 0L)

fun startOrResume(state: TimerState, nowMs: Long): TimerState =
    if (state.runningSinceMs == null) state.copy(runningSinceMs = nowMs) else state

fun pause(state: TimerState, nowMs: Long): TimerState =
    if (state.runningSinceMs == null) {
        state
    } else {
        state.copy(accumulatedMs = elapsedMs(state, nowMs), runningSinceMs = null)
    }

fun reset(state: TimerState): TimerState =
    state.copy(accumulatedMs = 0L, runningSinceMs = null)

/** Whole elapsed seconds, rounded down; minutes deliberately do not wrap at 60. */
fun formatElapsedTime(elapsedMs: Long): String = formatSeconds(elapsedMs / 1_000L)

/** Positive remaining time rounds up; zero and overtime use an explicit label. */
fun formatRemainingTime(durationMs: Long, elapsedMs: Long): String {
    val remainingMs = durationMs - elapsedMs
    return if (remainingMs > 0L) {
        val seconds = remainingMs / 1_000L + if (remainingMs % 1_000L == 0L) 0L else 1L
        formatSeconds(seconds)
    } else {
        "Overtime +${formatSeconds((elapsedMs - durationMs) / 1_000L)}"
    }
}

private fun formatSeconds(seconds: Long): String =
    "${(seconds / 60L).toString().padStart(2, '0')}:${(seconds % 60L).toString().padStart(2, '0')}"
