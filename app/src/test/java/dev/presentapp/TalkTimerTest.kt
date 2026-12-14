package dev.presentapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TalkTimerTest {
    private val initial = TimerState(
        durationMs = 60_000L,
        accumulatedMs = 0L,
        runningSinceMs = null,
    )

    @Test
    fun pauseAndResumeUseMonotonicOrigins() {
        val running = startOrResume(initial, 10_000L)
        assertEquals(30_000L, elapsedMs(running, 40_000L))
        assertEquals("00:30", formatRemainingTime(running.durationMs, elapsedMs(running, 40_000L)))

        val paused = pause(running, 40_000L)
        assertEquals(30_000L, paused.accumulatedMs)
        assertNull(paused.runningSinceMs)
        assertEquals(30_000L, elapsedMs(paused, 90_000L))

        val resumed = startOrResume(paused, 100_000L)
        assertEquals(60_000L, elapsedMs(resumed, 130_000L))
        assertEquals("Overtime +00:00", formatRemainingTime(resumed.durationMs, elapsedMs(resumed, 130_000L)))
        assertEquals(65_000L, elapsedMs(resumed, 135_000L))
        assertEquals("Overtime +00:05", formatRemainingTime(resumed.durationMs, elapsedMs(resumed, 135_000L)))
    }

    @Test
    fun repeatedStartDoesNotChangeTheRunningOrigin() {
        val running = startOrResume(initial, 10_000L)
        val startedAgain = startOrResume(running, 25_000L)

        assertEquals(running, startedAgain)
        assertEquals(30_000L, elapsedMs(startedAgain, 40_000L))
    }

    @Test
    fun pausingAnAlreadyPausedTimerDoesNotAccumulateTime() {
        val paused = pause(startOrResume(initial, 10_000L), 40_000L)

        assertEquals(paused, pause(paused, 90_000L))
        assertEquals(initial, pause(initial, 90_000L))
        assertEquals(0L, elapsedMs(initial, 90_000L))
    }

    @Test
    fun resetClearsAccumulationAndOriginButPreservesDuration() {
        val running = startOrResume(pause(startOrResume(initial, 10_000L), 40_000L), 100_000L)
        val resetState = reset(running)

        assertEquals(initial, resetState)
        assertNull(resetState.runningSinceMs)
        assertEquals(0L, elapsedMs(resetState, 200_000L))
        assertEquals(1_000L, elapsedMs(startOrResume(resetState, 200_000L), 201_000L))
    }

    @Test
    fun resetAlsoClearsAPausedTimer() {
        val paused = pause(startOrResume(initial, 10_000L), 40_000L)

        assertEquals(initial, reset(paused))
    }

    @Test
    fun elapsedDisplayFloorsWholeSeconds() {
        assertEquals("00:00", formatElapsedTime(0L))
        assertEquals("00:00", formatElapsedTime(999L))
        assertEquals("00:01", formatElapsedTime(1_000L))
        assertEquals("00:59", formatElapsedTime(59_999L))
        assertEquals("01:00", formatElapsedTime(60_000L))
    }

    @Test
    fun positiveRemainingDisplayCeilsWholeSeconds() {
        assertEquals("01:00", formatRemainingTime(60_000L, 0L))
        assertEquals("01:00", formatRemainingTime(60_000L, 1L))
        assertEquals("00:59", formatRemainingTime(60_000L, 1_000L))
        assertEquals("00:02", formatRemainingTime(60_000L, 58_999L))
        assertEquals("00:01", formatRemainingTime(60_000L, 59_000L))
        assertEquals("00:01", formatRemainingTime(60_000L, 59_999L))
    }

    @Test
    fun zeroAndOvertimeAreExplicitAndFloorOvertimeSeconds() {
        assertEquals("Overtime +00:00", formatRemainingTime(60_000L, 60_000L))
        assertEquals("Overtime +00:00", formatRemainingTime(60_000L, 60_001L))
        assertEquals("Overtime +00:00", formatRemainingTime(60_000L, 60_999L))
        assertEquals("Overtime +00:01", formatRemainingTime(60_000L, 61_000L))
        assertEquals("Overtime +00:59", formatRemainingTime(60_000L, 119_999L))
        assertEquals("Overtime +01:00", formatRemainingTime(60_000L, 120_000L))
    }

    @Test
    fun displayAllowsMinutesBeyondFiftyNine() {
        assertEquals("60:00", formatElapsedTime(3_600_000L))
        assertEquals("240:00", formatRemainingTime(14_400_000L, 0L))
        assertEquals("Overtime +100:00", formatRemainingTime(60_000L, 6_060_000L))
    }
}
