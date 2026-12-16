package dev.labstk.lakepile

/**
 * Every failure LakePile reports. A failure has a [code] for programs, a message for people and,
 * where there is something useful to say, a [hint] on what to do.
 *
 * The codes are stable, and a server reports the same ones. A message names the thing that
 * failed (a collection, a record id) and never contains the content of a record.
 *
 * Every call that can fail is marked with `@Throws`. So a failure reaches Swift as an error that
 * can be caught, and a caller in Java has to catch it. In Kotlin nothing has to be.
 */
public sealed class LakePileException(
    /** The stable code of this kind of failure, for example `not_found`. */
    public val code: String,
    message: String,
    /** What to do about it, when there is something useful to say. */
    public val hint: String?,
    cause: Throwable?,
) : Exception(message, cause) {
    /** What failed, in a sentence for people. */
    final override val message: String = message

    /**
     * What is wrong with a query, when the failure is about one: every fault that was found, the
     * first of which gave the failure its message and hint. Empty for any other failure.
     */
    public open val diagnostics: List<Diagnostic> get() = emptyList()

    /** The code, the message and, when there is one, the hint. */
    override fun toString(): String = if (hint == null) "$code: $message" else "$code: $message Hint: $hint"

    /** `not_found`: the thing that was asked for does not exist. */
    public class NotFound(
        message: String,
        hint: String? = null,
        cause: Throwable? = null,
    ) : LakePileException("not_found", message, hint, cause)

    /** `already_exists`: a record with this id exists, and the call would not overwrite it. */
    public class AlreadyExists(
        message: String,
        hint: String? = null,
        cause: Throwable? = null,
    ) : LakePileException("already_exists", message, hint, cause)

    /** `invalid_query`: a query is not valid DamQL, or cannot be run where it was given. */
    public class InvalidQuery(
        message: String,
        hint: String? = null,
        cause: Throwable? = null,
        diagnostics: List<Diagnostic> = emptyList(),
    ) : LakePileException("invalid_query", message, hint, cause) {
        override val diagnostics: List<Diagnostic> = frozen(diagnostics)
    }

    /** `invalid_argument`: a name, an id, a value or a piece of JSON is not acceptable. */
    public class InvalidArgument(
        message: String,
        hint: String? = null,
        cause: Throwable? = null,
    ) : LakePileException("invalid_argument", message, hint, cause)

    /** `limit_exceeded`: something is larger than a limit of the lake allows. */
    public class LimitExceeded(
        message: String,
        hint: String? = null,
        cause: Throwable? = null,
        diagnostics: List<Diagnostic> = emptyList(),
    ) : LakePileException("limit_exceeded", message, hint, cause) {
        override val diagnostics: List<Diagnostic> = frozen(diagnostics)
    }

    /** `conflict`: the call cannot be carried out in the state the lake is in. */
    public class Conflict(
        message: String,
        hint: String? = null,
        cause: Throwable? = null,
    ) : LakePileException("conflict", message, hint, cause)

    /** `unauthorized`: the server does not know who is calling. */
    public class Unauthorized(
        message: String,
        hint: String? = null,
        cause: Throwable? = null,
    ) : LakePileException("unauthorized", message, hint, cause)

    /** `forbidden`: the caller is known and may not do this. */
    public class Forbidden(
        message: String,
        hint: String? = null,
        cause: Throwable? = null,
    ) : LakePileException("forbidden", message, hint, cause)

    /** `storage_corrupt`: a file of the lake is damaged or was tampered with. */
    public class StorageCorrupt(
        message: String,
        hint: String? = null,
        cause: Throwable? = null,
    ) : LakePileException("storage_corrupt", message, hint, cause)

    /** `wrong_key`: the key given does not open this lake. */
    public class WrongKey(
        message: String,
        hint: String? = null,
        cause: Throwable? = null,
    ) : LakePileException("wrong_key", message, hint, cause)

    /** `key_unavailable`: the key of this lake cannot be reached right now. */
    public class KeyUnavailable(
        message: String,
        hint: String? = null,
        cause: Throwable? = null,
    ) : LakePileException("key_unavailable", message, hint, cause)

    /** `closed`: the lake was closed before this call. */
    public class Closed(
        message: String,
        hint: String? = null,
        cause: Throwable? = null,
    ) : LakePileException("closed", message, hint, cause)

    /** `unavailable`: the lake cannot be reached right now; the call may work later. */
    public class Unavailable(
        message: String,
        hint: String? = null,
        cause: Throwable? = null,
    ) : LakePileException("unavailable", message, hint, cause)
}
