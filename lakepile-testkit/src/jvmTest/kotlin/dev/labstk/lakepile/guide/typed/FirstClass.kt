package dev.labstk.lakepile.guide.typed

// snippet:start first-class
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.inMemory
import dev.labstk.lakepile.serialization.collection
import kotlinx.serialization.Serializable

@Serializable
data class Workout(
    val activity: String,
    val minutes: Int,
    val kilometers: Double? = null,
)

suspend fun main() {
    val lake = LakePile.inMemory()
    val workouts = lake.collection<Workout>("workouts")

    workouts.add(Workout("run", minutes = 42, kilometers = 8.4))
    val recent =
        workouts.find {
            sortByDesc(createdAt)
            limit(10)
        }

    for (workout in recent) println(workout.value) // Workout(activity=run, minutes=42, kilometers=8.4)
    lake.close()
}
// snippet:end first-class
