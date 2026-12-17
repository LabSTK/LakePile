# Changelog

Every version of LakePile is listed here, newest first.

The `0.x` versions are development versions. They are built and tried out locally and are not
published. They promise nothing: the public API, the file format and the HTTP protocol can change
between any two of them, and a lake written by one is not opened by another.

## 0.1.13 (2026-12-17)

The fixes that the review of typed records asked for. The decisions are in
`docs/adr/0019-what-the-review-of-typed-records-changed.md`.

### Fixed

- **A typed `update` stored something else than its function gave** when the class reads a list in
  another order than it is stored, as a property of type `HashSet` does: an item that was removed could
  stay, and another one go. The same held for keys of a map that the class reads in another form. What
  is stored is now read once more and compared. A change that a field would hide which the class reads
  and does not write is refused.
- **A subclass of a sealed class that is a value class around a map** no longer has the field `type` as an
  entry of its map.
- **A sealed interface that is not marked `@Serializable`** is named, and the hint says to mark it. It said
  to make it sealed.

### Changed

- A class that holds an open class or interface is refused where the collection is asked for, and not
  at the first write.
- A typed `update` leaves what lies inside an unchanged field as it is stored.
- Failures name the whole type that has no serializer (`List<Workout>`), call a map a map, and say of an
  object that holds itself what to look for. An entry of an enum that is given as a value gets a hint
  of its own.
- The guide shows how to find a fractional number, how to store classes in a batch, and which fields an
  `update` keeps and loses.

## 0.1.12 (2026-12-17)

Typed records: a class that is marked `@Serializable` is stored and read as it is. The rules are in
`docs/spec/typed-records.md`, the decisions in
`docs/adr/0018-what-typed-records-settled-beyond-their-design.md`, and how to use it in the new page of
the guide, "Store your own classes".

### Added

- **`lake.collection<Workout>("workouts")`** gives a `TypedCollection`, with `add`, `insert`, `put`,
  `get`, `update`, `delete` and `find`. A record comes as a `Typed<Workout>`: the value, the id and the
  three times. It needs `import dev.labstk.lakepile.serialization.collection`.
- **`update(id) { it.copy(…) }`** on it reads, changes and writes as one step, and keeps the fields
  that the class does not have. `put` replaces the whole record and removes them.
- **Sealed classes** in one collection, told apart by the field `type`.
- **`PileFormat`** does the same for a single value: the rows of a query as a class, or a write in a
  batch.
- The guide says what to do with stored records when a class changes.

### Worth knowing

- Every property is stored, also one that holds its default or null, so a query finds it.
- A record that does not fit the class makes `get` and `find` fail. The message names the record, the
  field and what is wrong with it, and never what it holds.

## 0.1.11 (2026-12-16)

The fixes that the review of the first milestone asked for. `deleteWhere` refuses the slips that
deleted more than was meant, the limits on a query hold for what it makes as well as for what it
holds, and a record can be read and changed as one step. The decisions behind this version are in
`docs/adr/0017-what-the-review-of-the-first-milestone-changed.md`.

### Added

- **`update(id) { data -> … }`** on a collection: the lake reads the record, runs the block and stores
  what it gives, and lets no other write in between. Callers that count up the same number at the
  same time lose none.
- **A failure reaches Swift as an error.** Every public call that can fail is marked `@Throws`. A
  caller in Java has to catch `LakePileException`.
- The guide says what a project needs: Java 11, `minSdk` 26, Kotlin 2.4 for iOS.

### Changed

- **`where { }` and `deleteWhere { }` refuse a condition that is left out.** A block gives its last
  line, so two conditions on two lines that are not joined with `and` deleted by the second alone.
  `summarize { }` refuses an aggregate that went into no column.
- **`query { }` and `find { }` refuse a condition outside `where { }`.** `find { field("kind") eq "draft" }`
  gave every record.
- **A comparison of a comparison is refused** in the builders, as it is in a text:
  `field("kind") ne "draft" ne "sent"` was true for every record.
- **`deleteWhere` refuses a parameter that its condition does not use** (`unused_parameter`). With a
  forgotten colon, `owner == owner`, it deleted every record.
- **A column that cannot be there is refused** (`unknown_column`): behind a `project`, a `distinct` or
  a `summarize` a lake knows every column. `sort wek` sorted nothing; now the hint says `week`.
- **A text in place of a field is refused** (`text_for_a_field`): `sum("minutes")`, `exists("email")`.
- **What a query makes counts against `memoryBytes`,** together with what it holds: the texts that
  functions make for a row and before the first row, copies, and 16 bytes for each key of a sort with
  each row. A query that needs more than the limit in this way now fails.
