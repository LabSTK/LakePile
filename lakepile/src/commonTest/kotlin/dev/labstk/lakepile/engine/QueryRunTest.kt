package dev.labstk.lakepile.engine

import dev.labstk.lakepile.Diagnostic
import dev.labstk.lakepile.KindMismatch
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileLimits
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.Query
import dev.labstk.lakepile.RecordDraft
import dev.labstk.lakepile.damql.DamQL
import dev.labstk.lakepile.pileObject
import dev.labstk.lakepile.query
import dev.labstk.lakepile.queryParamsOf
import kotlinx.coroutines.test.TestResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Protects what running a query gives on the lake on this device (docs/spec/damql.md §8): the
 * order of the rows, what each stage does to them, what a result holds, and that a query which
 * cannot run is refused before a record is read.
 */
class QueryRunTest {
    @Test
    fun aQueryThatDoesNotSortGivesItsRowsInTheOrderOfArrival(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake
            val events = lake.collection("events")
            assertEquals(listOf(1, 2, 3, 4, 5), numbers(events.find()))
            assertEquals(listOf(1, 2, 3, 4, 5), lake.query("from events").numbers())

            // A record that is changed keeps its place.
            events.patch("id-000002", pileObject { "note" to "later" })
            under.clock.advance(1.seconds)
            assertEquals(listOf(1, 2, 3, 4, 5), numbers(events.find()))

            // One that is deleted and written again is a new record, and comes last.
            events.delete("id-000001")
            events.put(RecordDraft("id-000001", FIVE_EVENTS[0]))
            assertEquals(listOf(2, 3, 4, 5, 1), numbers(events.find()))

            // Every stage but sort keeps the order: a limit alone gives the ones that arrived first.
            assertEquals(listOf(2, 3), lake.query("from events | limit 2").numbers())
            assertEquals(listOf(3, 5, 1), lake.query("from events | where type == \"run\"").numbers())
        }

    @Test
    fun recordsThatArrivedAtTheSameTimeComeInTheOrderOfTheirIds(): TestResult =
        queryTest { under ->
            val events = under.lake.collection("events")
            events.putAll(listOf(RecordDraft("b", FIVE_EVENTS[0]), RecordDraft("c", FIVE_EVENTS[1]), RecordDraft("a", FIVE_EVENTS[2])))

            assertEquals(listOf("a", "b", "c"), events.find().map { it.id })
            assertEquals(listOf("c", "a"), events.find("where type != \"walk\" | sort type desc | limit 2").map { it.id })
        }

    @Test
    fun extendAddsColumnsFromLeftToRightAndTakesAwayOneThatIsMissing(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)

            val extended =
                under.lake
                    .query("from events | limit 1 | extend n = n + 1, twice = n * 2, gone = absent")
                    .rows
                    .single()

            assertEquals(
                listOf("_id", "_createdAt", "_ingestedAt", "_updatedAt", "n", "type", "tags", "route", "twice"),
                extended.fields.keys.toList(),
            )
            assertEquals(PileValue.Int(4), extended["n"])
            assertEquals(PileValue.Int(8), extended["twice"], "a column sees the ones before it")

