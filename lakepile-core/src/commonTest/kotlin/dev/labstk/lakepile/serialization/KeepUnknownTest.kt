package dev.labstk.lakepile.serialization

import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.pileListOf
import dev.labstk.lakepile.pileObject
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Protects the content that a typed `update` did not change (docs/spec/typed-records.md §6). Each test
 * gives what is stored, what the class made of it, and what the class is after the change.
 */
class KeepUnknownTest {
    private fun leg(
        kilometers: Int,
        note: String? = null,
    ) = if (note == null) {
        pileObject { "kilometers" to kilometers }
    } else {
        pileObject {
            "kilometers" to kilometers
            "note" to note
        }
    }

    private fun inList(vararg items: PileValue): PileValue.Object = pileObject { "legs" to pileListOf(*items) }

    private fun check(
        stored: PileValue.Object,
        before: PileValue.Object,
        after: PileValue.Object,
        expected: PileValue.Object,
    ) = assertEquals(expected.toString(), keepUnknown(stored, before, after).toString())

    @Test
    fun aFieldTheClassDoesNotHaveStaysAlsoInsideAnObjectThatChanged() {
        check(
            stored =
                pileObject {
                    "name" to "a"
                    "colour" to "red"
                    "from" to leg(1, "keep")
                },
            before =
                pileObject {
                    "name" to "a"
                    "from" to leg(1)
                },
            after =
                pileObject {
                    "name" to "b"
                    "from" to leg(9)
                },
            expected =
                pileObject {
                    "name" to "b"
                    "colour" to "red"
                    "from" to leg(9, "keep")
                },
        )
    }

    @Test
    fun aFieldThatDidNotChangeStaysAsItIsStoredAndAKnownOneThatWasNotThereIsAdded() {
        check(
            stored = pileObject { "kilometers" to 5 },
            before =
                pileObject {
                    "kilometers" to 5.0
                    "done" to false
                },
            after =
                pileObject {
                    "kilometers" to 5.0
                    "done" to false
                },
            expected =
                pileObject {
                    "kilometers" to 5
                    "done" to false
                },
        )
    }

    @Test
    fun whatLiesInsideAFieldThatDidNotChangeStaysAsItIsStored() {
        // The class has `done` in each leg, and would add it. It reads the key in small letters, and would write it twice.
        val read =
            pileObject {
                "kilometers" to 5
                "done" to false
            }
        val before =
            pileObject {
                "name" to "a"
                "from" to read
                "legs" to pileListOf(read)
                "byKey" to pileObject { "key" to 1 }
            }
        val stored =
            pileObject {
                "name" to "a"
                "from" to leg(5)
                "legs" to pileListOf(leg(5))
                "byKey" to pileObject { "KEY" to 1 }
            }
        check(
            stored,
            before,
            after = PileValue.Object(before.fields + ("name" to PileValue.Text("b"))),
            expected = PileValue.Object(stored.fields + ("name" to PileValue.Text("b"))),
        )
    }

    @Test
    fun aFieldTheClassHadAndHasNoMoreIsRemoved() {
        check(
            stored =
                pileObject {
                    "type" to "fuel"
                    "litres" to 1.0
                    "colour" to "red"
                },
            before =
                pileObject {
                    "type" to "fuel"
                    "litres" to 1.0
                },
            after =
                pileObject {
                    "type" to "trip"
                    "kilometers" to 2
                },
            expected =
                pileObject {
                    "type" to "trip"
                    "colour" to "red"
                    "kilometers" to 2
                },
        )
    }

    @Test
    fun anObjectThatTakesThePlaceOfNothingOrOfAnotherKindIsStoredWhole() {
        check(
            stored = pileObject { "from" to null },
            before = pileObject { "from" to null },
            after = pileObject { "from" to leg(1) },
            expected = pileObject { "from" to leg(1) },
        )
        check(
            stored = pileObject { "from" to leg(1, "gone with it") },
            before = pileObject { "from" to leg(1) },
            after = pileObject { "from" to null },
            expected = pileObject { "from" to null },
        )
    }

    @Test
    fun anItemThatDidNotChangeStaysWhereverItGoes() {
        check(
            stored = inList(leg(1, "one"), leg(2, "two"), leg(3, "three")),
            before = inList(leg(1), leg(2), leg(3)),
            after = inList(leg(3), leg(1)),
            expected = inList(leg(3, "three"), leg(1, "one")),
        )
    }

    @Test
    fun equalItemsEachKeepTheirOwnInOrder() {
        check(
            stored = inList(leg(1, "first"), leg(1, "second")),
            before = inList(leg(1), leg(1)),
            after = inList(leg(1), leg(1), leg(1)),
            expected = inList(leg(1, "first"), leg(1, "second"), leg(1)),
        )
    }

    @Test
    fun inAListAsLongAsBeforeAnItemThatChangedKeepsWhatTheClassDoesNotHave() {
        check(
            stored = inList(leg(1, "one"), leg(2, "two")),
            before = inList(leg(1), leg(2)),
            after = inList(leg(1), leg(7)),
            expected = inList(leg(1, "one"), leg(7, "two")),
        )
        check(
            stored = inList(leg(1, "one"), leg(2, "two")),
            before = inList(leg(1), leg(2)),
            after = inList(leg(7), leg(1)),
            expected = inList(leg(7, "two"), leg(1, "one")),
        )
    }

    @Test
    fun severalItemsThatChangedAreTakenInOrder() {
        check(
            stored = inList(leg(1, "one"), leg(5, "five"), leg(2, "two")),
            before = inList(leg(1), leg(5), leg(2)),
            after = inList(leg(7), leg(8), leg(5)),
            expected = inList(leg(7, "one"), leg(8, "two"), leg(5, "five")),
        )
    }

    @Test
    fun inAListOfAnotherLengthAnItemThatChangedIsStoredAsTheClassHasIt() {
        check(
            stored = inList(leg(1, "one"), leg(2, "two"), leg(3, "three")),
            before = inList(leg(1), leg(2), leg(3)),
            after = inList(leg(7), leg(3)),
            expected = inList(leg(7), leg(3, "three")),
        )
    }

    @Test
    fun aListThatWasNotReadItemForItemIsReplacedWhenItChanged() {
        val stored = pileObject { "marks" to listOf("a", "a", "b") }
        val before = pileObject { "marks" to listOf("a", "b") }

        check(stored, before, after = before, expected = stored)
        check(stored, before, after = pileObject { "marks" to listOf("a", "c") }, expected = pileObject { "marks" to listOf("a", "c") })
        check(
            stored = inList(leg(1, "one"), leg(1, "other"), leg(2, "two")),
            before = inList(leg(1), leg(2)),
            after = inList(leg(1), leg(9)),
            expected = inList(leg(1), leg(9)),
        )
    }
}
