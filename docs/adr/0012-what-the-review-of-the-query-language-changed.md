# 0012. What the review of the query language changed

- **Status:** Accepted
- **Date:** 2026-12-10
- **Version:** 0.1.6

## Context

Version 0.1.5 brought the query model, its builders in Kotlin and DamQL text
([0011](0011-what-the-query-language-settled-beyond-its-design.md)). A fresh review of it on
2026-12-10 found twelve things. Seven were faults with one sensible fix. Five were questions of
design or of tooling, and the owner decided them on the same day. This record holds those five
decisions, and five smaller ones that were made while the fixes were built.

What the review found behind the five questions:

1. A query may use a parameter that was not given. The check looked for a near name ("Did you
   mean ':activity'?") for every such use, also after its hundredth diagnostic, among all the
   names that were given. One text of 64 KiB with 4 000 names given took 22 seconds, and nothing
   bounded the number of parameters.
2. A mark that changes the direction of text was refused in a comment and accepted, as the
   character itself, in a text literal and in a quoted name. Such a mark works on to the end of
   its line, past the closing quote: whoever is shown the text sees the rest of the line written
   backwards. The specification allowed it, and a fixture pinned it.
3. In `summarize { }`, a group written like an aggregate, `"week" to bucket(createdAt, 1.weeks)`
   on a line of its own, compiled without a warning and was left out of the query. Inside the
   block that `to` was Kotlin's own, which makes a pair that nothing takes.
4. Five files of the repository held a direction mark or a line separator as the character
   itself, nine in all. In one document the escape was meant, and the rest of its line was
   drawn backwards.
5. Nothing of the query API carried `@ExperimentalLakePileApi`, although parts of it are open.

## Decision

1. **The parameters of a query get no limit of their own.** What is bounded is the work: the
   checks stop at a hundred diagnostics and look at nothing of the query after that, and a near
   name for a parameter is looked for among the first hundred names that were given. How much a
   caller can send at all will be the limit on the body of a request, with the server.
2. **What the printer writes as an escape, the reader takes only as an escape.** In a text
   literal and in a quoted name these characters are a syntax fault when they stand as
   themselves, with a hint that shows the escape: U+007F to U+009F, U+2028 to U+202E and U+2066
   to U+2069, next to the characters below U+0020, which already were. They are the characters
   a comment refuses. No query text can hold one of them as itself anywhere.
3. **`summarize { }` refuses a group that was not handed to `by(…)`.** Inside the block,
   `"name" to <expression>` is the block's own `to`: it makes a group column, which `by(…)`
   takes. One that is left over when the block ends fails with `invalid_query` and a hint to
   put it in `by(…)`. A name with a value that is neither an aggregate nor an expression
   (`"n" to 5`) fails where it is written. `by("week" to bucket(createdAt, 1.weeks))` is written
   as before and builds the same query.
4. **`./gradlew check` refuses a direction mark or a line separator that stands as itself** in
   a source or a document (`checkDirectionMarks`, in `build-logic`). The nine were replaced by
   escapes.
5. **Nothing is marked experimental while the versions are `0.x`.** A `0.x` version promises
   nothing as it is, and the marker would warn in a newcomer's project at the calls the guide
   shows. What is experimental is decided in the pass over the whole public API before `1.0.0`.

Decided while building:

6. **A carriage return in a comment is refused,** unless the line feed that ends the comment
   follows it directly, or it is the last character of the text. In both places nothing follows
   that it could hide, and a text with the line ends of Windows, whole or cut into lines, still
   reads. Outside a comment it stays space.
7. **A near name is looked for among the first hundred names given,** in the order they were
   given. An application that hands over more gets the general hint for a misspelled one.
8. **The diagnostics of a text come back by where each starts,** and two that start at the same
   place in the order they were found. Those of a query built in Kotlin come back by stage, and
   inside a stage by column or key. The hundred that come back are the first hundred found.
9. **An aggregate is one level above its deepest argument, in the model too.** The reader and
   the checks counted it so already; the model took an argument 128 levels deep, which made a
   query that could not be read back. Making such an aggregate now fails with `limit_exceeded`.
10. **A column and the name of a field print through the printer.** `Named` and `PathStep.Name`
    stay data classes; only what `toString` gives changed, so that a name from a query text is
    printed with its line breaks and direction marks as escapes, like every other part.

## Consequences

- **The language is narrower by one thing.** A text with a direction mark, a line separator or
  a control character above ASCII pasted into a literal read in 0.1.5 and is refused now, with
  the escape in the hint. Nothing can no longer be said: the escape exists, and a value that
  comes as a parameter is not touched. The conformance fixture that pinned the old behaviour is
  a case of `errors.json` now.
- **The public API changed.** `SummarizeScope.by` takes `Named` where it took Kotlin's pairs,
  and the scope has two more `to`. No example changed. A pair that was made outside the block
  and handed to `by(…)` no longer compiles; inside the block the same words make a `Named`.
  `Aggregate(…)` can fail with `limit_exceeded`. `toString` of `Named` and of `PathStep.Name`
  gives DamQL text.
- **No security control is weaker,** and no documented example is longer.
- **The gate's "a limit with a default for every input" is met for parameters by the work that
  is bounded, and later by the server's limit on a request,** not by a number in `QueryLimits`.
  The threat model says what does not exist.
- **More than a hundred parameters lose the suggestion** of a near name for one that is
  misspelled and stands behind the hundredth.
- **One more task runs in `check`,** over every file of the repository that is text.
- **Rule 13 of `AGENTS.md` still says "on anything unsettled"** and does not say how it is read
  while the versions are `0.x`. Whether it should is the owner's to decide.

## Alternatives considered

- **A limit `QueryLimits.parameters`** with a code of its own. One more number to know, and a
  trap: a query built in Kotlin travels with every literal lifted into a parameter, so the
  checks would have had to count literals as parameters, or refuse where it is read a query that
  was valid where it was built. That is the fault ADR 0011 removed for parentheses.
- **Refusing only the direction marks and the line separators in a literal,** and not U+007F to
  U+009F. Two lists of characters where the language now has one.
- **Leaving direction marks in literals,** and saying that whoever shows a query shows its
  canonical text. The gap would stay for every text that is shown as it was written.
- **Taking `"week" to bucket(…)` in the block as the group.** The block would then say an
  aggregate and a group in the same words, and the `by` of the text would have no counterpart.
- **Saying it in the guide only.** The trap would stay on the newcomer's path.
- **Replacing the nine characters without a check.** The next piece of work could bring one
  back unseen: a tool between an author and a file can decode an escape on its way.
- **Marking the open parts experimental now.** Warnings in a newcomer's first program, for a
  promise that no `0.x` version makes.