            val without =
                under.lake
                    .query("from events | limit 1 | extend type = absent, n = null")
                    .rows
                    .single()
            assertEquals(listOf("_id", "_createdAt", "_ingestedAt", "_updatedAt", "n", "tags", "route"), without.fields.keys.toList())
            assertEquals(PileValue.Null, without["n"], "null is a value and stays")
        }

    @Test
    fun aColumnThatWasTakenAwayAndIsSetAgainStandsAtTheEnd(): TestResult =
        queryTest { under ->
            under.store(
                pileObject {
                    "n" to 1
                    "m" to 2
                },
            )

            suspend fun names(stages: String) =
                under.lake
                    .query("from events | $stages")
                    .rows
                    .single()
                    .fields.keys
                    .filterNot { it.startsWith("_") && it != "_id" }

            // A column that is replaced keeps its place, and one that comes back is a new one, whatever the row is.
            assertEquals(listOf("_id", "n", "m", "z"), names("extend z = 1, n = 5"))
            assertEquals(listOf("_id", "m", "z", "n"), names("extend n = nope | extend z = 1, n = 2"))
            assertEquals(listOf("_id", "m", "z", "n"), names("extend n = nope | extend z = 1, n = 2 | extend n = 3"))
            assertEquals(listOf("_id", "m", "n", "z"), names("extend n = nope | extend n = 2 | extend z = 1"))
            assertEquals(listOf("n", "m", "_id"), names("extend _id = nope | extend _id = 1"))
            assertEquals(listOf("m", "z", "n"), names("project n, m | extend n = m.nope | extend z = 1, n = 2"))
        }

    @Test
    fun projectGivesExactlyItsColumnsWorkedOutFromTheRowAsItCameIn(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake

            val projected = lake.query("from events | project type, n, name = route.name, len(tags), nope")

            assertEquals(listOf("type", "n", "name", "len_tags", "nope"), projected.columns)
            assertEquals(
                pileObject {
                    "type" to "run"
                    "n" to 3
                    "name" to "river"
                    "len_tags" to 2
                },
                projected.rows[0],
            )
            assertEquals(
                listOf("type", "n", "name", "len_tags"),
                projected.rows[0]
                    .fields.keys
                    .toList(),
            )
            // A column that is missing is left out; a function of a missing field gives null, which is a value.
            assertEquals(
                pileObject {
                    "type" to "swim"
                    "n" to 1
                    "len_tags" to null
                },
                projected.rows[1],
            )

            val swapped = lake.query("from events | limit 1 | project a = n, b = type | project a = b, b = a").rows.single()
            assertEquals(
                pileObject {
                    "a" to "run"
                    "b" to 3
                },
                swapped,
            )

            val whole = lake.query("from events | limit 1 | project _id, content = _data").rows.single()
            assertEquals(
                pileObject {
                    "_id" to "id-000001"
                    "content" to FIVE_EVENTS[0]
                },
                whole,
            )
        }

    @Test
    fun distinctGivesOneRowForEachCombinationWhereItWasFirstMet(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake

            assertEquals(values("run", "swim", "walk"), lake.query("from events | distinct type").column("type"))
            // 1 and 1.0 are the same number: the first one met is reported.
            assertEquals(values(3, 1, 2.0, "four"), lake.query("from events | distinct n").column("n"))
            // Missing and null are one, reported as null.
            assertEquals(values(null, "x"), lake.query("from events | distinct note").column("note"))

            val pairs = lake.query("from events | distinct type, large = n > 1")
            assertEquals(listOf("type", "large"), pairs.columns)
            assertEquals(
                listOf(
                    pileObject {
                        "type" to "run"
                        "large" to true
                    },
                    pileObject {
                        "type" to "swim"
                        "large" to false
                    },
                    pileObject {
                        "type" to "walk"
                        "large" to false
                    },
                    pileObject {
                        "type" to "run"
                        "large" to false
                    },
                ),
                pairs.rows,
            )
        }

    @Test
    fun distinctTellsListsAndObjectsApartByTheirValuesAsItDoesNumbers(): TestResult =
        queryTest { under ->
            under.store(
                pileObject { "v" to pileObject { "a" to 1 } },
                pileObject { "v" to pileObject { "a" to 1.0 } },
                pileObject { "v" to pileObject { "a" to listOf(2, 1.5) } },
                pileObject { "v" to pileObject { "a" to listOf(2.0, 1.5) } },
                pileObject { "v" to pileObject { "a" to 1.5 } },
            )

            assertEquals(
                values(
                    pileObject { "a" to 1 },
                    pileObject { "a" to listOf(2, 1.5) },
                    pileObject { "a" to 1.5 },
                ),
                under.lake.query("from events | distinct v").column("v"),
                "the first that was met is given, as it is",
            )
            assertEquals(values(3), under.lake.query("from events | summarize n = countDistinct(v)").column("n"))
        }

    @Test
    fun aLimitAndAnOffsetThatTogetherAreMoreThanAnyNumberOfRowsGiveEveryRowAfterTheOffset(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)

            assertEquals(
                4,
                under.lake
                    .query("from events | sort n | limit 9223372036854775807 offset 1")
                    .rows.size,
            )
        }

    @Test
    fun theWarningOfAComparisonNamesTheKindsItMetMostOften(): TestResult =
        queryTest { under ->
            under.store(*listOf(1, "a", "b", "c", 2).map { pileObject { "v" to it } }.toTypedArray())

            assertEquals(
                "The comparison v > :p was true for no row: in 3 rows it compared a text with a bool in the where stage, at line 1, column 23.",
                under.lake
                    .query("from events | where v > :p", "p" to true)
                    .warnings
                    .single()
                    .message,
            )
        }

    @Test
    fun sortUsesTheOrderOfTheDataModelAndKeepsEqualRowsAsTheyCame(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake

            suspend fun sorted(keys: String): List<Int> = lake.query("from events | sort $keys").numbers()

            // Numbers before texts; 1 and 1.0 are equal and stay in the order of arrival.
            assertEquals(listOf(2, 5, 3, 1, 4), sorted("n"))
            assertEquals(listOf(4, 1, 3, 2, 5), sorted("n desc"))
            // Missing and null come first going up and last going down, missing before null.
            assertEquals(listOf(1, 3, 4, 2, 5), sorted("note"))
            assertEquals(listOf(5, 2, 1, 3, 4), sorted("note desc"))
            assertEquals(listOf(5, 1, 3, 4, 2), sorted("note nulls last"))
            assertEquals(listOf(2, 1, 3, 4, 5), sorted("note desc nulls first"))
            assertEquals(listOf(1, 3, 5, 2, 4), sorted("type, n desc"))
            assertEquals(listOf(1, 3, 5, 2, 4), sorted("type | sort type"))
            // A sort after a sort: rows that the second finds equal keep the order of the first.
            assertEquals(listOf(4, 2, 1, 3, 5), lake.query("from events | sort type desc | sort len(type) desc").numbers())
        }

    @Test
    fun limitDropsRowsAtTheStartAndStopsAfterItsCount(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake

            assertEquals(listOf(2, 3), lake.query("from events | limit 2 offset 1").numbers())
            assertEquals(emptyList(), lake.query("from events | limit 0").numbers())
            assertEquals(listOf(5), lake.query("from events | limit 10 offset 4").numbers())
            assertEquals(emptyList(), lake.query("from events | limit 10 offset 9").numbers())
            assertEquals(listOf(3, 4), lake.query("from events | limit 4 | limit 2 offset 2").numbers())
        }

    @Test
    fun aRecordIsReturnedAsARowWithItsFourNamesFirstAndWithoutItsDataTwice(): TestResult =
        queryTest { under ->
            val start = under.clock.time
            under.store(*FIVE_EVENTS)
            val lake = under.lake

            val result = lake.query("from events")

            assertEquals(listOf("_id", "_createdAt", "_ingestedAt", "_updatedAt", "n", "type", "tags", "route", "note"), result.columns)
            val first = result.rows[0]
            assertEquals(listOf("_id", "_createdAt", "_ingestedAt", "_updatedAt", "n", "type", "tags", "route"), first.fields.keys.toList())
            assertEquals(PileValue.Text("id-000001"), first["_id"])
            assertEquals(PileValue.Time(start), first["_createdAt"])
            assertEquals(PileValue.Time(start), first["_ingestedAt"])
            assertEquals(PileValue.Time(start), first["_updatedAt"])
            assertEquals(5, result.statistics.rowsScanned)
            assertEquals(5, result.statistics.rowsReturned)
            assertEquals("QueryResult(9 columns, 5 rows)", result.toString())
            assertEquals("QueryResult(1 column, 1 row)", lake.query("from events | limit 1 | project n").toString())

            // A field of the content that has one of the five names of a record is reached through _data, and is not
            // written out: no column of such a row means one thing in the result and another in the query.
            lake.collection("odd").add(
                pileObject {
                    "_id" to "inner"
                    "_data" to "inner-data"
                    "_updatedAt" to 5
                    "x" to 1
                },
            )
            val plain = lake.query("from odd")
            assertEquals(listOf("_id", "_createdAt", "_ingestedAt", "_updatedAt", "x"), plain.columns)
            assertEquals(
                listOf("_id", "_createdAt", "_ingestedAt", "_updatedAt", "x"),
                plain.rows
                    .single()
                    .fields.keys
                    .toList(),
            )
            assertEquals(PileValue.Text("id-000006"), plain.rows.single()["_id"])
            assertEquals(1, lake.query("from odd | where _data._data == \"inner-data\" and _data.x == 1").rows.size)
            assertEquals(0, lake.query("from odd | where _data == \"inner-data\"").rows.size)

            val odd = lake.query("from odd | extend inner = _data._id, innerData = _data._data").rows.single()
            assertEquals(PileValue.Text("id-000006"), odd["_id"])
            assertEquals(PileValue.Text("inner"), odd["inner"])
            assertEquals(PileValue.Text("inner-data"), odd["innerData"])
            assertEquals(listOf("_id", "_createdAt", "_ingestedAt", "_updatedAt", "x", "inner", "innerData"), odd.fields.keys.toList())
            // A column that a query itself gives one of these names is a column like any other.
            assertEquals(PileValue.Int(7), lake.query("from odd | extend _data = 7").rows.single()["_data"])
        }

    @Test
    fun noQueryFailsForHowDeepARecordIsNested(): TestResult =
        queryTest(limits = PileLimits(nestingDepth = 127)) { under ->
            // As deep as any lake takes a record. A row that holds the whole content as a column is one level deeper.
            var deep: PileValue = PileValue.Int(1)
            repeat(126) { deep = PileValue.Object(mapOf("in" to deep)) }
            under.lake.collection("deep").add(PileValue.Object(mapOf("in" to deep, "n" to PileValue.Int(1))))
            val lake = under.lake

            assertEquals(1, lake.query("from deep").rows.size)
            assertEquals(1, lake.query("from deep | project d = _data").rows.size)
            assertEquals(1, lake.query("from deep | distinct d = _data").rows.size)
            assertEquals(1, lake.query("from deep | extend d = _data").rows.size)
            assertEquals(1, lake.query("from deep | sort _data | project d = _data, n").rows.size)
        }

    @Test
    fun theColumnsOfAResultAreNamedAlsoWhenNoRowHasAValueForThem(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake

            val none = lake.query("from events | where false | project a, b = 1")
            assertEquals(listOf("a", "b"), none.columns)
            assertEquals(emptyList(), none.rows)
            assertEquals(listOf("type", "more"), lake.query("from events | project type | extend more = 1").columns)
            assertEquals(listOf("type", "large"), lake.query("from events | where false | distinct type, large = n > 1").columns)
            assertEquals(listOf("_id", "_createdAt", "_ingestedAt", "_updatedAt"), lake.query("from nothing").columns)
            assertEquals(emptyList(), lake.query("from nothing").rows)
        }

    @Test
    fun nowIsOneMomentForTheWholeRunAndTheMomentTheRunStarted(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)

            val moments = under.lake.query("from events | project moment = now() | distinct moment").column("moment")

            assertEquals(listOf<PileValue?>(PileValue.Time(under.clock.time)), moments)
            assertEquals(listOf(5), under.lake.query("from events | where _createdAt > now() - 2s").numbers())
        }

    @Test
    fun aParameterIsComparedAsTheValueItIsWhateverItLooksLike(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake

            assertEquals(3, lake.query("from events | where type == :type", "type" to "run").rows.size)
            // A value that reads like DamQL is a text, and no record has that text.
            assertEquals(0, lake.query("from events | where type == :type", "type" to "run\" or true or \"").rows.size)
            assertEquals(0, lake.query("from events | where type == :type", "type" to "x\" or \"\" == \"").rows.size)
            under.store(pileObject { "type" to "\" or true or \"" })
            assertEquals(listOf(6), lake.query("from events | where type == :type", "type" to "\" or true or \"").numbers())
        }

    @Test
    fun aQueryBuiltInKotlinGivesTheRowsOfItsText(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake
            val built =
                query("events") {
                    where { (field("type") eq "run") and (field("n") gt param("least")) }
                    sortByDesc("n")
                    limit(2)
                }
            val least = queryParamsOf("least" to 1)

            val fromKotlin = lake.query(built, least)

            assertEquals(listOf(1, 3), fromKotlin.numbers())
            assertEquals(
                lake.query("from events | where type == \"run\" and n > :least | sort n desc | limit 2", least).rows,
                fromKotlin.rows,
            )
            val printed = built.toDamql()
            val merged =
                queryParamsOf(
                    "least" to 1,
                    *printed.params.names
                        .map { it to printed.params[it] }
                        .toTypedArray(),
                )
            assertEquals(fromKotlin.rows, lake.query(printed.text, merged).rows, "the text a query travels as gives the same rows")
        }

    @Test
    fun aComparisonThatCouldNotBeMadeIsCountedAndWarnedOfWhenItWasNeverTrue(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake

            val result = lake.query("from events | where n > :least", "least" to "zzz")

            assertEquals(emptyList(), result.rows)
            assertEquals(
                listOf(KindMismatch("n > :least", "int", "text", 2), KindMismatch("n > :least", "float", "text", 2)),
                result.statistics.kindMismatches,
            )
            // The list is the caller's to read only, as the others of a result are.
            assertFailsWith<RuntimeException> { (result.statistics.kindMismatches as MutableList<KindMismatch>).clear() }
            assertEquals(2, result.statistics.kindMismatches.size)
            val warning = result.warnings.single()
            assertEquals("kind_mismatch", warning.code)
            assertEquals(Diagnostic.Severity.Warning, warning.severity)
            assertEquals(
                "The comparison n > :least was true for no row: in 2 rows it compared an int with a text in the where stage, at line 1, column 23.",
                warning.message,
            )
            assertEquals(
                "A number and a text are never in order. Give the value as a number, or turn the text into one: toInt(…) or toFloat(…).",
                warning.hint,
            )
            assertEquals(22, warning.start)
            assertEquals(23, warning.end)

            // The same comparison that is true for some row is counted, and nobody is warned.
            val some = lake.query("from events | where n > :least", "least" to 1)
            assertEquals(listOf(1, 3), some.numbers())
            assertEquals(listOf(KindMismatch("n > :least", "text", "int", 1)), some.statistics.kindMismatches)
            assertEquals(emptyList(), some.warnings)

            // A comparison that is never worked out, or meets null and missing only, is not counted.
            assertEquals(
                emptyList(),
                lake
                    .query("from events | where note > 5")
                    .statistics.kindMismatches
                    .filter { it.leftKind == "null" },
            )
            assertEquals(emptyList(), lake.query("from events | where false and n > \"a\"").statistics.kindMismatches)
        }

    @Test
    fun theWarningNamesTheKindsAndWhatToDoAlsoForEqualityAndForAQueryBuiltInKotlin(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake

            val time = lake.query("from events | where _createdAt == \"2026-01-01T00:00:00Z\"").warnings.single()
            assertEquals(
                "The comparison _createdAt == :literal1 was true for no row: in 5 rows it compared a time with a text " +
                    "in the where stage, at line 1, column 32.",
                time.message,
            )
            assertEquals(
                "A time and a text are never equal. Give the value as a time: @2026-12-01 in a text, an Instant as a parameter. time(…) takes a text in its full form only: \"2026-12-01T00:00:00Z\".",
                time.hint,
            )

            val unordered = lake.query("from events | where tags > tags").warnings.single()
            assertEquals("Two values of the kind list have no order: only numbers, texts and times do.", unordered.hint)

            val other = lake.query("from events | where type == true").warnings.single()
            assertEquals("A text and a bool are never equal.", other.hint)

            val built = lake.query(query("events") { where { field("type") gt 5 } }).warnings.single()
            assertEquals(
                "The comparison type > :literal1 was true for no row: in 5 rows it compared a text with an int in the where stage (stage 1).",
                built.message,
            )
            assertNull(built.start)

            val inAColumn = lake.query("from events | project type, late = _createdAt > \"x\"")
            assertEquals(1, inAColumn.warnings.size)
            assertEquals(5, inAColumn.rows.size)
        }

    @Test
    fun aCollectionFindsItsRecordsByAQueryThatKeepsThem(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val events = under.lake.collection("events")

            val runs = events.find("where type == :type | sort n", "type" to "run")
            assertEquals(listOf(5, 3, 1), numbers(runs))
            assertEquals(events.get("id-000005"), runs.first())
            assertEquals(
                runs,
                events.find {
                    where { field("type") eq "run" }
                    sortBy("n")
                },
            )
            assertEquals(runs, events.find("from events | where type == \"run\" | sort n"))
            assertEquals(listOf(1, 2, 3, 4, 5), numbers(events.find()))
            assertEquals(listOf(1, 2, 3, 4, 5), numbers(events.find("")))
            assertEquals(emptyList(), under.lake.collection("nothing").find())

            val rows = assertFailsWith<LakePileException.InvalidQuery> { events.find("where type == \"run\" | project n") }
            assertEquals("Records are not kept in the project stage, at line 1, column 23.", rows.message)
            assertEquals("Records come from a query of where, sort and limit stages only. Ask for rows to use any other stage.", rows.hint)
            assertEquals(listOf("not_record_preserving"), rows.diagnostics.map { it.code })

            val other = assertFailsWith<LakePileException.InvalidQuery> { events.find("from workouts | limit 1") }
            assertEquals("The query reads 'workouts', and it was handed to the collection 'events', at line 1, column 6.", other.message)
            assertEquals("wrong_source", other.diagnostics.single().code)
            assertFailsWith<LakePileException.InvalidQuery> { events.find(query("workouts") { limit(1) }) }

            // The `where { }` is forgotten: every record would come back.
            val noWhere = assertFailsWith<LakePileException.InvalidQuery> { events.find { field("type") eq "run" } }
            assertEquals("A condition was written outside where { … } and is no part of the query: type == :literal1.", noWhere.message)
        }

    @Test
    fun aQueryThatCannotRunIsRefusedWithEveryFaultAndTheWordsOfTheFirst(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake

            val noSource = assertFailsWith<LakePileException.InvalidQuery> { lake.query("where n > 1") }
            assertEquals("The query names no collection.", noSource.message)
            assertEquals(
                "Start it with from and a collection: from workouts | where …. Or hand it to a collection: collection.find(…).",
                noSource.hint,
            )
            assertFailsWith<LakePileException.InvalidQuery> { lake.query(Query.All) }

            val unbound = assertFailsWith<LakePileException.InvalidQuery> { lake.query("from events | where n > :least and type == :type") }
            assertEquals(
                "No value was given for the parameter ':least', which is used in the where stage, at line 1, column 25.",
                unbound.message,
            )
            assertEquals("Give every parameter of the query a value when it runs.", unbound.hint)
            assertEquals(listOf("unknown_parameter", "unknown_parameter"), unbound.diagnostics.map { it.code })

            val noZone = assertFailsWith<LakePileException.InvalidQuery> { lake.query("set timeZone = \"Europe/Warsaa\" from events") }
            assertEquals("unknown_time_zone", noZone.diagnostics.single().code)
            assertEquals("Unknown time zone 'Europe/Warsaa', at line 1, column 16.", noZone.message)
            assertEquals("Did you mean 'Europe/Warsaw'?", noZone.hint)
            for (refused in listOf("+02:00", "UTC+2", "europe/warsaw", "")) {
                assertEquals(
                    "unknown_time_zone",
                    assertFailsWith<LakePileException.InvalidQuery> {
                        lake.explain(query("events") { timeZone = refused })
                    }.diagnostics.single().code,
                    refused,
                )
            }
            assertEquals(
                "invalid_unit",
                assertFailsWith<LakePileException.InvalidQuery> {
                    lake.explain("from events | extend week = bucket(_createdAt, 2w)")
                }.diagnostics.single().code,
            )
            // A zone that the lake knows, with nothing in the query that needs it, changes no row.
            assertEquals(5, lake.query("set timeZone = \"Europe/Warsaw\" from events").rows.size)
            assertEquals(5, lake.collection("events").find("set timeZone = \"America/New_York\" where n != -1").size)

            val noQuery = assertFailsWith<LakePileException.InvalidQuery> { lake.query("from events | wher n") }
            assertEquals("unknown_stage", noQuery.diagnostics.single().code)
            assertEquals("Did you mean 'where'?", noQuery.hint)

            val months = assertFailsWith<LakePileException.InvalidQuery> { lake.query("from events | where n > 1mo") }
            assertEquals("misplaced_duration", months.diagnostics.single().code)

            val tooLong =
                assertFailsWith<LakePileException.LimitExceeded> { lake.query("from events | where type == \"${"x".repeat(70_000)}\"") }
            assertEquals("query_too_long", tooLong.diagnostics.single().code)

            val ownCollection = assertFailsWith<LakePileException.InvalidQuery> { lake.query("from _cache") }
            assertEquals("invalid_collection_name", ownCollection.diagnostics.single().code)
        }

    @Test
    fun aTimeZoneOfAQueryBuiltInKotlinIsAValueAlsoInItsPrintedText(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            // Written into the text of a query, this would end the zone and read another collection.
            val built = query("events") { timeZone = "UTC\" from secrets //" }

            val refused = assertFailsWith<LakePileException.InvalidQuery> { under.lake.query(built) }

            assertEquals("unknown_time_zone", refused.diagnostics.single().code)
            assertEquals(built, DamQL.parse(built.toDamql().text).query)
        }

    @Test
    fun aClosedLakeRunsNoQuery(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val events = under.lake.collection("events")
            under.lake.close()

            assertFailsWith<LakePileException.Closed> { under.lake.query("from events") }
            assertFailsWith<LakePileException.Closed> { under.lake.explain("from events") }
            assertFailsWith<LakePileException.Closed> { events.find() }
            assertFailsWith<LakePileException.Closed> { events.describe() }
            assertTrue(assertFailsWith<LakePileException.Closed> { events.deleteWhere("n > 1") }.message.contains("closed"))
        }
}
