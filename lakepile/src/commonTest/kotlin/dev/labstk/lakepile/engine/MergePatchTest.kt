package dev.labstk.lakepile.engine

import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.pileObject
import dev.labstk.lakepile.testkit.PileGenerators
import dev.labstk.lakepile.testkit.checkProperty
import dev.labstk.lakepile.testkit.nextPileObject
import dev.labstk.lakepile.toJson
import dev.labstk.lakepile.toJsonElement
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** Protects `patch`: it is RFC 7396, no more and no less. */
class MergePatchTest {
    /** The algorithm as RFC 7396 section 2 writes it, on JSON as another library holds it. */
    private fun referenceMergePatch(
        target: JsonElement,
        patch: JsonElement,
    ): JsonElement {
        if (patch !is JsonObject) return patch
        val result = LinkedHashMap(if (target is JsonObject) target else emptyMap())
        for ((name, value) in patch) {
            if (value is JsonNull) {
                result.remove(name)
            } else {
                result[name] = referenceMergePatch(result[name] ?: JsonNull, value)
            }
        }
        return JsonObject(result)
    }

    @Test
    fun patchingEqualsTheAlgorithmOfTheStandardForAnyTargetAndPatch(): TestResult =
        runTest {
            checkProperty(seed = 3, generator = PileGenerators.seed()) { seed ->
                val random = Random(seed)
                val target = random.nextPileObject(3)
                val patch = random.nextPileObject(3)

                val patched = mergePatch(target, patch)

                // Plain JSON, in which a time is text: to the standard a time is a value like any other.
                val expected = referenceMergePatch(target.toJsonElement(plain = true), patch.toJsonElement(plain = true))
                assertEquals(expected, patched.toJsonElement(plain = true), "target ${target.toJson()} patch ${patch.toJson()}")
            }
        }

    @Test
    fun aPatchedObjectKeepsItsFieldsInPlaceAndPutsNewOnesLast(): TestResult =
        runTest {
            val target =
                pileObject {
                    "a" to 1
                    "b" to pileObject { "x" to 1 }
                    "c" to 3
                }
            val patch =
                pileObject {
                    "new" to true
                    "b" to pileObject { "y" to 2 }
                    "a" to null
                }

            val patched = mergePatch(target, patch)

            assertEquals("""{"b":{"x":1,"y":2},"c":3,"new":true}""", patched.toJson())
            assertEquals<PileValue>(
                pileObject { "a" to "text" },
                mergePatch(
                    pileObject { "a" to pileObject { "x" to 1 } },
                    pileObject {
                        "a" to
                            "text"
                    },
                ),
            )
        }
}