- An offset without its colon, `@2026-11-22T10:00:00+0200`, is a syntax fault. It was read as 200
  milliseconds.
- In `pileObject { }` a field name that can be null does not compile. The field was left out.
- The hints for a time compared with a text, for a `java.time.Instant`, and for a misspelled version
  stamp say what to write. Every refusal of a JSON text gives the character at which its fault starts.

### Fixed

- Short queries within every default limit could fill the memory of a process.
- The limit on time was not kept while a row of very many columns was measured, nor while a long list
  of ids was made into a hint for storage.
- `LakePileAdmin.apply` checked the list it was given and read it again to store it. A list that
  changed in between stored records that no check had seen.
- The first query after a write sorted every deletion the lake had ever kept.
- A lake in memory that was closed still held its records.
- `round(-0.49999999999999994)` is 0. A column that was taken away and set again stands at the end. A
  parameter in parentheses is marked itself, and not the parenthesis. A value that holds one part
  very many times is refused for its size without measuring all of it.
- The iOS libraries held the paths of the machine they were built on.

### Tests

- The contract suites cover concurrent writes, batches that fail, the numbers of a commit, a write
  that waited while the lake was closed, and where a lake does its work. The 42 planted faults that
  the review found uncaught are all caught now.
- `./gradlew check` also checks that the documents name the version of the build, that no iOS library
  holds a local path, and that no snippet of the guide calls a helper of its test.

## 0.1.10 (2026-12-15)

The fixes that the review of 0.1.9 asked for. The time zone of a query can be handed over as a
value, also to `deleteWhere`, and the limit on time holds against values that are dear to
measure. The decisions behind this version are in
`docs/adr/0016-what-the-review-of-aggregation-and-time-changed.md`.

### Added

- **`timeZone` as an argument** of `query`, `explain`, `find` and `deleteWhere`:
  `lake.query(text, "activity" to "run", timeZone = zone)`. An application that has the zone of
  its user as a value hands it over next to the text, like a parameter. The default is the zone
  that the text sets, and UTC when it sets none. A text that sets another zone than the one it is
  handed is refused with `conflicting_time_zone`.
- **`deleteWhere` can be told whose clock is meant:**
  `workouts.deleteWhere("_createdAt < @2026-01-01", timeZone = "Europe/Warsaw")`. A time without a
  zone in a condition was read in UTC and there was no way to say otherwise. Without the
  argument it still is.
- A hint for a `set` line in front of a condition, which has none.

### Changed

- **The limit on time counts the measuring of what a query holds:** the value that `min`, `max`,
  `first`, `last`, `argMax` or `argMin` takes, the keys that a `sort` works out, and the rows
  that a `sort` or the result takes. A query with many aggregates over a long text could run for
  twenty seconds under a limit of one.
- An abbreviation such as `EST` is no longer answered with the name of another time zone
  (`EET`). The hint says that an abbreviation is no time zone here, and how to name one.

### Documented

- The guide no longer tells an application to write its user's time zone into the text of a
  query. It shows the argument, and says never to write a value into a text.
- The specification (§8.6), the KDoc and the guide say that a time without a zone in a condition
  of `deleteWhere` is read in UTC unless a zone is given.

## 0.1.9 (2026-12-14)

Aggregation and time: a lake answers questions about many records at once. `summarize` and its
aggregates run, and so do `bucket`, the parts of a date, a time without a zone, and the time
zone of a query. A lake now runs every part of the language. The decisions behind this version
are in `docs/adr/0015-what-aggregation-and-time-settled-beyond-their-design.md`, and the guide
has a new page, `docs/guide/ask-a-question.md`.

### Added

- **`summarize`** puts rows into groups and gives one row for each: `summarize sessions =
  count(), minutes = sum(minutes) by week = bucket(_createdAt, 1w)`. Without `by` it gives one
  row, also over nothing. The groups come in the order in which they were first met, with the
  group columns first.
- **The aggregates** `count`, `sum`, `avg`, `min`, `max`, `countDistinct`, `first`, `last`,
  `argMax` and `argMin`. Each skips null and missing.
- **A sum of whole numbers is exact, in whatever order the rows come.** A total that 64 bits do
  not hold is null, and the result carries the warning `sum_too_large`; it is never made
  approximate without a word. A sum with a fractional number in it is a `Float`.
