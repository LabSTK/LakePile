# Conformance fixtures

Test cases as data. They say what LakePile does in a form that a program in any language can
read, so that the Kotlin tests and a client written in another language are held to the same
answers.

## DamQL: `damql/*.json`

The query language is specified in [docs/spec/damql.md](../../docs/spec/damql.md). Each file
here is one JSON object:

| Member | Is |
|---|---|
| `about` | A sentence on what the cases of the file are about |
| `cases` | The cases, a list |

A case is an object:

| Member | Is |
|---|---|
| `name` | The name of the case. No two cases of a file have the same |
| `damql` | The query text |
| `params` | Optional: the parameters the query is checked with, an object of name and value. A value is written as LakePile writes values in JSON, so a time is `{"@time": "2026-11-22T10:00:00.000Z"}`. Without this member the parameters are not known, and a parameter that the query uses is not looked for |
| `canonical` | The canonical text of the query: what the query that `damql` reads as is printed as, with its values in place. Reading that text gives the same query again |
| `diagnostics` | What is wrong with the text: a list, by where each fault starts in the text. Two that start at the same place are in the order the specification gives (§7) |
| `timeZone` | Optional, for a case that runs its query: the time zone it runs in |
| `rows` | The rows that running the query gives, in order: a list of objects. With it comes `data` |
| `failure` | The failure that running the query ends in. With it comes `data` |

A case has exactly one of `canonical`, `diagnostics`, `rows` and `failure`. The first two say what
a text reads as; the other two say what running it gives, and are described under "Cases that run
a query". One with `canonical` reads without any diagnostic. A diagnostic is an object:

| Member | Is |
|---|---|
| `code` | The code, such as `syntax_error` or `unknown_function` |
| `start` | Where the fault starts in `damql`, counted from 0 in units of UTF-16 |
| `end` | The unit after the last one of the fault |
| `message`, `hint` | Optional: the words of the diagnostic. A case that gives one pins it; a case that gives none says nothing about the words |

A character that could change how a file is shown, such as a mark that turns the direction of
text around, is written in these files as a JSON escape and never as the character itself:
`./gradlew check` fails on one. The escape of U+202E is `\u202e`.

### Cases that run a query

A case with `rows` or a `failure` runs its query on a lake that holds one dataset:

| Member | Is |
|---|---|
| `data` | The dataset the lake holds: the name of a file of `data/`, without `.json` |
| `params` | The parameters the query runs with. A query that runs has a value for every parameter it uses |
| `timeZone` | Optional: the time zone the query runs in, as a value apart from its text, such as `Europe/Warsaw`. The text of such a case has no `set` line. Without this member the query runs as it is written: in UTC, or in the zone its own `set` line names |
| `rows` | The rows the query gives, in order. A value is written as LakePile writes values in JSON: `2` is an `Int` and `2.0` a `Float`, and the two are not the same row |
| `failure` | An object: `code`, the code of the failure (`invalid_query` or `limit_exceeded`), and `diagnostics`, the codes of the diagnostics it carries, in order |
| `warnings` | Optional, with `rows`: the warnings the result carries, in order. Each is an object with a `code` and, where the case pins them, a `message` and a `hint`. A case without this member says nothing about warnings |
| `rowsScannedAtMost` | Optional, with `rows`: the most rows the lake may read from the collection to answer, as `explain` counts them |
| `steps` | Optional, with `rows`: the kinds of the steps `explain` gives, in lower case: `read`, `where`, `extend`, `project`, `distinct`, `summarize`, `sort`, `top`, `limit` |

- **The order of the rows is part of the answer.** A query that does not sort gives its rows in
  the order in which the lake first stored their records (specification §8, rule 11).
- **`_ingestedAt` and `_updatedAt` are each lake's own,** so no case can say what they are. A row
  is compared without these two, unless the case gives them.
- **How a time zone is handed over.** A program that runs these cases gives the zone as it gives
  one to what it tests. The Kotlin tests write the line `set timeZone = "…"` in front of the
  text, so a place in a message of such a case would count from the second line; no such case
  pins one.
- **The rows of the cases on `clock-changes` were worked out apart from LakePile,** with the
  calendar of another language and the rules of the specification (§8.7).
- **`now()`** is the moment of the run. A case uses it only in a way that holds whenever it is
  run after the year of its data.

## Data: `data/*.json`

A dataset is one JSON object:

| Member | Is |
|---|---|
| `about` | A sentence on what the records are |
| `collection` | The collection the records belong in. The cases name it after `from` |
| `records` | The records, a list. Each is an object with an `id`, a `createdAt` (an RFC 3339 text) and its `data`, the content, with values as LakePile writes them in JSON |

To make the lake of a case: start from an empty lake and store the records in the order of the
file, one after the other, each under its `id` and with its `createdAt`. The ids rise in that
order, so the order of arrival is the order of the file also where two records reach the lake in
the same millisecond.

| Dataset | Holds |
|---|---|
| `kinds` | Twelve records whose field `v` holds one value of every kind, a null, and nothing at all |
| `life-log-small` | Three hundred records of a life log: fields that are missing here and null there, fields of two kinds, an object inside an object, lists, and a time `happenedAt` that does not always follow the order of arrival |
| `clock-changes` | Twenty-four records around the days of 2026 on which the clocks changed in `Europe/Warsaw` and in `America/New_York`, and around the turn of a month and of a year; three of them with a number that no sum of whole numbers can exceed |

### How the Kotlin tests read them

A test on the iOS simulator or on an Android device cannot open a file of this repository. So
the build turns these files into one Kotlin source of `lakepile-testkit`
(`./gradlew :lakepile-testkit:generateConformanceFixtures`, which every build that needs it runs
by itself). The files here stay the truth; the source is made again whenever one of them
changes, and is not committed. Two suites in `lakepile-testkit` run the cases, on the JVM in
`./gradlew check` and on the iOS simulator in `./gradlew slowCheck`: `DamqlParseFixtures` the
cases that read a text, and `DamqlRunFixtures` the cases that run a query. Every kind of lake
runs the second one, so a lake in memory, a lake on disk and a lake on a server give the same
rows.

### Adding a case

Add it to the file it belongs in, or to a new file under `damql/`, and run `./gradlew check`. A
member that is not in the tables above, a name used twice, a case with none or more than one of
`canonical`, `diagnostics`, `rows` and `failure`, and a case that names a dataset no suite runs
fail the run. Write the rows of a new case from the specification and the data, and only then
run it: a row copied from what a lake gave proves nothing.
