package dev.labstk.lakepile.testkit

import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/** A clock that shows the time a test sets, and moves only when the test moves it. */
public class TestClock(
    /** The time the clock shows. */
    public var time: Instant = Instant.parse("2026-01-01T00:00:00Z"),
) : Clock {
    override fun now(): Instant = time

    /** Moves the clock by [duration], which may be negative. */
    public fun advance(duration: Duration) {
        time += duration
    }
}