- **The time zone of a query:** `set timeZone = "Europe/Warsaw"` in text, `timeZone = "…"` in
  Kotlin. It is `UTC` or a name of the zone database of the device. A zone that the lake does
  not know is refused with `unknown_time_zone` and the nearest name. UTC is the default.
- **`bucket(t, unit)`** gives the start of the window of time that `t` lies in. Days, weeks
  (from Monday), months and years are those of the calendar in the query's time zone, so a day
  is 23 or 25 hours long when the clocks change. Seconds, minutes and hours can be several
  (`15m`, `6h`), counted from 1970-01-01T00:00:00Z.
- **`year`, `month`, `day`, `weekday` and `hour`**, in the query's time zone. `weekday` is 1 for
  Monday to 7 for Sunday.
- **A time without a zone** (`@2026-11-22`, `@2026-11-22T10:00:00`) is that time on a clock in
  the query's time zone. A time that the clock skips is moved forward by what was skipped, and
  one that the clock shows twice is the earlier of the two. No query fails because of a date.
- `ExplainStep.Kind.Summarize`, and a `summarize` step in an explanation.
- Hints for three likely mistakes: `summarize … group by`, a `median` or a `percentile`, and a
  time compared with a number (`_createdAt >= 2026-10-25`, a date without its `@`).
- The limit on memory counts the groups of a `summarize` and what their aggregates hold.

### Changed

- **`shift` is no longer in the language** (owner, 2026-12-14). It was in the builders and the
  function list since 0.1.5 and never ran. A query that uses it is told what to write: a length
  of time is added and subtracted (`_createdAt + 7d`, `now() - 30d`), and moving a date by months
  or years is left to the application.
- **The unit of `bucket` is checked when a query is read** (`invalid_unit`): it is written as a
  duration, it is not zero, and it is one day, week, month or year at a time. `bucket(t, 2w)`
  and `bucket(t, :width)`, which 0.1.8 read without a word, are refused.
- The code `not_supported_yet` is gone: nothing of the language is left that a lake does not run.
- The hint of `misplaced_duration` names `bucket` and days in place of `shift`.
- A `distinct` counts 64 bytes for each row it remembers, besides the values, against the limit
  on memory. It counted the values alone, which for small values is far less than they take.
- A result carries at most 100 warnings in all: those of comparisons first, then those of sums.

### Dependencies

- `lakepile` uses kotlinx-datetime 0.8.0 for the calendar and the time zones. No type of it is
  in the public API.

## 0.1.8 (2026-12-13)

The fixes that the review of 0.1.7 asked for. The limits on running a query hold against a query
that is written to be dear: its time on few rows or none, and its memory in the keys of a sort.
The decisions behind this version are in
`docs/adr/0014-what-the-review-of-running-a-query-changed.md`.

### Changed

- **The limit on time holds whatever a query is made of.** A lake looked at its clock at every
  256th row it read, and nowhere else. It now counts the work of a run and looks at the clock by
  it: inside a row, in the middle of a long `like`, and while it works out what is the same for
  every row, before the first row is read. A call that is cancelled ends at the same looks.
  `describe` counts the fields it looks at in the same way.
- **The limit on memory counts the keys of a sort.** A key that a sort works out for a row
  (`sort concat(first, last)`) counts as the bytes of its JSON while the sort holds the row. A
  query within the default limits could exhaust the heap through such keys.
- A text that `concat` makes is measured in bytes of UTF-8, as its message says, and no longer
  in characters.
- An `extend` copies what its row had once, and no longer once for each column.
- `if(c, a, b)` gives null when the value it chooses is missing, as the specification says of
  every function. It gave missing, so a column made with `if` could be left out of a row.
- The row of a record no longer has a column for a field of its content that is called `_data`.
  Such a field is reached as `_data._data`, as the fields called `_id` and like the three times
  already were.
- A lake takes content nested up to 127 levels (`PileLimits.MAX_NESTING_DEPTH`, new), one less
  than before and than any value can have. So `project d = _data` no longer fails on a record
  that is nested as deep as its lake allows. The default of 64 is as it was.
- A result and an explanation carry at most 100 warnings. Their statistics have every
  comparison.

### Documented

- `deleteWhere` deletes a record it found by its id, also when the record was written again
  before the delete. The specification (§8.6), the KDoc, the guide and the threat model say so,
  and a test pins it.
- The threat model no longer says that nothing runs a query, and says what is still not timed
  and not counted.
- The page "Run a query" shows `explain` for a query built in Kotlin, and its last snippet
  catches its failure as the others do.

## 0.1.7 (2026-12-10)

