package dev.labstk.lakepile

/**
 * Marks API that is not settled yet. It may change or be removed in any version, without the
 * notice that the rest of the public API gets.
 */
@RequiresOptIn(
    level = RequiresOptIn.Level.WARNING,
    message = "This API is not settled yet. It may change or be removed in any version.",
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY, AnnotationTarget.CONSTRUCTOR)
@MustBeDocumented
public annotation class ExperimentalLakePileApi

/**
 * Marks what one LakePile module offers to the other LakePile modules and to nobody else. An
 * application must not use it: it changes or goes away without notice.
 */
@RequiresOptIn(
    level = RequiresOptIn.Level.ERROR,
    message = "This is for LakePile's own modules. It changes or goes away without notice.",
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY, AnnotationTarget.CONSTRUCTOR)
@MustBeDocumented
public annotation class InternalLakePileApi

/** Keeps the scope of an outer `pileObject { }` out of a nested one. */
@DslMarker
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS)
public annotation class PileValueDsl
