package dev.labstk.lakepile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Protects the one place that decides what may enter a lake: every rule, and every limit exceeded. */
@OptIn(InternalLakePileApi::class)
class PileValidatorTest {
    private val validator = PileValidator()

    @Test
    fun aNameIsLettersDigitsAndThreeMarksAndNothingThatCouldLeaveADirectory() {
        for (name in listOf("events", "a", "9", "A9_.-z", "user-42.events", "a".repeat(128))) {
            validator.collectionName(name)
            validator.lakeName(name)
        }
        val refused =
            listOf(
                "",
                " ",
                "a b",
                "_cache",
                ".hidden",
                "-dash",
                "ends.",
                ".",
                "..",
                "a/b",
                "a\\b",
                "a:b",
                "a\u0000b",
                "żółć",
                "a\nb",
                "a*",
                "a?",
                "~",
                "a".repeat(129),
            )
        for (name in refused) {
            assertFailsWith<LakePileException.InvalidArgument>("collection name <$name>") { validator.collectionName(name) }
            assertFailsWith<LakePileException.InvalidArgument>("lake name <$name>") { validator.lakeName(name) }
            assertFailsWith<LakePileException.InvalidArgument>("system name <_$name>") {
                if (name !=
                    "a".repeat(129)
                ) {
                    validator.systemCollectionName("_$name")
                } else {
                    validator.systemCollectionName("_" + "a".repeat(128))
                }
            }
        }
    }

    @Test
    fun aCollectionOfLakePilesOwnStartsWithAnUnderscoreWhichNoOtherNameMay() {
        validator.systemCollectionName("_cache")
        validator.systemCollectionName("_" + "a".repeat(127))

        assertFailsWith<LakePileException.InvalidArgument> { validator.systemCollectionName("cache") }
        assertFailsWith<LakePileException.InvalidArgument> { validator.systemCollectionName("_") }
        assertFailsWith<LakePileException.InvalidArgument> { validator.systemCollectionName("__cache") }
        assertFailsWith<LakePileException.InvalidArgument> { validator.collectionName("_cache") }
    }

    @Test
    fun aLakeIsNotNamedLikeADeviceOfWindows() {
        for (name in listOf("CON", "con", "Nul", "PRN", "AUX", "COM1", "com9", "LPT1", "lpt9", "NUL.txt", "con.tar.gz")) {
            val failure = assertFailsWith<LakePileException.InvalidArgument>(name) { validator.lakeName(name) }
            assertTrue("Windows" in failure.message, failure.message)
            validator.collectionName(name)
        }
        for (name in listOf("CONSOLE", "COM0", "COM10", "LPT", "null", "a.CON")) validator.lakeName(name)
    }

    @Test
    fun aNameInAMessageIsCutShortAndShowsNoControlCharacters() {
        val failure = assertFailsWith<LakePileException.InvalidArgument> { validator.collectionName("bad\u0007\nname " + "x".repeat(500)) }

        assertEquals("'bad??name xxxxxxxxxxxxxxxxxxxxxxxxxxxxxx…' is not a valid collection name.", failure.message)
        val separators =
            assertFailsWith<LakePileException.InvalidArgument> { validator.collectionName("a\u0085b\u2028c\u2029d\u202Ee\u2067f") }
        assertEquals("'a?b?c?d?e?f' is not a valid collection name.", separators.message, "line separators and direction marks")
    }

    @Test
    fun anIdIsNotEmptyIsValidTextAndFitsTheLimitInBytes() {
        validator.recordId("a")
        validator.recordId("a".repeat(256))
        validator.recordId("ż".repeat(128))
        validator.recordId("😀".repeat(64))
        validator.recordId("with / and .. and \u0000")

        assertFailsWith<LakePileException.InvalidArgument> { validator.recordId("") }
        assertFailsWith<LakePileException.InvalidArgument> { validator.recordId("half \uD83D") }
        assertFailsWith<LakePileException.InvalidArgument> { validator.recordId("\uDE00 half") }
        val tooLong = assertFailsWith<LakePileException.LimitExceeded> { validator.recordId("a".repeat(257)) }
        assertEquals("A record id is 257 bytes long; the limit is 256 bytes.", tooLong.message)
        assertFailsWith<LakePileException.LimitExceeded> { validator.recordId("ż".repeat(128) + "a") }
        assertFailsWith<LakePileException.LimitExceeded> { validator.recordId("😀".repeat(64) + "a") }
    }

    @Test
    fun theSizeOfARecordIsTheBytesOfItsJsonCountedExactly() {
        val limited = PileValidator(PileLimits(recordBytes = 40))
        // {"t":"…"} is eight bytes around the text.
        limited.content("events", "one", pileObject { "t" to "a".repeat(32) })
        limited.content("events", "one", pileObject { "t" to "ż".repeat(16) })
        limited.content("events", "one", pileObject { "t" to "😀".repeat(8) })
        limited.content("events", "one", pileObject { "t" to "\n".repeat(16) }) // written as \n, two bytes each

        for (text in listOf("a".repeat(33), "ż".repeat(16) + "a", "😀".repeat(8) + "a", "\n".repeat(16) + "a")) {
            val failure = assertFailsWith<LakePileException.LimitExceeded> { limited.content("events", "one", pileObject { "t" to text }) }
            assertEquals("Record 'one' in collection 'events' is 41 bytes as JSON; the limit is 40 bytes.", failure.message)
        }
        val unnamed =
            assertFailsWith<LakePileException.LimitExceeded> { limited.content("events", null, pileObject { "t" to "a".repeat(33) }) }
        assertEquals("A new record for collection 'events' is 41 bytes as JSON; the limit is 40 bytes.", unnamed.message)
    }

