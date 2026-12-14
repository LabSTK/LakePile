# 0015. What aggregation and time settled beyond their design

- **Status:** Accepted (owner, 2026-12-14, for points 1 to 4; the rest for the owner to read)
- **Date:** 2026-12-14
- **Version:** 0.1.9

## Context

The design gave `summarize`, the aggregates and the functions of the calendar by name, and a
rule or two for each. Before a line of this version was written, the brief was checked against
the repository, and four things were put to the owner:

- Nothing said what a time without a zone is on the day the clocks change: in `Europe/Warsaw`
  02:30 does not exist on 2026-03-29 and happens twice on 2026-10-25.
- Nothing said where the windows of `bucket(t, 15m)`, `bucket(t, 2w)` or `bucket(t, 3mo)` start.
- `shift` could move a time forward only: a duration cannot be negative in the model, and a
  minus in front of `1mo` is arithmetic on a duration in months, which is refused.
- The design said that `sum` stays an `Int` "while no overflow occurs", and that two halves of
  the rows, summed apart and merged, give what the whole gives. The two cannot both hold: the
  values 9223372036854775807, 1 and -1 overflow when they are added in that order, and do not
  when the last two are added first.

## Decision

Decided by the owner:

1. **A local time that the clock skipped moves forward by the length of the gap, and one that
   happens twice is the earlier one.** `@2026-03-29T02:30:00` in `Europe/Warsaw` is 03:30
   there. No query fails because of a date. The same holds for the start of a day that has no
   midnight: it is the first moment of that day. The zone of a query stays UTC unless the query
   sets one, and in UTC neither happens.
2. **`bucket` takes several of a unit for seconds, minutes and hours only.** `bucket(t, 15m)`
   and `bucket(t, 6h)` cut time into windows of that length, laid end to end from
   1970-01-01T00:00:00Z: the same windows whenever and wherever the query runs. A day, a week, a
   month and a year take the amount 1 only, and start where the calendar of the query's time
   zone says. Anything else is refused when the query is checked (`invalid_unit`).
3. **`shift` is not in the language.** Moving a date by months or years is for the application
   that knows what the date means. "The last seven days" needs no `shift`: `now() - 7d` is
   arithmetic, and ran before. `shift` was in the signatures and the builders of 0.1.5 and is
   taken out; a query that uses it is told what to write. So months and years are units of
   `bucket` and of nothing else.
4. **A sum of whole numbers is exact, and never approximate without a word.** The whole numbers
   of a group are added in 128 bits, so the total is the same whatever order the rows come in.
   It is an `Int` when it fits 64 bits. When it does not, the sum of that group is null and the
   result carries a warning (`sum_too_large`). With a fractional number among its values a sum
   is a `Float`, and the specification says that it is approximate in its last digits. There is
   no decimal type: Kotlin has one on the JVM only, a server that summed otherwise than a device
   would end the one behaviour of a local and a remote lake, and a `Float` in a record is a
   binary fraction before any sum is made.

Settled while building, in the specification:

5. **The parts of a date are numbers of the calendar as people write them:** `month` is 1 to 12,
   `day` 1 to 31, `hour` 0 to 23, and `weekday` 1 for Monday to 7 for Sunday, as the week of
   `bucket` starts on Monday.
6. **Every aggregate skips null and missing,** `first` and `last` included: they give the first
   and the last value that is there. `argMax` and `argMin` skip the rows whose first argument is
   null or missing, and of several rows that are equal in it they take the first.
7. **`avg` does not overflow where `sum` does:** it divides the exact total by the count, and
   its answer is a `Float` in any case.
8. **The rows of a `summarize` come in the order in which their groups were first met,** as
   those of a `distinct` do, and have the group columns first and then the aggregates.
9. **A time zone is `UTC` or a name that the zone database of the device lists,** written
   exactly as it is listed. An offset (`+02:00`) is no time zone of a query. A name that is not
   known is `unknown_time_zone`, with the nearest name that is. A lake checks it when it runs
   the query: reading a text does not, because the reader is in the module that every client
   shares and the zone database is not.
10. **The unit of `bucket` is written as a duration,** as the design said; a number, a field or
    a parameter there is `invalid_unit`, and so is a unit of 0.
11. **A group and a value that `countDistinct` remembers count for 64 bytes besides their data
    against the limit on memory,** and an aggregate of a group for 32. `distinct` counts the 64
    for each row it remembers too. Before, a `distinct` over small values counted a byte or two
    for something that takes a hundred times as much to hold.

## Consequences

- The public API of 0.1.8 changes: `shift` is gone from the builders, and `ExplainStep.Kind` has
  `Summarize`.
- The second query the showcase was designed around gives the time of the last service, and the
  showcase works out when the next one is due.
- A query that 0.1.8 read without a diagnostic can be refused now: one with `shift`, one whose
  `bucket` has a unit that is no duration, and one with `bucket(t, 2w)`.
- The rules of a time zone come from the device a lake runs on. Two devices with zone databases
  of different ages can disagree about a date that lies after the older one was made, and about
  which names exist. The fixtures use dates of 2026 in `Europe/Warsaw` and `America/New_York`,
  whose rules are settled.
- A `distinct` holds fewer rows within the same limit on memory than it did.
- kotlinx-datetime is a dependency of `lakepile`, used in `engine` only and in no public
  declaration. It has no 1.0 yet; what the engine uses of it is in one file.
- A caller that never looks at the warnings of a result can take a null sum for "no data". The
  alternative was a query that fails for what one record holds.

## Alternatives considered

- **Refusing a local time that does not exist.** A query that works every other day of the year
  would fail for a value, and a date alone can be such a value: `America/Sao_Paulo` had no
  midnight on 2018-11-04.
- **Windows of `bucket` counted from the moment the query runs.** Asked by the owner. Every run
  would then cut time differently, so two runs could not be compared, a chart would regroup on
  every refresh, and a result kept by the cache would match no later run. Periods back from now
  are arithmetic: `floor((now() - _createdAt) / 15m)`.
- **Several days, weeks, months or years in a bucket.** Each needs a rule of its own for where
  it starts counting. Nothing needs them yet; they are in the backlog.
- **`shift` forward only, or with a minus in its unit.** The first leaves "one month ago"
  unwritten, the second changes the model, the grammar and the printer. The owner took the
  function out instead.
- **A sum that becomes a `Float` when it overflows,** as the design said. The answer would
  depend on the order of the rows, and a total would lose its last digits without a word.
- **A query that fails when a sum is too large.** One record with a huge number would then end
  every `summarize` over its collection, and the specification says that nothing fails because
  of what a record holds.
- **`BigDecimal` on the server only.** Asked by the owner. The same query would give one total
  on a device and another on the server, and the cache of a remote lake serves the server's
  answers on the device.
