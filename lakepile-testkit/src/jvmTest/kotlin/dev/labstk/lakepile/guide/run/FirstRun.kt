package dev.labstk.lakepile.guide.run

// snippet:start first-run
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.find
import dev.labstk.lakepile.inMemory
import dev.labstk.lakepile.pileObject
import dev.labstk.lakepile.query

suspend fun main() {
    val lake = LakePile.inMemory()
    val workouts = lake.collection("workouts")
    workouts.add(
        pileObject {
            "activity" to "run"
            "distanceKilometers" to 8.4
            "minutes" to 42
        },
    )
    workouts.add(
        pileObject {
            "activity" to "swim"
            "distanceKilometers" to 1.5
            "minutes" to 35
        },
    )
    workouts.add(
        pileObject {
            "activity" to "run"
            "distanceKilometers" to 21.1
            "minutes" to 118
        },
    )

    // Rows: what a query makes of the records.
    val runs =
        lake.query(
            "from workouts | where activity == :activity | project distanceKilometers, minutes | sort minutes desc",
            "activity" to "run",
        )
    for (row in runs.rows) println(row)
    // {"distanceKilometers":21.1,"minutes":118}
    // {"distanceKilometers":8.4,"minutes":42}

    // Records: the ones a collection finds.
    val longest =
        workouts.find {
            where { field("activity") eq "run" }
            sortByDesc("distanceKilometers")
            limit(1)
        }
    println(longest.single().data)
    // {"activity":"run","distanceKilometers":21.1,"minutes":118}

    lake.close()
}
// snippet:end first-run