A lake runs queries. The stages `where`, `extend`, `project`, `sort`, `limit` and `distinct` run,
from DamQL text and from a query built in Kotlin. Grouping and time zones are not run yet. Still
a lake in memory, with no files. The decisions behind this version are in
`docs/adr/0013-what-running-a-query-settled-beyond-its-design.md`, and what a query means is in
`docs/spec/damql.md` §6 and §8.

### Added

- `lake.query(…)` runs a query and gives a `QueryResult`: its `rows`, the names of its
  `columns`, `statistics` on what the run cost, and `warnings`. It takes DamQL text with its
  parameters as pairs or as `QueryParams`, or a query built in Kotlin.
- `collection.find(…)` gives the records of a collection that a query chooses: from text, from a
  block (`find { where { … }; limit(20) }`), or all of them. It takes a query of `where`, `sort`
  and `limit` stages only, and says so when it is given another.
- `collection.deleteWhere(…)` deletes the records a condition is true for. It finds them all
  before it deletes one, and refuses a condition that is true without looking at a record: that
  is what `clear()` is for.
- `lake.explain(…)` runs a query and gives the steps the lake took, with the rows that went
  through each, as data and as text for a person.
- `collection.describe()` gives the fields the records of a collection hold, with the kinds of
  value in each and the number of records it is in.
- A query that does not sort gives its rows in the order of arrival: by `_ingestedAt`, then by
  `_id`. `sort _ingestedAt desc | limit n` reads the last `n` records and no other.
- Limits on running a query, in `QueryLimits`: the rows it reads (`rowsScanned`, 10 000 000), the
  rows it gives (`rowsReturned`, 10 000), the data it holds (`memoryBytes`, 64 MiB) and the time
  it takes (`runTime`, 30 seconds). A query that goes beyond one fails with `limit_exceeded` and
  gives nothing. They are set where a lake is opened (`queryLimits = …`), and `lake.info()`
  reports them. A call that is cancelled ends its query.
- A warning when a comparison was never true because its two sides were of kinds that cannot be
  compared, a time and a text for example (`kind_mismatch`). The statistics count every such
  comparison.
- A failure about a query carries its diagnostics: `LakePileException.diagnostics`.
- What every operator and function gives, in the specification (§6.1, §6.2): among them the
  arithmetic of times (`now() - _createdAt`, `_createdAt + 1d`), a duration with a fixed unit as
  a number, `like` with `*` and `?`, and `time(x)`.
- Six codes of diagnostics: `misplaced_duration`, `missing_source`, `wrong_source`,
  `not_supported_yet`, `always_true` and `kind_mismatch`.
- Two datasets and 93 conformance fixtures that run a query on them, 244 fixtures in all, with a
  suite that every kind of lake runs (`DamqlRunFixtures`).
- A fuzz target that runs hostile query text against a lake (`DamqlRunFuzzTest`).
- The guide page "Run a query".

### Changed

- `coalesce` and `integerDivide` are no longer in the language, and their builders are gone.
  `if(a != null, a, b)` and `floor(a / b)` do the same.
- A duration in months or years is refused where a number is expected (`misplaced_duration`):
  `a > 1mo`, which 0.1.6 read without a word. It stays the unit of `bucket` and `shift`.
- `QueryLimits` has four more properties and `LakeInfo` one. `LakePile` and `PileCollection` have
  the calls that run a query, so a class that implements one of them has to add them.

### Not in this version

- `summarize`, the functions `bucket`, `shift`, `year`, `month`, `day`, `weekday` and `hour`, a
  time without a zone (`@2026-11-22`) and the time zone of a query. A lake refuses a query that
  uses one with `not_supported_yet`.
- Results that change as the data does, and rows as a stream.
- The long fuzzing run of the targets of DamQL.

## 0.1.6 (2026-12-10)

Fixes for what the review of 0.1.5 found in the query language. A query can be written, checked
and printed; nothing runs one yet. Still a lake in memory, with no files. The decisions behind
these changes are in `docs/adr/0012-what-the-review-of-the-query-language-changed.md`.

### Fixed

- The work of the checks of a query is bounded. For every use of a parameter that was not
  given, `DamQL.parse` and `validate` looked for a near name among all the names that were
  given, also after the hundredth diagnostic: one text of 64 KiB with 4 000 names given took 22
  seconds. The checks now stop with the hundredth diagnostic and look at nothing of the query
  after it, and a near name is looked for among the first hundred names given.
- A carriage return cannot hide the rest of a line in a comment. `from events // all rows`, a
  carriage return and `| where tenant == :tenant` read as `from events`, without a diagnostic.
  A carriage return in a comment is now a `syntax_error`, unless the line feed that ends the
  comment follows it directly or it is the last character of the text.
