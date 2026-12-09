package dev.labstk.lakepile.guide.query

// snippet:start first-query
import dev.labstk.lakepile.damql.DamQL
import dev.labstk.lakepile.query

fun main() {
    val longRuns =
        query("workouts") {
            where { (field("activity") eq "run") and (field("distanceKilometers") gt 5) }
            sortByDesc(createdAt)
            limit(12)
        }

    println(longRuns.toDamql(inlineLiterals = true).text)
    // from workouts
    // | where activity == "run" and distanceKilometers > 5
    // | sort _createdAt desc
    // | limit 12

    val typed = DamQL.parse("from workouts | where activity == \"run\" and distanceKilometers > 5 | sort _createdAt desc | limit 12")
    println(typed.query == longRuns) // true
}
// snippet:end first-query
