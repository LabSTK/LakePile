# 0014. What the review of running a query changed

- **Status:** Accepted
- **Date:** 2026-12-13
- **Version:** 0.1.8

## Context

Version 0.1.7 runs queries
([0013](0013-what-running-a-query-settled-beyond-its-design.md)). A fresh review of it on
2026-12-10 found eleven things. Five of them were questions of design. The owner decided three
on the same day and one on 2026-12-13, and one had been decided before the review asked. This
record holds those decisions, and what was settled while the fixes were built.

What the review found behind the questions:

1. A lake looked at its clock when it had read the 256th row of a collection, the 512th, and so
   on, and nowhere else. A query that was dear in another way was not held to its time, and
   could not be cancelled: 6000 columns of one `extend` over 200 small records took 41 seconds
   with a limit of one; a `like` on fifty long texts was never timed, because fewer than 256
   rows were read; a `like` of two parameters was worked out before the first row was read.
2. `deleteWhere` finds the ids of its records and then deletes those ids. A record that another
   caller writes again between the two is deleted with its new content, although the condition
   may no longer be true for it. The specification did not say what happens to it.
3. `if(c, a, b)` gave missing when the value it chose was missing. The specification says that
   a missing argument counts as null, and that only `exists` and `typeOf` tell the two apart.
4. A field of the content that is called `_data` was written out in the row of a record. So
   `_data` was one field of the content in the result, and the whole content in the query that
   gave it.
5. A lake could be opened to take content nested 128 levels deep, which is as deep as any value
   can be. A row that holds such a content as a column is one level deeper, so
   `project d = _data` failed for what a record held.

The review also found, with one sensible fix each: that the keys a `sort` works out for its
rows were counted nowhere, so that a query within the default limits exhausted a heap of 1 GiB;
that an `extend` copied its row once for each column; and that `concat` compared a number of
characters with a limit in bytes.

## Decision

Decided by the owner:

1. **The limit on time is kept by counting work** (2026-12-10: "A, against slow queries"). The
   limit has to hold against a query that is written to be slow, and not only against one that
   is slow by accident. Everything a run does adds to one count, and after every 65 536 units
   the lake looks at its clock and at whether its caller gave up, wherever the run is.

   | What | Counts |
   |---|---|
   | A row read from the collection | 256. Reading is the dearest thing a run does, and a run that only reads still looks at every 256th row |
   | A row that comes into a stage | the number of parts of the stage's expressions: every literal, parameter, field, operator and function; at least 1 |
   | An operator or a function that reads a text: `lower`, `upper`, `trim`, `len`, `substr`, `concat`, `=~`, `contains`, `startsWith`, `endsWith`, `like`, their forms with `CaseSensitive`, `toInt`, `toFloat`, `time` | the lengths of the texts it is given, before it starts |
   | `like` | on top of that, the steps of its matcher, counted from inside its loop in pieces of 4096 |
   | `in` and `has` | 1 for each item of the list they look at |
   | A comparison of two values: `==`, `!=`, the four that order, an item of `in` and `has`, a comparison of a `sort` | for two texts the length of the shorter. After a comparison of two lists or two objects the lake looks at its clock at once: what that cost is not known without doing it |
   | A `sort` | 1 for each comparison of two rows, and what comparing their keys counts |
   | A `distinct` | for each row, the length of each text among its values; after a list or an object the lake looks at once |
   | An `extend` | 1 for each column the row had from an earlier `extend`, and 1 for each column it sets |
   | A field that `describe` counts | 1 |

   What is the same for every row is worked out while the plan of a query is made, and counted
   in the same way: the count exists before the plan.
