package dev.labstk.lakepile.testkit

import dev.labstk.lakepile.IdGenerator
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.PileLimits
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.ReplicaId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.CoroutineContext
import kotlin.time.AbstractLongTimeSource
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.TimeSource

/** Everything a lake under test is built from, so that a test decides all of it. */
public class LakeSetup(
    /** The wall clock of the lake. */
    public val clock: TestClock,
    /** Makes the ids of added records: `id-000001`, `id-000002`, … */
    public val idGenerator: IdGenerator,
    /** The replica id of the lake. */
    public val replicaId: ReplicaId,
    /** The limits of the lake. */
    public val limits: PileLimits,
    /** The dispatcher the lake does its work on. */
    public val dispatcher: CoroutineDispatcher,
    /** The limits the lake puts on a query. */
    public val queryLimits: QueryLimits = QueryLimits.Default,
    /** The clock the lake measures the run of a query with. It stands still unless the test says otherwise. */
    public val timeSource: TimeSource = SteppingTimeSource(),
)

/**
 * A clock for measuring how long something runs, which a test drives: every time it is read it
 * moves on by [step], and calls [onRead] first. With the default step it stands still.
 */
public class SteppingTimeSource(
    /** How far the clock moves each time it is read. Default: not at all. */
    public var step: Duration = Duration.ZERO,
    /** Called each time the clock is read, before it moves. Default: nothing. */
    public var onRead: () -> Unit = {},
) : AbstractLongTimeSource(DurationUnit.MICROSECONDS) {
    private var reading = 0L

    /** How often the clock was read. */
    public var reads: Int = 0
        private set

    override fun read(): Long {
        reads++
        onRead()
        reading += step.inWholeMicroseconds
        return reading
    }
}

/** What a test of a lake gets: the lake, and the clock the lake reads. */
public class LakeUnderTest(
    /** The lake. */
    public val lake: LakePile,
    /** The clock of the lake. It moves only when the test moves it. */
    public val clock: TestClock,
    /** The dispatcher the lake does its work on. */
    public val dispatcher: CoroutineDispatcher,
)

/**
 * A dispatcher that says whether code is running on it at the moment, for a test that looks where a
 * lake does its work. What it is given runs on [scheduler], which the test drives.
 */
@OptIn(ExperimentalCoroutinesApi::class)
public class WatchedDispatcher(
    scheduler: TestCoroutineScheduler,
) : CoroutineDispatcher() {
    private val scheduled = StandardTestDispatcher(scheduler)

    /** Whether the code that reads this runs on the dispatcher. */
    public var isRunning: Boolean = false
        private set

    /** How many pieces of work the dispatcher was given. */
    public var dispatches: Int = 0
        private set

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        dispatches++
        scheduled.dispatch(
            context,
            Runnable {
                isRunning = true
                try {
                    block.run()
                } finally {
                    isRunning = false
                }
            },
        )
    }
}

/**
 * Runs [test] against a lake opened by [open], and closes the lake afterwards. The lake works on the
 * dispatcher that [dispatcher] gives. Default: one that runs everything at once, on the thread of
 * the test.
 */
@OptIn(ExperimentalCoroutinesApi::class)
public fun lakeTest(
    open: (LakeSetup) -> LakePile,
    limits: PileLimits = PileLimits.Default,
    queryLimits: QueryLimits = QueryLimits.Default,
    timeSource: TimeSource = SteppingTimeSource(),
    dispatcher: (TestCoroutineScheduler) -> CoroutineDispatcher = { UnconfinedTestDispatcher(it) },
    test: suspend TestScope.(LakeUnderTest) -> Unit,
): TestResult =
    runTest {
        val clock = TestClock()
        val setup = LakeSetup(clock, IdGenerator.counting(), ReplicaId(1), limits, dispatcher(testScheduler), queryLimits, timeSource)
        val lake = open(setup)
        try {
            test(LakeUnderTest(lake, clock, setup.dispatcher))
        } finally {
            lake.close()
        }
    }