    @Test
    fun nestingFieldNamesAndBatchesEachHaveALimitThatIsEnforcedAtItsEdge() {
        val limited = PileValidator(PileLimits(nestingDepth = 2, keyBytes = 4, batchOperations = 5))
        limited.content("events", "one", pileObject { "abcd" to pileListOf(1) })
        limited.content("events", "one", pileObject { "żó" to 1 })
        limited.batchSize(5)

        val tooDeep =
            assertFailsWith<LakePileException.LimitExceeded> {
                limited.content(
                    "events",
                    "one",
                    pileObject {
                        "a" to
                            pileListOf(pileListOf(1))
                    },
                )
            }
        assertEquals("Record 'one' in collection 'events' is nested more than 2 levels deep.", tooDeep.message)
        val longKey = assertFailsWith<LakePileException.LimitExceeded> { limited.content("events", "one", pileObject { "abcde" to 1 }) }
        assertEquals("Record 'one' in collection 'events' has a field name of 5 bytes; the limit is 4 bytes.", longKey.message)
        assertFailsWith<LakePileException.LimitExceeded> { limited.content("events", "one", pileObject { "żół" to 1 }) }
        assertFailsWith<LakePileException.LimitExceeded> {
            limited.content(
                "events",
                "one",
                pileObject {
                    "a" to
                        pileListOf(pileObject { "abcde" to 1 })
                },
            )
        }
        val tooMany = assertFailsWith<LakePileException.LimitExceeded> { limited.batchSize(6) }
        assertEquals("A batch has 6 changes; the limit is 5.", tooMany.message)
    }

    @Test
    fun textAndFieldNamesWithHalfASurrogatePairAreRefusedWhereverTheyAre() {
        val inText = pileObject { "a" to pileListOf(pileObject { "b" to "secret \uD83D text" }) }
        val inName = pileObject { "a" to pileObject { "secret \uDE00 name" to 1 } }

        for (content in listOf(inText, inName)) {
            val failure = assertFailsWith<LakePileException.InvalidArgument> { validator.content("events", "one", content) }
            assertFalse("secret" in failure.message, "the message repeats content: ${failure.message}")
        }
    }

    @Test
    fun aLimitOutsideOneToItsHardMaximumCannotBeSet() {
        PileLimits(
            recordBytes = PileLimits.MAX_RECORD_BYTES,
            idBytes = PileLimits.MAX_ID_BYTES,
            nestingDepth = PileValue.MAX_NESTING_DEPTH,
            keyBytes = PileLimits.MAX_KEY_BYTES,
            batchOperations = PileLimits.MAX_BATCH_OPERATIONS,
            versionAhead = PileLimits.MAX_VERSION_AHEAD,
        )
        PileLimits(1, 1, 1, 1, 1, 1.seconds)
        assertEquals(PileLimits(1024 * 1024, 256, 64, 1024, 100_000), PileLimits.Default)

        val failure = assertFailsWith<LakePileException.InvalidArgument> { PileLimits(recordBytes = PileLimits.MAX_RECORD_BYTES + 1) }
        assertEquals("The limit recordBytes must be between 1 and 16777216; 16777217 is not.", failure.message)
        assertFailsWith<LakePileException.InvalidArgument> { PileLimits(recordBytes = 0) }
        assertFailsWith<LakePileException.InvalidArgument> { PileLimits(idBytes = 1025) }
        assertFailsWith<LakePileException.InvalidArgument> { PileLimits(nestingDepth = 129) }
        assertFailsWith<LakePileException.InvalidArgument> { PileLimits(keyBytes = -1) }
        assertFailsWith<LakePileException.InvalidArgument> { PileLimits(batchOperations = 1_000_001) }
        assertFailsWith<LakePileException.InvalidArgument> { PileLimits(versionAhead = 24.hours + 1.milliseconds) }
        assertFailsWith<LakePileException.InvalidArgument> { PileLimits(versionAhead = 999.milliseconds) }
    }

    @Test
    fun theCodesOfFailuresAreTheStableOnes() {
        val failures: List<LakePileException> =
            listOf(
                LakePileException.NotFound("m"),
                LakePileException.AlreadyExists("m"),
                LakePileException.InvalidQuery("m"),
                LakePileException.InvalidArgument("m"),
                LakePileException.LimitExceeded("m"),
                LakePileException.Conflict("m"),
                LakePileException.Unauthorized("m"),
                LakePileException.Forbidden("m"),
                LakePileException.StorageCorrupt("m"),
                LakePileException.WrongKey("m"),
                LakePileException.KeyUnavailable("m"),
                LakePileException.Closed("m"),
                LakePileException.Unavailable("m"),
            )

        assertEquals(
            listOf(
                "not_found",
                "already_exists",
                "invalid_query",
                "invalid_argument",
                "limit_exceeded",
                "conflict",
                "unauthorized",
                "forbidden",
                "storage_corrupt",
                "wrong_key",
                "key_unavailable",
                "closed",
                "unavailable",
            ),
            failures.map { it.code },
        )
        assertEquals("not_found: Gone.", LakePileException.NotFound("Gone.").toString())
        assertEquals("not_found: Gone. Hint: Look elsewhere.", LakePileException.NotFound("Gone.", "Look elsewhere.").toString())
    }
}
