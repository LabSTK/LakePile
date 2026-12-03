package dev.labstk.lakepile.guide

// snippet:start first-program
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.inMemory
import dev.labstk.lakepile.pileObject

suspend fun main() {
    val lake = LakePile.inMemory()
    val events = lake.collection("events")

    val saved = events.add(pileObject { "type" to "fuel"; "litres" to 41.2; "odometer" to 48_210 })

    println(events.get(saved.id)?.data) // {"type":"fuel","litres":41.2,"odometer":48210}
    lake.close()
}
// snippet:end first-program
