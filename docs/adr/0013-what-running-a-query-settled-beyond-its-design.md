# 0013. What running a query settled beyond its design

- **Status:** Accepted (owner, 2026-12-10, for points 1 to 4; the rest for the owner to read)
- **Date:** 2026-12-10
- **Version:** 0.1.7

## Context

The design of the query language said what a query means in ten rules and listed the functions
by name. Building what runs a query needed more than that, and four questions came up before a
line of it was written. They were put to the owner, who then read the specification of this
version (`docs/spec/damql.md` §6.1, §6.2 and §8) before the code.

Two briefs of the plan overlapped: the one of this version said it builds every function that
needs no time zone, and the one of the next listed `time(x)`, the arithmetic of times, durations
in arithmetic and the matcher of `like` as its own. The plan gave one number for the limits on
running a query, 10 000 rows returned "on the server". And nothing said in what order a
collection gives its rows, while the specification promised that a sort keeps equal rows "in the
order they came in".

## Decision

Decided by the owner:

1. **A query that does not sort gives its rows in the order of arrival:** by `_ingestedAt`, the
   earliest first, and records with the same `_ingestedAt` by `_id`. Every stage but `sort`
   keeps the order. It is rule 11 of the specification's §8.
2. **This version runs what needs no time zone.** `time(x)`, `Time - Time`, `Time ± Int`, a
   duration with a fixed unit as a number, and `like` are here. A duration in months or years
   anywhere but as the unit of `bucket` and `shift` is refused when a query is checked
   (`misplaced_duration`). `summarize`, `bucket`, `shift`, the parts of a date, a time without a
   zone and the time zone of a query wait for the next version; a lake refuses them with one
   code, `not_supported_yet`.
3. **One set of limits on running a query for every lake,** in `QueryLimits`: 10 000 000 rows
   read, 10 000 rows given, 64 MiB held, 30 seconds. A query that goes beyond one fails and gives
   nothing. A query has no `limit` unless it says one.
4. **`coalesce` and `integerDivide` are not in the language.** Nothing needs them in a first
   version: `if(a != null, a, b)` and `floor(a / b)` do the same. They were in the signatures and
   the builders of 0.1.5 and are taken out.

Settled while building, in the specification the owner read:

5. **Nothing fails because of what a record holds.** A value of the wrong kind gives null, or
   false where the answer is true or false; a missing argument counts as null.
6. **`extend` works its columns out from left to right,** each seeing the ones before it;
   `project` and `distinct` work each out from the row as it came in. A column of `extend` or
   `project` whose expression is missing is left out of the row.
7. **A character is a Unicode code point** for `len`, `substr` and the `?` of a pattern, as in
   the order of texts. `substr` counts from 0. `concat` joins texts only.
8. **`floor`, `ceil` and `round(n)` give an `Int`;** `round(n, digits)` a `Float`, worked out in
   floating point. A half goes away from zero.
9. **A comparison that is false for the kinds of its sides alone is counted,** for `==` and the
   four that order, and warned of when it was true for no row (`kind_mismatch`).
10. **`deleteWhere` takes parameters and text,** finds its records within the limits before it
    deletes one, and refuses a condition that is true without looking at a record
    (`always_true`).
11. **`explain` runs the query** and is held to its limits, apart from the one on rows given.
12. **`describe` gives fields with their kinds and counts,** and no smallest or largest value:
    those come with the statistics of the files. It lists at most 1000 fields, stops at the
    limits and says that it did.
13. **The statistics of a result are `statistics`,** not `stats`: the naming rule.

Found while building, and not in the specification the owner read:

14. **A text that `concat` makes is held to the limit on memory.** Stage after stage could
    double a text sixty-four times inside one row, which no limit on rows saw. A fuzz target was
    being written when this was noticed; a test now holds it.
15. **A pattern of `like` is at most 256 characters,** fixed, with no setting. The time `like`
    takes grows with its pattern, and a pattern can come from a parameter or a field.
16. **A side of an `and` or an `or` that is the same for every row decides the whole,** or
    leaves it to the other side. This is what lets `deleteWhere` see that `x or true` is always
    true.

## Consequences

- The scan of a storage engine has an order by arrival, forwards and from the last arrival back,
  and from the last arrival back it keeps records of one `ingestedAt` in the order of their
  ids: otherwise reading backwards and a stable sort would give different rows. The engine on
  files has to give the same. It is one more reason to sort the files by `(ingestedAt, id)`;
  that decision stays with the phases that build them.
- The query that stops reading early is `sort _ingestedAt desc | limit n`. `sort _createdAt desc
  | limit n`, which the design named, reads every record and keeps the top `n`.
- Records that reach a lake in the same millisecond come in the order of their ids. The ids a
  lake makes have random bits behind their time, so records added one after the other within a
  millisecond do not come back in the order they were added. Making those ids rise within a
  millisecond would fix it and would take twelve of their random bits; that is a change to a
  control, and the owner's to decide.
- A lake that was filled from an export has its own times of arrival, so there the order of
  arrival is the order in which the export was read.
- The public API of 0.1.6 changes: `coalesce` and `integerDivide` are gone from the builders,
  `QueryLimits` has four more limits, `LakeInfo` reports them, the two interfaces of a lake have
  the calls that run a query, and `LakePileException` carries diagnostics.
- A query with `1mo` or `1y` in arithmetic, which 0.1.6 read without a word, is refused.
- What a lake does to answer sooner can keep a query within a limit that it would meet
  otherwise, because fewer rows are worked on. It changes no row.

## Alternatives considered

- **Rows by the time of creation, then the id.** The same in every copy of a lake. It would
  bind what the files are sorted by, and a write may give `createdAt`, so old data that arrives
  late would land in the middle.
- **No promised order without `sort`.** It leaves the engines free and is what most query
  languages do. Then a `limit` alone gives any rows, a sort has nothing to keep equal rows in,
  and the same query can differ between two kinds of lake.
- **A default `limit` on every query.** Asked by the owner on 2026-12-09, and answered then: a
  result that is cut off without a word is a wrong answer, so the limit fails loudly.
- **A setting for the length of a pattern.** One more thing to set, for a number nobody has a
  reason to change.
- **`concat` that turns a number into a text.** A fractional number is written differently by
  different runtimes (ADR 0005), and nothing in a lake is turned into something else silently.
