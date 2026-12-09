# 0011. What the query language settled beyond its design

- **Status:** Accepted
- **Date:** 2026-12-09
- **Version:** 0.1.5

## Context

The design of DamQL gave the model, a short grammar and the rules of meaning. Writing the
specification, the reader and the printer showed places where it said too little to be built,
and a few where what it said could not hold. The owner decided the first five below on
2026-12-09 and read the specification before the code was written; the rest was decided while
building, by the rule that a query written in one way must be writable in the other, and
readable back.

1. The design let a literal be any value. The text has no way to write an object, and it
   listed `[1, 2]` as a literal while its grammar allowed any expression in the brackets.
2. Nothing said what a column is called that is given no name, as in
   `summarize count(), sum(durationMinutes) by activity`.
3. The design gave limits for the length of a text and the depth of nesting, none for the
   number of stages, and no hard maxima.
4. The design said that a date without a zone is midnight in the query's time zone, and that
   the reader must not resolve it. The model had no part that could hold such a date.
5. The design listed `QueryResult` among the types of this version. Nothing gives a result
   before a query runs.
6. The model was plain data. Some of what it could hold cannot be written as text: an operator
   with one argument too many, a parameter called `my name`. The printer would have had to fail
   on it, and a query built in Kotlin travels to a server as the text the printer writes.
7. The design counted a pair of parentheses in a text as a level of nesting. A query built in
   Kotlin has no parentheses, and its canonical text has one pair for every operand that needs
   one. So a query that passed the check of its depth where it was built could be refused, for
   its depth, where its text was read.
8. `from` took an identifier, and a collection may be called `events-2026`.
9. `distinct` took bare expressions, and every other stage that makes columns lets a column be
   named.
10. Nothing said whether `COUNT()` is `count()`.

## Decision

1. **A literal is a scalar or a list of scalars and lists.** An object reaches a query as a
   parameter, and so does a list that is made when the query runs: `type in :types`.
2. **A column without a name is named after its expression:** a field by the last name of its
   path, a function by its name and the fields among its arguments (`sum_durationMinutes`).
   An expression of operators has no such name and needs one written. A name can always be
   written in front: `total = …`.
3. **The limits of a query** are 64 KiB of text (at most 1 MiB), 64 levels (at most 128) and
   64 stages (at most 256), in a type of their own, `QueryLimits`, apart from the limits on
   what is written to a lake.
4. **A date and a time of day without a zone is a part of the model of its own,**
   `Expr.LocalTime`. It becomes a point in time when the query runs, in the query's time zone.
   `@2026-11-22T10:00:00` is such a time as well, by the same rule as the date alone.
5. **`QueryResult` is left to the version that runs a query.**
6. **A model refuses what could not be written as text,** when it is made
   (`docs/spec/damql.md` §2), as a value refuses what could not be stored (ADR 0003). Every
   query that exists can then be printed, and the printer never fails. The lists of a model
   are copies that cannot be changed, and no expression is deeper than 128 levels, so that no
   walk over a query can exhaust the stack.
7. **The depth of an expression is the depth of the model. Parentheses are no levels.** What
   keeps a text from making the reader go deep is a bound of its own: at most twice the depth
   limit of parentheses, lists, calls and prefix operators open inside one another. The
   canonical text of a query within the limit never reaches it, so a query that is valid where
   it is built is valid where it is read.
8. **A name that is no identifier is written in backticks,** also after `from`. An identifier
   is ASCII: the reader never asks the runtime what a letter is.
9. **`distinct` takes columns with or without a name,** as `project` does.
10. **What the language defines is read in any letter case and kept in one:** the words, the
    option of `set`, the names of the functions. What an author defines is taken as written. A
    model cannot hold `COUNT` for `count`. The units of a duration are lower case only.

Smaller points, each in the specification: a query without a source starts with its first
stage and no `|`; comparisons do not chain; a word operator is not written as a call; a sort
key is always printed with its direction; a comment cannot hold a control character or a mark
that turns the direction of text around; a diagnostic counts positions in units of UTF-16 and
never repeats a value; at most 100 diagnostics come back; printing a query or a part of one
shows no value.

## Consequences

- The public types of the model have constructors that can fail with `invalid_query`, and with
  `limit_exceeded` for depth. The builders in Kotlin never build what the constructors refuse,
  apart from an object given as a value, which fails with a hint to pass a parameter.
- The builders refuse one thing the model allows: a comparison whose left side is the result
  of `and` or `or`. It is what `field("a") eq 1 and field("b") gt 2` builds when the
  parentheses are forgotten, because Kotlin's infix functions bind alike, and with `ne` it
  would be a condition that is true for every row.
- `06-damql` of the design is corrected: its model, its grammar and its limits.
- An application that wants a column of a `summarize` under a name it chooses writes the name.
  A name that the rule makes can change when the expression does.
- A text with many needless parentheses is read; one with more than twice the depth limit of
  them is not.
- The rules of meaning are in the specification before anything implements them. Two of them
  are additions: a condition that is not `true` counts as false, and a sort is stable.

## Alternatives considered

- **Object literals and lists of expressions in the text.** More language, and the colon of
  `{"a": …}` is the mark of a parameter.
- **Every column must be named.** The shortest queries get longer, and `count()` reads well as
  `count`.
- **A printer that fails on what it cannot write,** with plain data as the model. Then
  `toDamql` and `toString` can throw, and a fault shows where a query is sent and not where it
  is made.
- **Counting the parentheses the printer writes as levels of the model.** The depth of a query
  would then depend on how its operators bind, which nobody could work out by looking.
- **Function names in exact letter case only.** Simpler in the model. `Count()` would be an
  unknown function with a suggestion, which reads as pedantry for a word the language itself
  defines.
