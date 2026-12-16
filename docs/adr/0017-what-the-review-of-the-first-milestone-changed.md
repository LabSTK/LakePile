# 0017. What the review of the first milestone changed

- **Status:** Accepted (owner, 2026-12-16, for points 1 to 5; the rest for the owner to read)
- **Date:** 2026-12-16
- **Version:** 0.1.11

## Context

Version 0.1.10 was reviewed as a whole, as the state of the first milestone. The review found
fourteen things and put five questions to the owner. This record holds the answers, and what was
settled while they and the other fixes were built. One finding is not in it: typed records are not
built yet, and are the next phase.

What the review found behind the questions and the larger fixes:

1. A block of Kotlin gives its last line. In `deleteWhere { }` two conditions on two lines deleted
   by the second alone, and `field("kind") ne "draft" ne "sent"` was true for every record.
2. `deleteWhere("owner == owner", "owner" to "ann")`, with the colon forgotten, deleted every
   record. The lake was handed a value it never used, and said nothing
   ([0016](0016-what-the-review-of-aggregation-and-time-changed.md) and the specification had it
   as no fault).
3. `sort wek desc` behind a `summarize` whose column is `week` sorted nothing, and
   `sum("minutes")` added up a word. A lake can know both before it runs.
4. Short queries within every default limit filled a heap of 1 GB, one of them over an empty
   collection. The limit on memory saw what a step held, and not what was made for a row, what the
   plan worked out, copies, or the places of sort keys. It was the third review in a row that found
   holes in these limits.
5. Two callers that each read a record and then write it lose one of the two changes.
6. A failure ended an app written in Swift, whatever the Swift code caught: no call was marked.

## Decision

Decided by the owner:

1. **Typed records come before a demo app,** as a phase of their own after this version.
2. **A mistake the lake can be certain of is refused before the query runs:** "if the lake knows, it
   should clearly tell the user that it's wrong". Two codes are new: `unknown_column` for a name
   that the stages before cannot give, and `text_for_a_field` for a text literal that stands alone
   as the argument of an aggregate or of `exists`. A field that no record has stays allowed: there
   the lake can only guess.
3. **`update(id) { data -> … }`** reads and writes a record as one step. The function is given the
   content and gives the whole new content.
4. **Every public call that can fail is marked `@Throws`,** so that a failure reaches Swift as an
   error. One that suspends names `CancellationException` too.
5. **`deleteWhere` refuses a parameter that its condition does not use** (`unused_parameter`):
   "That's obviously a bug". A query does not: it destroys nothing, and one set of parameters can
   serve several queries.

Settled while building:

6. **A block that leaves out a condition is refused,** in `where { }` and in `deleteWhere { }`, by one
   function. The scope of the block remembers each comparison, `and`, `or`, `not`, `exists` and
   `has` that is built in it. One that went into no other and is no part of the result fails with
   `invalid_query`. `summarize { }` does the same for an aggregate that went into no column. A
   comparison whose left side is a comparison is refused where it is written.

   The same holds for a condition outside `where { }` (owner, 2026-12-16): `find { field("kind") eq
   "draft" }` gave every record. One that was built in the block of a query, or in the block of any
   of its stages, and is part of no stage fails with `invalid_query`.
7. **One rule for what a query counts: nothing is made, copied or measured before it is counted.**
   What is held and what is made count together against `memoryBytes`. This changes two points of
   [0014](0014-what-the-review-of-running-a-query-changed.md), both to the stricter side:
   - Its point 7 said that a sort key that is a field counts nothing. Each key now counts 16 bytes
     with each row, for the place it is kept in. Its value still counts only when it was worked out
     for the row.
   - Its point 9 said that `upper` and `lower` are not held to the limit. What they make counts now,
     as does what `trim`, `substr` and `concat` make.

   What is made for a row counts until the next row begins, or until a step takes the row and counts
   it as held. What the plan makes counts until the run ends. A `distinct`, a `summarize` and a
   `countDistinct` copy a list or an object only when a whole number in it is written as a
   fraction, and count the copy.
8. **A row is measured column by column,** each counted as work, and no further than the limit on
   memory. The items of a list that a hint on `_id` is made from count as work.
9. **After a `project`, a `distinct` or a `summarize` the five names of a record are unknown columns
   too,** unless a column has the name: nothing of the record is left in such a row.
10. **`apply` copies its list once and checks and stores the copy.**
11. **An offset without its colon is a syntax fault:** a time of day, a sign, and two or four digits
    with no unit. With spaces around the sign it is a number that is added, as before.
12. **In `pileObject { }` a name that can be null does not compile.** A second `to` takes such a line
    from Kotlin's own, which made a pair that nobody took.
13. **Deletions are no part of the rows that are kept in the order of arrival,** and a lake in memory
    lets go of its records when it is closed.
14. **The builders of a query are not marked `@Throws`.** Their calls stand inside a block, and a block
    written in Swift cannot hand an error on. A test reads the dumps of the public API and fails for
    a call that is neither marked nor on its list of calls that need no mark. The `copy` that the
    compiler writes for a data class cannot be marked at all.
15. **What checks itself from now on:** that the documents name the version of the build, that no
    iOS library holds the path of the machine it was built on, and that no snippet of the guide
    calls a helper of its test.

## Consequences

- **No control is weaker.** Some queries that ran now fail:
  - one that makes more than `memoryBytes` for a row, or before its first row;
  - one that sorts very many rows by very many keys;
  - one that reads a column that is not there, or has a text for a field.
- **Right code of one kind is refused too:** a condition that is built in front of an `if` and used
  in one of its branches only, be it in a condition or around a whole `where { }`. It fails only when the other branch runs. The hint says to build it
  inside its branch. Refusing a right block is loud and easily mended; taking a wrong one deletes
  records.
- **A field or a function alone on a line is not found.** `field("done")` in front of another line is
  a condition to the author and an expression like any other to the block.
- **A caller in Java has to catch `LakePileException`,** which is no `RuntimeException`.
- `PileCollection` has one more call to implement. On a server a block cannot be sent: a client
  will read, run it, and write on the condition that the record still has the version it read.
- The message of a record that is too large for any lake no longer gives its size, only that it is
  beyond the largest there can be.

## Alternatives considered

- **Closing each hole in the limits where it was found.** It was done twice, and each review found
  the next ones.
- **A warning for a column that is not there.** The answer would still be wrong, and `find` and
  `deleteWhere` have no place for a warning.
- **An expected version on `put` and `patch`** in place of `update`. Every app would write its own
  loop that reads again and tries again. A server needs it under `update`, and gets it then.
- **Remembering every expression that a block builds,** and not conditions alone. It would refuse a
  field put in a `val` and used in one branch, which is ordinary code.
- **Marking the builders too.** Each line of a block in Swift would need a `try!`, and end the app as
  before.
