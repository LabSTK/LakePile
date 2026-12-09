package dev.labstk.lakepile

import kotlin.time.Clock

/**
 * The hybrid logical clock of one copy of a lake. It hands out version stamps that always
 * increase, also when the wall clock stalls or jumps backwards (Kulkarni et al., 2014).
 *
 * It is not safe for use from several threads at once: a lake uses it only inside its one writer.
 *
 * @param clock the wall clock.
 * @param replica the copy of the lake this clock belongs to.
 * @param last the last stamp handed out or seen before, when the clock is restored from saved state.
 */
@InternalLakePileApi
public class HybridLogicalClock(
    private val clock: Clock,
    private val replica: ReplicaId,
    last: HybridTimestamp? = null,
) {
    private var lastMilliseconds: Long = last?.milliseconds ?: 0
    private var lastCounter: Int = last?.counter ?: -1

    /** The state to save: the largest milliseconds and counter handed out or seen so far, or `null` before the first. */
    public val last: HybridTimestamp?
        get() = if (lastCounter < 0) null else HybridTimestamp(lastMilliseconds, lastCounter, replica)

    /** The wall clock in milliseconds, kept inside what a stamp can hold. */
    public fun wallMilliseconds(): Long = clock.now().toEpochMilliseconds().coerceIn(0, HybridTimestamp.MAX_MILLISECONDS)

    /**
     * The next stamp. It is larger than every stamp this clock handed out or was shown before.
     * [wallMilliseconds] is the reading of the wall clock to go by; a caller that needs one
     * reading for several things takes it with [wallMilliseconds] and hands it in.
     */
    public fun next(wallMilliseconds: Long = wallMilliseconds()): HybridTimestamp {
        val wall = wallMilliseconds.coerceIn(0, HybridTimestamp.MAX_MILLISECONDS)
        if (wall > lastMilliseconds) {
            lastMilliseconds = wall
            lastCounter = 0
        } else if (lastCounter < HybridTimestamp.MAX_COUNTER) {
            lastCounter++
        } else {
            if (lastMilliseconds == HybridTimestamp.MAX_MILLISECONDS) {
                throw LakePileException.Conflict("The lake's clock has reached the last version stamp there is.")
            }
            lastMilliseconds++
            lastCounter = 0
        }
        return HybridTimestamp(lastMilliseconds, lastCounter, replica)
    }

    /** Takes note of a stamp made elsewhere, so that every later stamp of this clock is larger than it. */
    public fun observe(stamp: HybridTimestamp) {
        if (stamp.milliseconds > lastMilliseconds || (stamp.milliseconds == lastMilliseconds && stamp.counter > lastCounter)) {
            lastMilliseconds = stamp.milliseconds
            lastCounter = stamp.counter
        }
    }
}
