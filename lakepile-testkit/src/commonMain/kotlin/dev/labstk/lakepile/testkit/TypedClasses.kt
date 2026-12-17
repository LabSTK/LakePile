package dev.labstk.lakepile.testkit

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.time.Instant

// The classes that the typed part of LakePileContract stores.

@Serializable
internal data class TypedWorkout(
    val activity: String,
    val minutes: Int,
    val startedAt: Instant? = null,
    val done: Boolean = false,
)

@Serializable
internal sealed interface TypedEvent {
    @Serializable
    @SerialName("fuel")
    data class Fuel(
        val litres: Double,
    ) : TypedEvent

    @Serializable
    @SerialName("trip")
    data class Trip(
        val kilometers: Int,
    ) : TypedEvent
}

@Serializable
internal sealed interface TypedClash {
    @Serializable
    @SerialName("car")
    data class Car(
        val type: String,
    ) : TypedClash
}

@Serializable
internal data class HoldsClash(
    val clashes: List<TypedClash>,
)

/** A class that cannot read what it writes. */
@Serializable
internal class OneWay(
    val minutes: Int,
    var seconds: Int = minutes * 60,
) {
    init {
        require(seconds != 60) { "one minute was $seconds" }
    }
}

internal class WithoutSerializer

/** A class that calls [look] each time it is read. */
@Serializable
internal class WatchedClass(
    val number: Int,
) {
    init {
        look()
    }

    companion object {
        var look: () -> Unit = {}
    }
}
