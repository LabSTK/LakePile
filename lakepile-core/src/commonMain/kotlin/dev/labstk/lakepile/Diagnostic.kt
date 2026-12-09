package dev.labstk.lakepile

/**
 * Something that is wrong with a query, found before the query runs.
 *
 * A diagnostic never repeats a value of the query: not the inside of a text, not a number, not
 * the value of a parameter. It may name a word, a function, a field, a column or a parameter.
 */
public data class Diagnostic(
    /** The stable code of this kind of fault, for programs: `unknown_function`, `syntax_error`. */
    val code: String,
    /** What is wrong and where, in a sentence for people. */
    val message: String,
    /** What to do about it, when there is something useful to say. Default `null`. */
    val hint: String? = null,
    /** Whether the query cannot run, or can run and may not do what was meant. Default [Severity.Error]. */
    val severity: Severity = Severity.Error,
    /**
     * Where the fault starts in the text of the query, counted from 0 as a `String` is indexed,
     * or `null` when the query did not come from text. Default `null`.
     */
    val start: Int? = null,
    /** The position just after the fault in the text, or `null` when the query did not come from text. Default `null`. */
    val end: Int? = null,
) {
    /** How serious a [Diagnostic] is. */
    public enum class Severity {
        /** The query cannot run. */
        Error,

        /** The query can run, and may not do what was meant. */
        Warning,
    }
}