- `toString` of a column (`Named`) and of the name of a field (`PathStep.Name`) gives DamQL
  text, like every other part of a query. A name with a line break or a direction mark in it
  was printed as it is, and could forge a line in a log.
- The names of a set of parameters, `QueryParams.names`, cannot be changed through a cast. A
  cast could take a parameter out, also out of the parameters of `toDamql()`.
- An aggregate with an argument 128 levels deep could be made, and its text could not be read
  back. Making one fails with `limit_exceeded`: an aggregate is one level above its deepest
  argument.
- Diagnostics come back in the order of the text inside one stage too. `project a + 1, foo(b)`
  gave the function that does not exist in front of the column that needs a name. For a query
  built in Kotlin they come back by stage, and inside a stage by column.
- Of two faults in a text, the one that starts first is reported. `wher $` reported the `$`,
  and now says: Unknown stage 'wher'. Did you mean 'where'?

### Changed

- A text literal and a quoted name take these characters only as an escape: the control
  characters U+007F to U+009F, the line and the paragraph separator (U+2028, U+2029), and the
  marks that change the direction of text (U+202A to U+202E, U+2066 to U+2069). Written as the
  character itself, each is a `syntax_error` with its escape in the hint. They are the
  characters the printer writes as escapes and a comment refuses; 0.1.5 read them in a literal,
  where a direction mark draws the rest of its line backwards for whoever is shown the query.
  A value that comes as a parameter is not touched.
- In `summarize { }`, a group that is written like an aggregate, `"week" to bucket(…)` on a
  line of its own, fails with `invalid_query` and the hint to put it in `by(…)`. It used to be
  left out of the query without a word. A name with a value that is neither an aggregate nor an
  expression (`"n" to 5`) fails where it is written. `by("week" to bucket(createdAt, 1.weeks))`
  is written as before. `SummarizeScope.by` takes `Named` where it took pairs, so a pair that
  was made outside the block no longer fits.
- Three mistakes get a hint of their own: a list in parentheses (`type in (1, 2, 3)`: a list is
  written in brackets), `sort by a` (sort takes its keys directly; a field called `by` still
  sorts), and `count(*)` (`count()` counts the rows).

### Added

- `./gradlew check` fails when a source or a document of the repository holds a direction mark
  or a line separator as the character itself (`checkDirectionMarks`). Five files held nine of
  them; they are escapes now.
- Twelve more conformance fixtures for DamQL, 149 in all. The case that pinned a direction mark
  in a text literal as readable is a case of `errors.json` now.
- The fuzz target of the parser reads every text once more with parameters given, and holds the
  diagnostics to their order and their number.

### Not in this version

- A limit on how many parameters a query is given. The work of the checks is bounded as above;
  what a caller can send at all is bounded by the server, when there is one.
- `@ExperimentalLakePileApi` on any part of the query API. No `0.x` version promises anything,
  and what is experimental is decided before `1.0.0`.

## 0.1.5 (2026-12-09)

A query can be written, checked and printed, in Kotlin and as DamQL text. Nothing runs a query
yet. Still a lake in memory, with no files.

### Added

- **The query model:** `Query`, its stages (`where`, `extend`, `project`, `summarize`, `sort`,
  `limit`, `distinct`) and its expressions (`Expr`). A model refuses what could not be written as
  text, so every query that exists can be printed and read back as the same query
  (`docs/adr/0011-what-the-query-language-settled-beyond-its-design.md`).
- **Builders in Kotlin:** `query("workouts") { where { field("activity") eq "run" };
  sortByDesc(createdAt); limit(12) }`, with `summarize { }`, `extend { }`, `project`,
  `distinct`, `sort { }`, the time zone, and a builder for every operator and function of the
  language. The comparisons and `and`/`or` bind alike in Kotlin, so each side of an `and` or `or`
  goes in parentheses; a query built without them fails with `invalid_query` and is not built
  as something else.
- **DamQL text:** `DamQL.parse(text)` reads a query and `DamQL.parseFilter(text)` one
  condition. Neither ever fails: what is wrong comes back as diagnostics, each with a code, a
  message, a hint where one helps, and the place of the fault in the text. The messages for
  the most common mistakes are pinned by tests.
- **Printing:** `query.toDamql()` gives the canonical text of a query and its values as
  parameters, so that no value is in the text; `toDamql(inlineLiterals = true)` writes the
  values in place, for showing a query to a person. Printing a query, or any part of one, with
  `toString` shows none of its values.