2. **A record that `deleteWhere` found is deleted, whatever became of it since** (2026-12-10:
   "Once marked for deletion it should be deleted, even if something is trying to modify it
   afterwards"). The behaviour of 0.1.7 stays, and the specification and the KDoc say so. The
   mark is the id. So a record that was written again in between is deleted with its new
   content, and one that was deleted and written again under the same id is deleted too, which
   the owner confirmed on 2026-12-13. One that was deleted in between and not written again is
   not counted.
3. **`if` gives null when the value it chooses is missing** (2026-12-13). The code follows the
   rule of the specification, as every other function does. `project x = if(c, a, b)` gives
   every row a column `x`.
4. **A field of the content that has one of the five names of a record is no column of the
   record's row.** [0010](0010-the-whole-content-of-a-record-is-_data.md) had decided that five
   names belong to a record; 0.1.7 left out four. `_data._data` reaches the field.
5. **A lake takes content nested up to 127 levels** (2026-12-10). The hard maximum of
   `PileLimits.nestingDepth` is one below what a value can have, so the rule that no query
   fails for what a record holds has no exception. The default of 64 stays.
6. **A result carries at most a hundred warnings** (2026-12-13). The review had seen in passing
   that a query with thousands of comparisons that are never true gives as many warnings. The
   checks of a query stop at a hundred diagnostics, and so does a result. The statistics keep
   an entry for every comparison.

Decided while building:

7. **What a key of a sort counts for.** A key that is a field of its row holds what the row
   holds, and counts nothing. A key that is the same for every row is one value, and counts
   nothing. Every other key counts as the bytes of its JSON for as long as the step holds its
   row, in a `sort` and in a `sort` with a `limit` behind it.
8. **`concat` measures bytes without reading every text twice.** A text of at most a third as
   many characters as the limit has bytes is within it, and one of more characters than the
   limit is beyond it. Only in between are the bytes counted.
9. **`upper` and `lower` are not held to the limit on memory.** They can make a text longer for
   a few letters, at most three times, and not again on their own result. The specification no
   longer says that `concat` is the one function that makes a text longer.
10. **A column that an `extend` names like a name of a record is a column like any other.**
    `extend _data = 1` is not refused, and the row has that column. Only a field of the content
    is left out.
11. **A part of a query that is the same for every row can be worked out more than once,** by
    the plan, by the hints for storage and by the check of `deleteWhere`. Each time counts as
    work.

## Consequences

- A query that is slow inside a few rows, or before its first row, ends with `limit_exceeded`
  a moment after its time is up, and a call that is cancelled ends there too. What is left is
  one operation on one text other than `like`: a query can overrun by one pass over the longest
  text it holds. The threat model says so.
- A sort by a key that is worked out can fail with `limit_exceeded` where it gave rows in
  0.1.7. A sort by a field costs what it cost.
- A write that happens during a `deleteWhere` can be lost without a word. The threat model
  names it, and the guide says that a record is deleted by its id.
- `PileLimits(nestingDepth = 128)`, which 0.1.7 took, fails with `invalid_argument`.
  `PileLimits.MAX_NESTING_DEPTH` is new in the public API.
- A query that used `if` to leave a column out of some rows gets the column with null.
- The row of a record whose content has a field `_data` no longer has that column. `find`
  gives the record as it is.
- Counting adds one addition to most operations of a run. No test measures what that costs.

## Alternatives considered

- **Look at the clock at every row and every stage.** Much less to build, and enough for a
  query that is slow by accident. One row can still take minutes: one `like` on a record of
  1 MiB takes about 0.14 seconds, and a query text of 64 KiB holds some thousands of them. A
  server relies on this limit against a caller who means harm, and such a caller writes that
  query.
- **Delete a record only when it is still the version that was found,** or check the condition
  again under the lock of the writer. The review recommended the first. The owner decided that
  a record that is marked for deletion is deleted.
- **Let the specification follow the code for `if`.** A third exception to a rule that has two,
  and an `extend` that can take a column away.
- **A message of its own for a row that is nested too deep.** The query would still fail for
  what a record holds.
- **Count the warnings against the limit on memory.** A query would then fail for its warnings,
  which are no part of its answer.
