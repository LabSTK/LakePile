# 0016. What the review of aggregation and time changed

- **Status:** Accepted (owner, 2026-12-15, for points 1 to 3; the rest for the owner to read)
- **Date:** 2026-12-15
- **Version:** 0.1.10

## Context

Version 0.1.9 runs `summarize` and works with the calendar
([0015](0015-what-aggregation-and-time-settled-beyond-their-design.md)). A fresh review of it on
2026-12-14 found five things. Two of them were questions of design, both about the time zone:

1. The condition of a `deleteWhere` has no `set` line, so it could name no time zone. A time
   without a zone in it was read in UTC, and nothing said so. An application in Warsaw that
   deletes with `_createdAt < @2026-01-01` also deleted what was made in the first hour of the
   new year there.
2. An application usually has the zone of its user as a value, and no call took one next to a
   text. The guide told it to write the `set` line itself. Whoever chooses such a value then
   writes a part of the query: `UTC" from secrets //` reads another collection.

The other three had one sensible fix each. An aggregate that takes a value to hold reads it once
to count it against the limit on memory, and that reading was not counted as work: sixty times
`last(:p)` with a text of a million characters returned after 23 seconds under a limit of one.
Twelve of the review's planted faults, all in what a `summarize` counts, were caught by no test.
And `EST` was answered with "Did you mean 'EET'?", which is a zone seven hours away.

## Decision

Decided by the owner:

1. **`deleteWhere` takes a time zone, and reads in UTC without one:** "No timezone specified ->
   UTC, timezone specified -> apply this timezone, so the delete query should also have a way to
   specify it?" The review had recommended to refuse a time without a zone there.
2. **The time zone can be handed over as a value wherever a text is taken:** "I want full
   functionality in all languages". So `query`, `explain`, `find` and `deleteWhere` take it, and
   the server takes the same member in its requests when it is built, the one that deletes by a
   condition included.
3. **In Kotlin it is an argument with a name,** `timeZone = zone`, and not a parameter that the
   `set` line of a text could use. It is the same shape as the member of a request, and the
   language, the model and the printer stay as they are.

Settled while building, in the specification:

4. **A text that sets one zone and is handed another is refused** (`conflicting_time_zone`), as
   the design says of a request to the server. The same zone in both places is no fault. `UTC`
   in the text counts as a zone that was set.
5. **Whether a condition is true for every record is decided in its time zone.**
6. **Measuring what is held is work,** a unit for a byte of its JSON, and the value that is let
   go of is not measured again. This holds for the value an aggregate takes. It also holds for
   the keys a `sort` works out and for the rows that a `sort` or the result takes to hold, which
   the review had not named: they had the same gap since 0.1.8.
7. **A text of four characters or fewer gets a near name only when it is a name but for the case
   of its letters.** For three or four capital letters the hint says that an abbreviation is no
   time zone, and how to name one.

## Consequences

- The calls of `LakePile` and `PileCollection` that take a text, and those of `deleteWhere`, have
  one more argument, with a default. Code that calls them stays as it is; a class that implements
  the two interfaces has to add it.
- A slip with a date in a `deleteWhere` is still possible when no zone is given. The
  specification, the KDoc and the guide say what is meant then.
- A query over large rows looks at its clock more often than it did, and ends closer to its time.
- The fixtures of `api/conformance` that name a zone are run with the zone as a value.

## Alternatives considered

- **Refusing a time without a zone in a `deleteWhere`.** It would have made `deleteWhere` differ
  from `find`, and left an application without a way to say "midnight where my user lives"
  other than working out the moment itself.
- **Only correcting the guide,** and leaving the argument to the server's version. An application
  whose queries are texts would have had to build in Kotlin those that need the user's zone.
- **A parameter in the `set` line** (`set timeZone = :zone`). No new argument, and a larger
  change: the language, the model, the printer, and a `set` line in front of a condition.
- **The zone handed over wins over the one in the text, or the other way round.** Either way one
  of two written zones would be ignored without a word.