- **Checks before a query runs:** `query.validate()` reports a function that does not exist or
  gets the wrong number of arguments, an aggregate outside `summarize`, a parameter that was
  not given, two columns of one name, a column that needs a name, and a source that is no
  collection name.
- **`QueryParams` and `queryParamsOf("activity" to "run")`:** the parameters of a query. A
  value reaches a query as a parameter or as a literal, and is never made part of its text.
- **`QueryLimits`:** a query text is at most 64 KiB, an expression at most 64 levels deep, a
  query has at most 64 stages. Each can be set up to a hard maximum, and each gives a
  diagnostic when it is exceeded.
- **In a query the whole content of a record is `_data`**, next to `_id`, `_createdAt`,
  `_ingestedAt` and `_updatedAt`. No name without `_` in front is special
  (`docs/adr/0010-the-whole-content-of-a-record-is-_data.md`).
- **The specification of DamQL**, `docs/spec/damql.md`: the model, the grammar, the canonical
  text, the checks, the limits, and what a query means, which binds the executor that a later
  version builds.
- A page of the guide, [Write a query](docs/guide/write-a-query.md), with eleven tested snippets,
  a complete first program among them.
- **Conformance fixtures** for DamQL in `api/conformance/damql`: 137 query texts as data, each
  with its canonical text or its diagnostics, for a program in any language. The build turns
  the files into a Kotlin source, so that the same cases run on the JVM and on the iOS
  simulator (`api/conformance/README.md`).
- Fuzz targets for the lexer and the parser of DamQL, and a generator of queries for the
  properties that a printed query reads back as itself.

### Not in this version

- Running a query: `query`, `find`, `explain` and their results come with the executor.
- What the functions do. This version knows their names and how many arguments each takes.

## 0.1.4 (2026-12-09)

A record has three times, and the library tests run a second time on Java 17. Still a lake in
memory, with no queries and no files.

### Added

- A record has three times (`docs/adr/0008-a-record-has-three-times.md`):
  `createdAt`, when the data was made, at its source; `ingestedAt`, when this lake first stored
  the record; `updatedAt`, when this version was written. `PileRecord` has the new field
  `ingestedAt`, and so has the JSON form of a record, between `createdAt` and `updatedAt`.
  `PileRecord.fromJson` refuses a record without it.
- A write may say when its data was made: `events.add(content, createdAt = …)` and
  `RecordDraft(id, content, createdAt = …)` for `insert`, `put` and `putAll`, also inside a
  `batch { }`. It is optional, and `events.add(content)` works as before. A given time is kept in
  whole milliseconds. One that is more than five minutes ahead of the lake's clock fails with
  `invalid_argument`; there is no bound on how old it may be.
- `ingestedAt` is set by each lake for itself and kept through every later version of the
  record. No write and no operation carries it: a record that arrives through
  `LakePileAdmin.apply` gets the clock of the lake it arrives in. `ingestedAt` minus `createdAt`
  is how long the data took to reach the lake.
- `slowCheck` runs the fast JVM tests of the libraries once more on Java 17, when one is
  installed, and says so when none is. `-Plakepile.olderJava=11` picks another version
  (`docs/adr/0009-the-library-tests-run-again-on-java-17.md`).

### Changed

- **Renamed in the public API:** the limit `PileLimits.versionAhead` is `aheadOfClock`, and
  `PileLimits.MAX_VERSION_AHEAD` is `MAX_AHEAD_OF_CLOCK`. It now bounds every time that comes
  from outside: the version of an applied operation, and a `createdAt`.
- **Changed in the public API:** `PileRecord` has a seventh constructor parameter, `ingestedAt`,
  after `createdAt`. `PileCollection.add` and `BatchCollection.add` have the optional parameter
  `createdAt`, so an implementation of these interfaces has to take it.
- `createdAt` of a new record is the clock of the device, as the design said. It used to be the
  time in the version stamp, which never goes backwards: after a change had arrived whose version
  was four minutes ahead, every record added in the next four minutes got the same `createdAt`.
  `updatedAt` is still the time in the version stamp, and so is `ingestedAt`.
- `put` replaces the `createdAt` of an existing record when the draft gives one, and keeps it
  when the draft gives none. `ingestedAt` always stays.
- `insert` of the same content again changes nothing only when the draft gives no `createdAt`,
  or the one the record has. With another `createdAt` it fails with `already_exists`.
