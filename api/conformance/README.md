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

A case has exactly one of `canonical` and `diagnostics`. One with `canonical` reads without any
diagnostic. A diagnostic is an object:

| Member | Is |
|---|---|
| `code` | The code, such as `syntax_error` or `unknown_function` |
| `start` | Where the fault starts in `damql`, counted from 0 in units of UTF-16 |
| `end` | The unit after the last one of the fault |
| `message`, `hint` | Optional: the words of the diagnostic. A case that gives one pins it; a case that gives none says nothing about the words |

A character that could change how a file is shown, such as a mark that turns the direction of
text around, is written in these files as a JSON escape and never as the character itself:
`./gradlew check` fails on one. The escape of U+202E is `\u202e`.

Cases that run a query, with the rows it gives, are added to these files when LakePile runs
queries.

### How the Kotlin tests read them

A test on the iOS simulator or on an Android device cannot open a file of this repository. So
the build turns these files into one Kotlin source of `lakepile-testkit`
(`./gradlew :lakepile-testkit:generateConformanceFixtures`, which every build that needs it runs
by itself). The files here stay the truth; the source is made again whenever one of them
changes, and is not committed. `DamqlParseFixtures` in `lakepile-testkit` runs the cases, on the
JVM in `./gradlew check` and on the iOS simulator in `./gradlew slowCheck`.

### Adding a case

Add it to the file it belongs in, or to a new file under `damql/`, and run `./gradlew check`. A
member that is not in the tables above, a name used twice, and a case with both or neither of
`canonical` and `diagnostics` fail the run.