- `LakePileAdmin.apply` refuses an operation whose `updatedAt` is not the time in its version,
  and one whose `createdAt` is more than five minutes ahead of the lake's clock. The first is
  refused always; `acceptVersionsFromTheFuture` lifts the second together with the bound on the
  version. Before, both times were taken as they came, and a later write could move `updatedAt`
  backwards.
- `toString` of a record prints `ingestedAt`; `toString` of a draft prints `createdAt` when
  there is one.

## 0.1.3 (2026-12-06)

Fixes for what the review of 0.1.2 found. Still a lake in memory, with no queries and no files.

### Fixed

- A version stamp cannot lie after the year 9999. One such stamp, applied with
  `acceptVersionsFromTheFuture`, left a lake unable to write anything from then on: every record
  got a time no record can have. Such a stamp can no longer be made
  (`docs/adr/0007-a-version-stamp-ends-with-the-year-9999.md`).
- An id is printed safely. `toString` of a record, a draft and an operation, and every failure
  message, showed an id as it was, so an id with a line break could forge a line in a log. An id
  is now cut to 40 characters and shown with `?` for control characters, line separators and
  direction marks. `PileOperation.Delete` has a `toString` of its own for this.
- `JsonElement.toPileValue()` fails with `limit_exceeded` for an element nested more than 128
  levels deep. It used to exhaust the stack on an element built in code.
- A value cannot be changed through a cast. `fields` of an object and `items` of a list handed
  out the collections they hold, so a cast, or any Java code, could change a record that a lake
  had already checked and stored.
- A collection of a `batch { }` that is used after the batch has ended fails with `conflict`. It
  used to do nothing, without saying so.
- `PileValue.of`, and so `pileObject { }` and `pileListOf`, take `IntArray`, `LongArray`,
  `ShortArray`, `ByteArray`, `DoubleArray`, `FloatArray` and `BooleanArray`, as the documentation
  said they did.
- The hints of the limits show the line that raises one:
  `limits = PileLimits(recordBytes = …)`. The guide shows it too.

### Changed

- Property tests run on a runner of LakePile's own, `checkProperty` in `lakepile-testkit`.
  `kotest-property` and the 55 components it brought into the verification metadata are gone
  (`docs/adr/0006-property-tests-run-on-a-runner-of-our-own.md`).
- On the JVM the functions that open a lake are in the class `OpenLakeKt`, which was
  `LakePileFactoryKt`. Kotlin code is not affected.

### Tests added for what was right and untested

- The clock steps past a stamp of its own millisecond that has a larger counter. Without that, a
  write would get a smaller version than the change it replaces, and be dropped.
- A collection of LakePile's own (`_cache`) is reached only through `SystemAccess` and is never
  listed.
- A deletion carries the creation time of the record it deletes.

### Corrected in the documents

- The threat model said that both fuzz targets of 0.1.2 ran for thirty minutes. The target for
  records ran for about nine, until the owner stopped it.
- The specification said that a fractional number is written to JSON in its shortest form. That
  is what Java 19 and later do. Older Java writes a few numbers longer (`2.0E23` as
  `1.9999999999999998E23`), and the libraries run there too. The number read back is the same;
  the text, and the measured size of a record, can differ by a few bytes
  (`docs/adr/0005-a-fractional-number-is-written-as-the-runtime-writes-it.md`).
- The threat model names two limits it did not state: the times that an operation handed to
  `apply` brings with it are not checked, and the tests run on Java 25 and the iOS simulator
  only, although the libraries are compiled for JVM 11 and meant for Android too. Both are open
  with the owner.

## 0.1.2 (2026-12-03)

The first version with a lake in it: values, records, the calls that write and read them, and a
lake that lives in memory. There are no queries yet and nothing is kept on disk.

From this version on the minor number counts finished milestones, and every phase and every
round of fixes is a patch version.

### Added

- **Values** (`PileValue`): null, Bool, Int, Float, Text, Time, List and Object, with
  `pileObject { }`, `pileListOf(...)` and `PileValue.of(...)` to make them, and one total order
  over all of them (`PileValueOrder`).
- **JSON**: `toJson()` and `PileValue.fromJson(...)`, from text or from UTF-8 bytes, and the same
  to and from kotlinx.serialization's `JsonElement`. A time is written as `{"@time": "…"}`.
- **Records**: `PileRecord`, `RecordDraft`, and the JSON form of a record on one line.
- **The lake**: the `LakePile` and `PileCollection` interfaces with `add`, `insert`, `put`,
  `putAll`, `get`, `patch`, `delete`, `clear`, `batch`, `collections`, `dropCollection` and
  `info`; and `LakePile.inMemory()`.
- **Failures**: `LakePileException`, with a stable code, a message and a hint.
- **Limits** on what a lake accepts (`PileLimits`): record size, nesting depth, the length of
  ids and field names, and the size of a batch.
- **Versions**: `HybridTimestamp`, `ReplicaId`, `PileOperation`, and `LakePileAdmin.apply` for
  changes that arrive with their version (experimental).
- The first page of the guide, [Store anything, without a class](docs/guide/store-anything.md),
  and the specification of the [data model](docs/spec/data-model.md).
- `check` fails when a public symbol of a published library has no KDoc.

### Changed

- The first runtime dependencies: `kotlinx-serialization-json` in `lakepile-core` and
  `kotlinx-coroutines-core` in `lakepile`.

## 0.1.1 (2026-12-02)

Fixes for what the review of 0.1.0 found. Still the build foundation only.

### Fixed

- The fuzzer now sees the code it fuzzes. Jazzer got no coverage feedback from the other
  modules of the build, so every target was fuzzed with blind random input. `slowCheck` now also
  fuzzes a target with a planted bug (`:fuzz:fuzzFindsPlantedBug`) and fails when the bug is not
  found.
- `checkModuleRules` reads every Kotlin and Java file of a main source set. It missed Java files
  in a multiplatform source set, and files in a directory named for the other language.
- `checkModuleRules` sees a fully qualified name that follows a range operator
  (`0..javax.crypto.Cipher...`).
- `updateVerificationMetadata` fails closed. An artifact for another host is refused when a
  signer is recorded for it and it has no signature, and when a signature cannot be fetched.
  Before, both ended in a warning and a recorded checksum.
- The guide check refuses Kotlin whatever its code block calls the language
  (`kotlin,ignore`, `kts`), a fenced block that names no language, and an indented code block.
  A snippet marker without its closing marker is an error; it used to take the closing marker
  of the next snippet, and `updateGuideSnippets` then deleted the text in between.
- `-PotherHostsOnly=false` switches the option off. It used to switch it on.
- `lakepile-android` is compiled with the Kotlin compiler's extra checks and with warnings as
  errors, like the modules of the root build.

### Corrected in the documents

- 0.1.0 said that every build has explicit API mode, the compiler's extra checks and warnings as
  errors. `lakepile-android` had neither of the last two (fixed above), and
  `lakepile-server-app`, a program with no API, has no explicit API mode. `AGENTS.md` says so
  now.
- The threat model lists two inputs the build trusts and did not name: the Java that Gradle
  downloads by itself when no JDK 25 is installed, and the key servers. It also states a limit
  that is left for later: the signature check does not verify that a signing key belongs to the
  recorded key, nor whether it was revoked or has expired.

## 0.1.0 (2026-12-02)

The build foundation. There is no library code yet, so there is nothing to call. What can be
tried is the build itself, on each system.

### Added

- The build: seven modules and the separate `lakepile-android` build, with Gradle 9.9.3 and
  Kotlin 2.4.21, for the JVM (Android, Windows, macOS, Linux) and iOS.
- `./gradlew check`, the fast check: JVM tests, formatting, the public API dumps, the module
  rules and the guide's snippets.
- Code quality in every build: explicit API mode, the Kotlin compiler's extra checks, all
  warnings as errors, and ktlint through Spotless. detekt is not used yet
  (`docs/adr/0001-detekt-waits-for-its-stable-release.md`).
- `./gradlew slowCheck`, the slow run: everything in `check`, then tests tagged `slow`, a
  fuzzing run of every fuzz target and the tests on the iOS simulator (on a Mac).
- `checkModuleRules`: the rules between modules and between packages are checked on every
  `check`. The rules are data, in `gradle/module-rules.txt`.
- Dependency verification: every artifact the build downloads is checked against
  `gradle/verification-metadata.xml`, on Linux, macOS and Windows.
  `./gradlew updateVerificationMetadata` brings that file up to date after a dependency changes.
- A fuzz harness (Jazzer) in `fuzz/`, with one trivial target.
- Tested documentation: the Kotlin snippets in `docs/guide/` are regions of example sources that
  are compiled and run, and `check` fails when a page differs from them.
- `./gradlew publishToMavenLocal` publishes `lakepile-core`, `lakepile`, `lakepile-client` and
  `lakepile-server` under `dev.labstk.lakepile`.
- `SECURITY.md`, the threat model in `docs/security/threat-model.md`, `AGENTS.md`, the template
  for decision records and the stub of the HTTP contract.
- The Apache-2.0 licence.
