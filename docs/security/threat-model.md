# Threat model

This is the living threat model of LakePile. Each row names an adversary and what they try,
what LakePile does about it, the phase of the work that delivers the control, and where that
control stands today. Every phase that adds an asset, an input or a trust boundary updates this
file, and the status column with it.

**Read the status column before relying on anything here.** LakePile is not released, and as of
version 0.1.13 most controls below are planned and not yet built. "Planned" means exactly
that: the control does not exist.

## What is protected

| Asset | Why it matters |
|---|---|
| Record contents | Personal data |
| Credentials: client secrets, access tokens, encryption keys | Whoever holds them holds the data |
| Integrity of stored data | Silent corruption or tampering is worse than loss |
| Isolation between lakes on one server | Several applications share a deployment |
| Availability of the server and of the app using the library | A crafted request or file must not take it down |
| Integrity of the released artifacts | Users run what the project ships |

## Threats and controls

| # | Adversary and goal | Controls | Phase | Status |
|---|---|---|---|---|
| T1 | Someone with a lost or stolen device, a disk image or an extracted backup wants to read the lake | Opt-in authenticated encryption at rest with the key in the platform key store; owner-only file permissions; iOS file protection class set on the lake directory | P05, P08 | Planned |
| T2 | Another local user or app reads or replaces lake files | Directory created `0700`, files `0600` on POSIX; on Windows an ACL that grants access to the owning user only, with inheritance from the parent switched off; app-private storage on mobile; no temporary files outside the lake directory; exclusive lock file | P05 | Planned |
| T3 | A corrupt or deliberately crafted lake directory, write-ahead log, segment or NDJSON import is opened | Magic and version checks; every length and offset validated against the file size and a limit before allocation; checksums on every frame and block; authenticated encryption detects tampering when enabled; depth-limited decoding; fuzz targets for every reader | P05–P08 | Planned. The fuzz harness that the readers' targets will use is in place (0.1.0), and a planted bug proves on every slow run that it sees the code it fuzzes (0.1.1); the first readers are there (0.1.2): the readers of JSON values and of records, each with its own fuzz target. There is no reader of files yet |
| T4 | A network attacker reads or alters traffic between client and server | TLS. The client refuses `http://` for non-loopback hosts unless `allowInsecureHttp` is set. The server listens on loopback unless TLS is configured or the same explicit option is set (the container image binds inside the container instead and says that the publish flag decides). The library never offers a switch to disable certificate validation | P09, P10 | Planned |
| T5 | A caller without a valid credential, or with too few rights, uses the API | OAuth 2.0 client credentials: short-lived opaque access tokens checked on every route except health and the two OAuth endpoints (token and revoke), which authenticate the client itself; scopes per operation and lake (`query:<lake>`, write-only `ingest:<lake>`, `create:<lake>`, `admin`), where the lake may be a prefix pattern; a token never carries more than its client was granted; deny by default; constant-time comparison of hashes; no default credential; immediate revocation; throttling of failed authentication; an authorisation test matrix over every route | P09 | Planned |
| T6 | An authenticated caller exhausts the server: huge bodies, deep nesting, expensive queries, many connections | Limits on body, record, depth, text length, rows, memory and time per query; streaming parsers; rate limits per client; bounded subscriptions; no regular expressions in DamQL | P02, P03, P04, P09, P11 | Partly in place. Since 0.1.2 the limits on what is written to a lake (record size, nesting, field names, ids, batch size), each with a test that exceeds it; see "Values and records" below. Since 0.1.5 the limits on a query as it is written: the length of its text, the depth of its expressions and the number of its stages, each with a default, a hard maximum and tests that exceed it, and no regular expressions anywhere in DamQL. Since 0.1.7 the limits on running a query: the rows it reads, the rows it gives, the data it holds and the time it takes, each with a default, a hard maximum and a test that exceeds it. Since 0.1.8 the data it holds includes the keys that a sort works out, and the time is looked at by the work a query does: inside a row and before the first row is read, and not only between rows; see "Queries" below. There is no server yet, so there is no limit on a body, no rate limit and no bound on connections |
| T7 | Injection: user input changes the meaning of a query, or a name escapes its directory | Query parameters (`:name`) are bound as values and never spliced into text; no API builds a query by string concatenation; lake and collection names are validated against a strict grammar before any file path is built | P02, P03, P09 | Partly in place. Since 0.1.2 collection and lake names are checked against the grammar before anything else uses them. Since 0.1.5 a value reaches a query only as a parameter or as a literal that the reader of DamQL made itself: no part of the library joins pieces of query text, a query built in Kotlin is printed with every value lifted out of its text, and tests show that a value which looks like DamQL is never read as DamQL; see "Queries" below. Since 0.1.7 queries run, and tests, fixtures and the contract suite of a lake show that a parameter whose value reads like DamQL is compared as the text it is. No file path is built yet |
| T8 | A caller entitled to one lake reaches another lake's data (including one user reaching another user's lake in a multi-user application) | One directory and one engine instance per lake; lake grants checked on every request, whether access came from a built-in access token or from the host application's `AccessResolver`; a delegated token is narrowed to one user's lake; deny by default; cross-lake tests | P09 | Planned |
| T9 | Secrets or personal data leak through logs, error messages, `toString`, crash reports or metrics | No payloads or credentials in logs at any level by default; redacting `toString` on client secrets, tokens, keys and configuration; problem responses carry codes and safe messages only; metrics carry counts and timings | all | Partly in place (0.1.2): no failure message contains the content of a record, and `toString` of a record, a draft and an operation prints no content (tests pin both). Since 0.1.5 printing a query, or any part of one, shows no value of it, the parameters of a query print their names only, and no diagnostic repeats what a text, a number or a time of a query holds (tests pin all three). Since 0.1.7 a result, an explanation and what `describe` gives print no value, and an explanation shows a parameter by its name only (tests pin each). Nothing that holds a credential exists yet, and the library writes no log |
| T10 | Supply chain: a malicious or vulnerable dependency, a compromised build, a tampered release | Minimal dependencies with a written admission rule; Gradle dependency verification; CI actions pinned by commit; least-privilege CI tokens; vulnerability and secret scanning; SBOM; signed artifacts and build provenance for JARs and the container image | P00, P15 | Partly in place (0.1.0): Gradle dependency verification, with the limits listed below. There is no CI and no release yet, so the controls for them do not exist |
| T11 | A replicating client pushes operations it is not entitled to, or poisons clocks | Server validates every pushed operation against grants, limits and a clock bound; stale-resurrection rule | P16 | Partly in place (0.1.2): the clock bound on operations that arrive with a version (`LakePileAdmin.apply`). There is no replication and no server yet |
| T12 | The web dashboard is used to steal a token or run script from stored data | All values rendered as text, never as HTML; the dashboard takes a short-lived access token, never a client secret, and keeps it in memory only; strict Content-Security-Policy; dashboard off by default | P10 | Planned |
| T13 | Data cached on a device from a server is read by the wrong person: a later user of the device or app, or someone whose access was revoked | The cache is a local lake (owner-only files, optional encryption, kept out of device backups on Android); every entry bound to the server lake's id and the account, automatically; cleared and purged from the files on sign-out; locked after `unauthorized` or `forbidden`; `maxStale` bounds how long it is readable offline; size cap | P12 | Planned |

## Not protected against

These limits are part of the design. They will be stated in the user documentation.

- A compromised or rooted device while the app is running. Keys and decrypted data are in the
  process's memory.
- An attacker who can replace the whole lake directory with an older, valid copy (rollback).
  Individual files cannot be altered or swapped undetected when encryption is on; the directory
  as a whole can be rolled back.
- Recovery of deleted data from the files. A delete marks a record dead; the bytes remain in
  older files until compaction and retention let them go, and are reachable through time travel
  meanwhile. `LakePileAdmin.purge()` rewrites the files so that nothing deleted remains readable
  in them, but it cannot scrub the storage medium, where freed blocks may persist. Encrypt a lake
  whose data may need erasing.
- Metadata: the number and size of files, and when they change, are visible to anyone who can
  see the directory.
- The server operator. The server sees record contents. End-to-end encryption between devices
  is not planned for the first release.
- A holder of the credentials of a client with the `admin` scope, or of a valid access token
  until it expires, is revoked, or its client is revoked.
- Physical attacks on a machine holding an unencrypted lake.
- Revocation and server-side deletion while a device is offline. A cached remote lake keeps
  serving what it already holds until it next reaches the server or the entry passes `maxStale`.

## Values and records, as of 0.1.4

The first inputs of the library itself: values and records handed to a lake through the Kotlin
API, and JSON text read into values and records. The lake that exists is the one in memory.

| Input | Who controls it | Controls | Tests |
|---|---|---|---|
| JSON text, as a string or as UTF-8 bytes (`PileValue.fromJson`, `PileRecord.fromJson`) | Anyone: it is the form in which data will arrive over HTTP and from an import | A reader written for hostile input. Nesting is cut off at 128 levels and a number at 1024 characters, before anything is built from them. The same key twice, half a surrogate pair, a whole number beyond 64 bits, NaN and bytes that are not valid UTF-8 are refused, never repaired. The only exception thrown is a `LakePileException`, and no message repeats the input. A `JsonElement` handed over in place of text is checked for its nesting before anything walks it (0.1.3) | `PileValueJsonTest`, `PileRecordJsonTest`; fuzz targets `PileValueJsonFuzzTest` and `PileRecordJsonFuzzTest`, each fuzzed for a minute in every `slowCheck`. The long runs of 0.1.2: `PileValueJsonFuzzTest` for thirty minutes (69 million runs), `PileRecordJsonFuzzTest` for about nine minutes (10.6 million runs), when the owner stopped it; neither had a finding |
| The content of a record | The application, and through it often its users | One place checks every write (`PileValidator`), whichever call it comes through: size as JSON (1 MiB), nesting depth (64), length of a field name (1 KiB), text that is valid, all within hard maxima. A value cannot be changed after it was checked: values are immutable and copy what they are made from, and the fields and items they hand out have no way to change them, whatever they are cast to, also from Java (0.1.3) | `PileValidatorTest`; the limit tests of `LakePileContract`, which every lake runs |
| Collection names and record ids | The application; later, callers of a server | A name is checked against a small grammar before anything else touches it: no separator, no `..`, no leading `_` or `.`. An id is any text up to 256 bytes; it is never used as part of a path. In a failure message and in `toString` it is cut to 40 characters and shown without control characters, line separators and direction marks, so that an id cannot forge a line in a log (0.1.3) | `PileValidatorTest`, `LakePileContract` |
| The time a write says its data was made at (`createdAt` of `add`, and of a `RecordDraft` for `insert`, `put` and `putAll`; 0.1.4) | The application, and through it often its users; later, callers of a server | Optional: a write that gives none gets the lake's clock. A given time lies in the years 0000 to 9999, is cut to whole milliseconds, and is refused with `invalid_argument` when it is more than five minutes ahead of the lake's clock (the limit `aheadOfClock`, at most 24 hours); nothing of the write is then stored. There is no bound on how old it may be: storing old data is what it is for. It is a statement of the writer and is never used to order versions, so a false one misleads whoever reads that record and nothing else | `PileValidatorTest`; `LakePileContract` (every way in, the limit at its edge and one millisecond past it) |
| Operations that arrive with a version (`LakePileAdmin.apply`) | Whoever supplies an import or, later, another copy of the lake | The same checks as every other write. A version more than five minutes ahead of the lake's clock is refused and nothing of the call is applied, and so is a `createdAt` that far ahead (0.1.4); the switch that turns both off is named `acceptVersionsFromTheFuture`. With the switch or without: an operation whose `updatedAt` is not the time in its version is refused (0.1.4), so `updatedAt` can never be moved back by a later write; no version lies after the year 9999, because such a stamp cannot be made (0.1.3); and when a record arrived (`ingestedAt`) is never taken from the operation: each lake sets its own, from its own clock (0.1.4). The list is copied once, before the first check, and only the copy is checked and stored (0.1.11): until then the list of the caller was read again after the checks, so one that changed while the call waited for another write stored a record with an empty id in a collection whose name no check had seen | `LakePileAdminContract`, including a list that gives other operations when it is read again, a property test that the lake's clock is never moved past the bound, and tests that a refused call applies nothing; `PileValidatorTest` |

What holds, and where it stops:

- **Failure is closed.** A write that fails a check changes nothing, and neither does a batch in
  which one change fails. The contract suite tests it for every way in.
- **Ids made by the lake cannot be guessed.** They are UUIDs of version 7 with 74 random bits
  from the Kotlin standard library's `Uuid.random()`, which is documented to draw from the
  platform's cryptographic source (on the JVM it uses `java.security.SecureRandom`; for Apple
  targets the documentation of `Uuid.random()` in the Kotlin/Native 2.4.21 sources names
  `arc4random_buf`, and the C++ behind it was not read). LakePile implements
  no random generator of its own. An application can inject another id generator;
  `IdGenerator.counting` is for tests and says in its documentation that its ids can be guessed.
- **An id is not a secret.** Ids and collection names appear in failure messages, and the first
  48 bits of a generated id are the time it was made.
- **`PileValue.toString` prints the content**, on purpose: it is the application's own data.
  The types that keep content out of their `toString` are `PileRecord`, `RecordDraft` and
  `PileOperation.Put`.
- **Not covered: memory.** A lake in memory holds what it is given; nothing bounds the number of
  records. Reading JSON builds the whole value in memory, so the caller bounds the size of the
  text it hands over. A server will bound request bodies (P09).
- **Not covered: crafted field names on iOS.** An object keeps its fields in a hash map. On the
  JVM a map survives many names with the same hash; the Kotlin/Native map does not degrade as
  gracefully, so an object with very many crafted names could cost quadratic time to read there.
  The size of the text bounds it. Nothing is exposed to hostile JSON on iOS yet.
- **Not covered: the lake in memory has no protection at rest**, because nothing is at rest.
- **`createdAt` is not a time to trust.** It is what the writer says, bounded only against
  the future. An application that needs a time nobody outside the lake can set reads
  `ingestedAt`, which is the lake's own. With `acceptVersionsFromTheFuture` a `createdAt` may lie
  anywhere up to the year 9999. And `ingestedAt` and `updatedAt` are only as right as the clock
  of the device the lake runs on: they never go backwards, and nothing more is promised.
- **Partly covered: runtimes other than the one the build runs on.** The JVM tests run on
  Java 25 and, since 0.1.4, in `slowCheck` a second time on Java 17 (ADR 0009); the common tests
  also run on the iOS simulator. The libraries are compiled for JVM 11 and are meant for Android
  too. Nothing runs them on Java 11 to 16 or on Android yet: the compiler refuses an API that
  Java 11 lacks, and a difference in behaviour there would go unseen. One difference between
  versions of Java is known: the digits of a fractional number in JSON
  (`docs/spec/data-model.md` §3, ADR 0005).

## Typed records, as of 0.1.13

Stored records are read as classes of the application (`docs/spec/typed-records.md`).

| Input | Who controls it | Controls | Tests |
|---|---|---|---|
| A record that is read as a class (`TypedCollection`, `PileFormat.decodeFromPileValue`) | Whoever can write to the collection: the application, an older or newer version of it, later another client of a server | Only serializers that the compiler wrote into the program are used. The name of a subclass is looked up among the subclasses of a sealed class that are known; an open class is refused, so stored data cannot choose a class to make. What does not fit the class is refused. A value is at most 128 levels deep, so reading cannot exhaust the stack. A failure names the record, the place by the names of the class, and the kind of fault. It never holds a value, a stored name or key, or the message of an exception of the class or of a serializer, and has no `cause` | `PileFormatTest`, the typed part of `LakePileContract`; fuzz target `TypedRecordFuzzTest`, a minute in every `slowCheck` |
| An object of the application that is written as a record | The application, and through it often its users | Nesting is cut off at 128 levels and the size at 16 MiB while the value is made, so an object that holds itself ends in `limit_exceeded`. Then the checks of every other write. A value is read back before it is stored, and what an `update` stores has to be read as what its function gave; otherwise it is refused and nothing is changed (ADR 0019) | `PileFormatTest`, `KeepUnknownTest`, the typed part of `LakePileContract`; `TypedRecordFuzzTest`, which changes what it read |

What holds, and where it stops:

- **`update` keeps fields that the class does not have.** So data that an application has dropped
  from its class stays in its records until it is removed. Use `put`, or see "When your class
  changes" in the guide, when such a field has to go.
- **A class holds what its serializers make of a record,** which need not be all of it: a set drops
  an item that is there twice, and a serializer that takes two keys for the same one keeps one of
  them. An `update` of such a field stores what the class had.
- **`Typed.toString` leaves the value out.** The `toString` of the value itself is that of the
  application's class, and prints whatever it prints.
- **Not covered: what a class or a serializer of the application does** when it is made from stored
  data. Its code runs with what the record holds.

## Queries, as of 0.1.11

A query can be written, read from text, checked, printed and run. A lake in memory runs every
part of the language: since 0.1.9 also `summarize` with its aggregates, `bucket`, the parts of a
date, a time without a zone, and the time zone of a query, which since 0.1.10 can be handed over
as a value next to the text.

| Input | Who controls it | Controls | Tests |
|---|---|---|---|
| Query text (`DamQL.parse`, `DamQL.parseFilter`) | Anyone: a person at a query box, later a caller of a server | A reader written by hand for hostile text. The text is at most 64 KiB (at most 1 MiB by setting), counted in bytes before anything is read. An expression is at most 64 levels deep (at most 128), a query has at most 64 stages (at most 256), a number at most 1024 characters. The reader goes at most twice the depth limit of steps into parentheses, lists and calls, so no text can exhaust the stack. It stops at the first fault of the text and gives one diagnostic, the one that starts first; the checks that follow give at most 100, and look at nothing of the query after the hundredth. It refuses half of a surrogate pair anywhere, and any character outside ASCII where no text, quoted name or comment is open. In a comment it refuses every control character but the tab, every line separator and every mark that turns the direction of text around. A carriage return is taken in a comment only directly in front of the line feed that ends the comment, or as the last character of the text: anywhere else it would start a new line where the text is shown, and what follows would look like the query and be comment. In a text literal and in a quoted name the same characters are read only as their escapes: a control character, a line separator or a direction mark that stands as itself is refused, and the hint shows the escape. So no query text holds one of these characters as itself anywhere, and none can make a query look different from what it is where it is shown as it was written. The language has no regular expressions, and the suggestion of a near word looks at words of at most 64 characters. Nothing but a query or diagnostics comes out: the public functions never throw | `DamqlLexerTest`, `DamqlParserTest`, `DamqlLimitsTest` (text of a megabyte made of nothing but opening parentheses, and the like), `DamqlMessagesTest`; the fixtures of `api/conformance/damql`; fuzz targets `DamqlLexerFuzzTest` and `DamqlParserFuzzTest`, each fuzzed for a minute in every `slowCheck`. The parser target reads without the net of the public functions, so a fault of the reader shows, and reads each text once more with parameters given |
| The parameters of a query | The application, and through it its users | A parameter is a value under a name that is an identifier. It is handed over next to the text and is never made part of it, at any point. `toString` of the parameters gives their names only, and their names are a set that cannot be changed, also not through a cast. **What bounds the work:** the check of the parameters that a query uses ends with the hundredth diagnostic, and for a parameter that was not given it looks for a near name among the first 100 names that were given. So the work of a check is bounded by the text and does not grow with the number of parameters. **What does not exist:** a limit on how many parameters there are, or on how large their values are. How much a caller can send at all will be the limit on the body of a request, which comes with the server. Until then the parameters come from the application itself | `QueryParamsTest`; `QueryValidationTest` (the work is counted, not timed: a thousand uses of parameters that were not given, a thousand names that were); `DamqlParserTest` (a value that looks like DamQL, as a parameter and as a value of a query built in Kotlin); `DamqlParserFuzzTest` |
| A query built in Kotlin | The application | The model refuses what could not be written as text: a text with half of a surrogate pair, an object as a literal, an operator with the wrong number of arguments, a name of a function or a parameter that is no identifier, an expression deeper than 128 levels, an aggregate with an argument deeper than 127. Its lists are copies that cannot be changed. So every query that exists can be printed and read back as the same query, which is how a query built in Kotlin will reach a server. `validate` holds it to the same limits as text. The builders refuse what would be built as another query than the one that was written: a comparison of the result of `and` or `or`, which is what forgotten parentheses make, and a group column of `summarize { }` that was not handed to `by(…)` | `QueryModelTest`, `QueryValidationTest`, `QueryPrinterTest`, `QueryDslTest`, `QueryRoundTripTest` (generated queries, and the deepest ones a limit allows) |
| The messages of diagnostics, and a query that is printed | Whoever reads a log or an error | A message names a word, a function, a field, a column or a parameter it found, cut to 40 characters and without line breaks or direction marks. It never repeats the inside of a text, a number or a time, nor the value of a parameter. `toString` of a query and of every part of one, a column and the name of a field among them, prints no value, and prints a name as the text of a query writes it: a line break, a control character or a direction mark in it is an escape. So a name that came from a query text cannot forge a line of a log | `DamqlMessagesTest`, `QueryValidationTest`, `QueryPrinterTest` |
| Running a query (`query`, `find`, `explain`, `deleteWhere`, `describe`) | Whoever can hand a lake a query: the application, a person at a query box, later a caller of a server | **Before a record is read** the lake reads the text and makes every check: a text that is no query, a parameter that was not given, a query with no source or the wrong one, a time zone that the lake does not know or that differs from the one in the text, and a unit of `bucket` that it does not take are refused with `invalid_query` and all their diagnostics. Nothing is run halfway. **While it runs** a query is held to four limits, set when the lake is opened: the rows it reads (10 000 000; at most 10^12), the rows it gives (10 000; at most 1 000 000), the data it holds at one time in a `sort`, a `distinct`, the groups of a `summarize` and its result (64 MiB; at most 1 GiB) and the time it takes (30 seconds; at most 1 hour). Going beyond one ends the query with `limit_exceeded`, and it gives nothing: no result is cut off. **The data a sort holds includes its keys** (0.1.8): a key that is worked out for a row, and is no field of it, counts as the bytes of its JSON for as long as the sort holds the row, also in a sort with a limit behind it, and (0.1.11) every key counts 16 bytes for the place it is kept in. **What a query makes is counted before it is made** (0.1.11): the texts that functions make for the row the query is at, the copies that a `distinct`, a `summarize` and a `countDistinct` need, and what is the same for every row and made before the first is read, all together with what is held. **The time is looked at by work, not by rows** (0.1.8): everything a run does adds to one count (a row read, a row that comes into a stage, a character that a text function reads, a step of `like`, an item of a list, a comparison of a `sort` or a `distinct`, a column that an `extend` sets, and since 0.1.10 measuring what is held: the value that an aggregate takes, the keys a `sort` works out, a row that a `sort` or the result takes; since 0.1.11 column by column, and the items of every list that a hint on `_id` is made from), and after every 65 536 units the lake looks at its clock and at its caller. That holds inside one row, and while the lake works out what is the same for every row, before the first is read. So a query that is written to be slow on few rows, or on none, is held to its time like one that reads many. A caller that gives up ends its query at the next such look. An `extend` copies what its row had once, whatever the number of its columns. A result carries at most 100 warnings. **Every function is pure:** none reads a file, the network, the environment or a clock, apart from `now()`, which is one reading of the lake's clock for the whole run. **No value fails a query:** an operator or a function that is given a value of the wrong kind gives null or false, a number that no value can hold is null, and a path into nothing is missing. **Texts cannot be made to cost more than their length:** there are no regular expressions; `contains`, `startsWith` and `endsWith` search without ever going back in the text; a pattern of `like` is at most 256 characters, also when it comes from a parameter or a field; and a text that `concat` makes is held to the limit on memory, in bytes of UTF-8, so that stage after stage cannot double one without end. **A query sees one moment** of the lake, whatever is written while it runs. `deleteWhere` finds its records within the same limits before it deletes one, and refuses a condition that is true without looking at a record. `describe` lists at most 1000 fields, stops at the limits, which it looks at by the fields it counts as well as by the records it reads, and says that it did | `EvaluatorTest` (every operator and function, with values of the wrong kind, null and missing; the text and the pattern that make a naive search slow; the pattern that is too long), `QueryRunTest`, `QueryLimitsRunTest` (each limit exceeded; the data by the rows and by the keys of a sort; the time by rows, inside a few rows, before a row is read, by the comparisons of a sort, by the columns of an `extend`, by the values that aggregates take, by measuring what a sort and a result hold, by the columns of one row, and by the lists of ids that a hint is made from; the texts made for one row and before the first; the row that is too large and not measured to its end; the places of the keys of a sort; the copy of a list; the text that doubles, measured in bytes; the call that is cancelled inside a row; the hundred warnings), `ExplainTest`, `DeleteWhereAndDescribeTest`, `QueryPropertiesTest` and its long run (generated queries and data against filtering and sorting by hand, with and without what answers sooner, and as text), the query cases of `LakePileContract`, the fixtures of `api/conformance/damql` that run a query, and the fuzz target `DamqlRunFuzzTest`, fuzzed for a minute in every `slowCheck`. The long runs of 0.1.8, thirty minutes each: `DamqlRunFuzzTest` (3.4 million runs), `DamqlLexerFuzzTest` (88.7 million), `DamqlParserFuzzTest` (2.1 million) and `PileRecordJsonFuzzTest` (110.5 million); none had a finding |
| The time zone of a query or of a condition of `deleteWhere` (`set timeZone = "…"` in text, `timeZone` in Kotlin, 0.1.9; `timeZone` as a value next to a text or a condition, 0.1.10) | Whoever can hand a lake a query; the zone itself often comes from a user's settings or device | **A zone held as a value needs no place in a text:** `query`, `explain`, `find` and `deleteWhere` take it next to the text, and a query built in Kotlin has it as a property. Nothing in it is read as a part of the query. An application that writes it into the `set` line by joining strings gives whoever chose it the rest of the query (`UTC" from secrets //`); the guide says never to do that, and shows the argument. A zone next to a text that sets another is refused (`conflicting_time_zone`), so neither wins without a word. The text of a zone is never handed to the date library to be read. It is looked up in a list: `UTC`, and the names that the zone database of the device lists. Only a name that is on the list is turned into a zone, so an offset, an abbreviation or any other form that the library or the platform would accept is no time zone here, and the same text is a zone or is none whatever the library does with texts. A name that is not on the list is refused before a record is read (`unknown_time_zone`). The message repeats it cut to 40 characters and cleaned, as it repeats any name. The nearest known name is looked for only for a text of at most 64 characters, among some six hundred names, so the work of the refusal does not grow with the text. A text of four characters or fewer gets a near name only when the letter case alone differs, so that nobody is sent to a zone hours away. The length of a zone in a text is bounded by the limit on the text of a query; one that is handed over as a value has no limit of its own, and costs one look into the list | `QueryToRunTest` (a misspelled name, another letter case, offsets, abbreviations, the empty text, a name of 520 characters; as a value next to a text: a quotation mark and a query after it, half of a surrogate pair, 100 000 characters, a zone that differs from the one in the text), `CalendarTest` (what is a zone and what is not, a text of 10 000 characters), `QueryRunTest`, `LakePileContract` (the zone as a value through every call), the cases of `run-time-zones.json` that are refused, the seeds of `DamqlRunFuzzTest` with zones, and that target handing its text over as a zone |
| The calendar: a time without a zone, `bucket`, `year`, `month`, `day`, `weekday`, `hour` (0.1.9) | Whoever can hand a lake a query; the times come from records | Everything is worked out by kotlinx-datetime, in one file (`Calendar.kt`), with the rules of the device's zone database. **No date fails a query:** a time that the clock of the zone skips is moved forward, one it shows twice is the earlier, and a moment outside the years 0000 to 9999 is null. What the library refuses comes back as null and never as an exception. **The unit of `bucket` is part of the query and never data:** it is written as a duration, checked before a record is read (`invalid_unit`: no duration, zero, several days, weeks, months or years, or longer than 64 bits of milliseconds hold), and cannot come from a parameter or a field. Each of these functions does a fixed amount of work for a row | `CalendarTest` (both clock changes of 2026 in `Europe/Warsaw` and `America/New_York`, a day without a midnight, the ends of the years, what is no time; on the JVM and on the iOS simulator), `QueryToRunTest` (every unit that is refused), the 40 cases of `run-time-zones.json`, whose rows were worked out with the calendar of another language |
| The rows of a `summarize` (0.1.9) | Whoever can hand a lake a query; the values come from records | **The groups are held to the limit on memory.** A group counts as the bytes of the JSON of its values and 64 bytes more, each of its aggregates as 32 bytes, and what an aggregate holds as its JSON: one value for `min`, `max`, `first`, `last`, `argMax` and `argMin`, and every different value for `countDistinct`, each with 64 bytes more. A `distinct` counts the same 64 bytes for each row it remembers; before 0.1.9 it counted the values alone, a byte or two for something that takes a hundred times as much to hold. A group is let go of when its row is handed on. **The work is counted:** a row that comes into the stage by the parts of its expressions, the values it is grouped by and those `countDistinct` counts by the length of a text, the comparisons of `min`, `max`, `argMax` and `argMin`, and (0.1.10) the bytes of every value that `min`, `max`, `first`, `last`, `argMax` and `argMin` take to hold. Until 0.1.10 they read such a value uncounted, so sixty times `last(:p)` with a long text ran for twenty seconds under a limit of one. **A sum is exact or says that it is not:** whole numbers are added in 128 bits, which no number of rows a lake can read fills, and a total outside 64 bits is null with the warning `sum_too_large`. It is never made approximate without a word, and it fails no query, so one record with a huge number cannot end every `summarize` over its collection | `SummarizeTest` (the limit by each thing that counts, on its own: the groups, their values, their aggregates, what each aggregate holds, the values of `countDistinct`, a `distinct`; that a group is let go of; the sums at the edges of 64 bits; the warnings and their order), `QueryLimitsRunTest` (the time by each thing that counts as work, on its own), `AggregatesTest` (two halves merged against the whole; the sum in any order), `QueryPropertiesTest` (generated data against grouping and adding up by hand), the 20 cases of `run-summarize.json`, `LakePileContract` |
| What a run reports: a result, an explanation, a warning, a failure | Whoever reads a log or an error | `toString` of a result gives its numbers of columns and rows, of an explanation the kinds of its steps with their counts, of what `describe` gives the numbers of records and fields. None prints a value or a field name. The text of an explanation shows a literal that stands in the query, a parameter by its name only, and of the records nothing but counts. A warning and a failure name a comparison as the query prints it without its values, and the warning for a sum that is too large names its column and a number of groups, and no value | `ExplainTest` (a parameter and a record with words that must not appear), `QueryRunTest`, `DeleteWhereAndDescribeTest` |
| The fixture files of `api/conformance` | This repository | The build turns them into a Kotlin source for the tests. The source is plain ASCII, so no encoding and no character of a file can change what it declares | `ConformanceFixturesTest` in `build-logic` |
| The sources and documents of this repository | Whoever commits to it | A reviewer reads a file as it is shown, as a person reads a query. `./gradlew check` fails when a file of the repository holds a line separator or a mark that changes the direction of text as the character itself (`checkDirectionMarks`); it is written as an escape, or named. Everything is looked at but what a build or an editor makes, the files that `.gitattributes` calls binary (the fuzz inputs among them, which are exact bytes), `.gitignore` and `.gitattributes` themselves, and the directories that `.gitignore` names for a lake | `DirectionMarksTest` in `build-logic`. The check was seen failing on the nine such characters that five files of 0.1.5 held |

What holds, and where it stops:

- **Failure is closed.** A text with a fault gives no query. A text that reads as a query and
  fails a check (a function that does not exist, a parameter that was not given) gives the
  query together with its diagnostics, so that an editor can go on working with it. Whoever
  uses the query looks at the diagnostics first. A lake checks every query again before it
  runs it, and runs none that has an error. A query that goes beyond a limit gives nothing.
- **The limit on memory counts data, not memory.** A row is counted as the bytes of its JSON,
  and so is a key that a sort works out for it. What a runtime needs to hold them is several
  times as much, so the default of 64 MiB can stand for a few hundred megabytes of heap. Not
  counted is what an operator needs for a moment while it works: `like` copies its text into
  code points of four bytes each, and an operator that sets case aside makes a copy of its two
  texts. The texts that `upper` and `lower` give are counted since 0.1.11. The
  statistics of a result have an entry for each comparison of the query and each pair of kinds
  it met, and are bounded by the length of the query text alone. The 64 bytes that a group of a
  `summarize`, a row a `distinct` remembers and a value of `countDistinct` count for, besides
  their data, stand for what a runtime needs to keep one more small thing in a table; they are
  an estimate, on the low side for the JVM.
- **Many values with one hash make a `summarize`, a `distinct` and `countDistinct` slow, and the
  limit on time ends them.** They find a group or a value in a hash table. Whoever chooses the
  values of the records can choose many that hash alike, and then each row costs a walk past
  the ones before it. That walk is not counted as work. The rows that come into the stage are, so the
  lake still looks at its clock every few hundred rows, and such a query ends when its time is
  up; it does not run on.
- **A sum of fractional numbers is approximate, and depends on the order of its rows in its
  last digits.** The specification says so (§6.3). A sum of whole numbers does not.
- **A null sum with a warning can be taken for "no data"** by a caller that never looks at the
  warnings of a result. The alternative was a query that fails for what one record holds.
- **A query can overrun its time by one operation on one text, or by one pass over one value or one row.** The lake looks at its clock,
  and at whether its caller gave up, after every 65 536 units of work, wherever the run is
  (0.1.8). `like` counts its steps from inside its loop. Every other operation on a text counts
  the length of the text before it starts and is not interrupted: a search, a change of case, a
  join, a comparison. A row is measured column by column, each column is counted as work before
  the next is measured, and measuring stops when the row goes beyond the limit on memory
  (0.1.11). Telling a row from the ones before it, in a `distinct` or a `summarize`, is one pass
  over its values, which are counted first and are no larger than that limit together. So the
  overrun is one pass over the longest text, the largest value or the largest row a query has in
  hand. The limit on a record bounds it for what is stored (1 MiB), the limit on memory for what
  a query makes (64 MiB), and nothing yet for the value of a parameter. Until 0.1.10 this file
  said that the limit on memory bounds the measuring of a row. It did not: a row of 8 000 columns
  with a text of a megabyte each was read in full, for 15 seconds under a limit of one. A
  comparison of two lists or two objects is not counted by its size: the lake looks at its
  clock after each.
- **Not timed: what happens before and after the run.** Reading and checking the text of a
  query, which the limits on a query as it is written bound. What storage does before it hands
  over its first row: the lake in memory sorts a collection by arrival for the first query
  after a write, which takes a tenth of a second or two for 300 000 records. And the deleting
  that follows the search of a `deleteWhere`.
- **`deleteWhere` deletes by id, and a write in between can be lost.** A record that the search
  found is deleted also when another caller wrote it again before the delete, with whatever it
  holds by then (owner, 2026-12-10; `docs/adr/0014`). An application that must not lose such a
  write does not delete by a condition while it writes the same records.
- **A slip in a condition of `deleteWhere` can delete more than was meant, and the ones a lake can be
  certain of are refused before anything is deleted:** a condition that is true without looking at a
  record; since 0.1.11 also a parameter that was handed over and is not used, a text in place of the
  field of `exists`, a block of Kotlin that leaves out one of its conditions, and a comparison of a
  comparison (`docs/adr/0017`). Not found are a condition that happens to hold for every record
  (`_id == _id`), a misspelled field in a `!=`, and a field or a function alone on a line of a block.
- **A time without a zone in a condition of `deleteWhere` is read in UTC when no zone is handed
  over.** `_createdAt < @2026-01-01` then also deletes what was made in the first hours of the
  new year on a clock ahead of UTC. The specification (§8.6), the KDoc and the guide say so, and
  show the argument that names the zone (owner, 2026-12-15; `docs/adr/0016`).
- **A large list in a parameter is looked through for every row.** `in` and `has` cost the
  length of their list. Nothing bounds that but the limit on time, and the size of what a caller
  can hand over, which comes with the server.
- **Not covered: how many queries run at once.** The limits are those of one query. A server
  will bound the queries of a client (P09).
- **What a query makes is counted with what it holds** (0.1.11; `docs/adr/0017`). Until 0.1.10
  only what a step held was counted, and short queries within every default limit filled a heap
  of 1 GB: one over a single record of 100 characters, one over an empty collection. The rule is
  now that nothing is made, copied or measured before it is counted. What stays uncounted is what
  one operation makes on its way and lets go of before it answers: the lower case of two texts,
  four bytes for each character of a text and of a pattern in `like`. The bytes are those of JSON;
  a runtime needs several times as much to hold the same data.
- **Not covered: the memory of the lake in memory.** It keeps its records sorted by arrival for
  the queries that ask, next to the records themselves. That is the engine's own, and outside
  the limit on what a query holds. It also keeps a mark of every record that was deleted, until
  the collection is dropped: some two hundred bytes each, and nothing bounds their number. They
  are no part of what it sorts (0.1.11), so they cost a query little.
- **Searching a text is fast by how it is written, and no test times it.** `contains` never
  goes back in the text it searches. The tests hold it to the right answers on the texts that
  make a naive search slow; they measure no time, because no test here does.
- **Upper and lower case are the runtime's.** A letter that Unicode added lately can keep its
  case on an older runtime, so `lower`, `upper` and the operators that set case aside can differ
  between runtimes for such a letter. Texts are not normalised: a letter written as one
  character and the same letter written with a separate accent are two texts.
- **The order of the records that reach a lake in one millisecond is that of their ids.** The
  ids a lake makes have random bits behind their time, so records added one after the other
  within a millisecond do not come back in the order they were added, unless the query sorts.
- **Not covered: the stack of a small thread.** At the hard maximum the reader goes 256 steps
  deep, and every walk over a query 128. The tests at the maximum pass on the JVM and on the
  iOS simulator. Nothing has measured them on a thread with a small stack on a device.
- **A name is not a secret.** A diagnostic repeats the names it found. A text that somebody
  forgot to put in quotes is read as a name, and is repeated like one.
- **A query printed with its values in place holds its values.** `toDamql(inlineLiterals = true)`
  is for showing a query to a person, and whoever calls it decides where the text goes. The
  default print, and `toString`, hold none.
- **Trusted input: the zone database of the device.** Which names are time zones, and when the
  clocks change in each, comes from the system the lake runs on: the Java runtime on the JVM
  and on Android, the system's own files on iOS. LakePile ships none and checks none. Two
  devices whose databases differ in age can disagree about a date that lies after the older
  one was made, and about which names exist, so the same query can be refused on one device
  and run on another. For dates in the past they agree. A device with a database that somebody
  tampered with gets wrong days and weeks, and nothing worse: the database decides no access.
- **Reading a text does not check its time zone.** `DamQL.parse` and `validate` take any text as
  a time zone, because the module they are in has no zone database. A lake checks it before it
  runs the query. An editor that only reads a text therefore does not mark a zone that no lake
  knows.
- **The words of the language are ASCII.** The reader never asks the runtime what a letter is,
  so it reads a text the same way on every runtime and in every locale.
- **One difference between runtimes.** A fractional number written in place has the digits the
  runtime gives (ADR 0005), so the text of a query printed with its values in place can differ
  between runtimes for a few numbers. The text with its values lifted out holds no number.
- **Not covered: characters that cannot be seen or that look like others.** A space of no
  width, or a letter of another script that looks like a Latin one, can stand as itself in a
  text literal and in a quoted name. Such a character does not change the order in which a
  line is shown, and outside a literal, a quoted name and a comment it is refused like every
  character outside ASCII.
- **Not covered: how many parameters there are and how large they are.** The table says what
  bounds the work of the checks. A limit on what a caller can send comes with the server.
- **The long fuzzing run** of the targets of DamQL was made for 0.1.8 (the table has the
  numbers). What 0.1.9 added to the run of a query, `summarize`, the calendar and the time zone,
  has been fuzzed for the minute of `slowCheck` only. The owner decides whether `DamqlRunFuzzTest`
  gets another thirty minutes. The same holds for what 0.1.10 changed, what counts as work and the
  time zone as a value, and for what 0.1.11 changed: what is made for a row and what is counted of it,
  and the columns that a query can be refused for.

## The build and its dependencies, as of 0.1.5

What T10's one existing control does, and where it stops:

- **What is checked.** Every artifact Gradle resolves for the root build (plugins, the Kotlin
  compiler and the Kotlin/Native toolchain, test libraries) must match its SHA-256 checksum in
  `gradle/verification-metadata.xml`, or the build fails. The Gradle distribution itself is
  pinned by `distributionSha256Sum` in the wrapper properties.
- **Trust on first use.** A checksum records what was downloaded on the day it was written. It
  shows that an artifact has not changed since; it does not show that it was good then. Gradle's
  signature verification is not switched on.
- **The other hosts' toolchains.** The Kotlin/Native toolchains for the hosts a machine does not
  run on are fetched by `updateVerificationMetadata` to be hashed. A checksum is written down
  only after the artifact's OpenPGP signature has been checked, against the key recorded in
  `gradle/verification-signers.txt`. The check fails closed: an artifact with a recorded signer
  is refused when it has no signature, when a signature cannot be fetched, when the signature is
  wrong for the bytes, and when it was made by another key (tests in `OtherHostArtifactsTest`).
  The first signature seen for an artifact sets the key, so this too is trust on first use: it
  detects a later version signed by a different key, not a wrong key on the first day. An
  artifact that has no signature and no recorded signer is added with its checksum alone, and a
  warning.
- **Trusted input: the key servers.** The public key a signature is checked with is fetched by
  its id from a public key server (`keyserver.ubuntu.com`, then `keys.openpgp.org`), over HTTPS.
  On the first day the key server is trusted together with the repository: whoever controls both
  can supply an artifact, a signature and a matching key. Once a signer is recorded, the key
  ring the server returns must have a primary key with the recorded fingerprint. That is weaker
  than it sounds, because of the next point: whoever controls both the repository and the key
  server's answer could add a key of their own to the publisher's public key ring, and sign
  with that.
- **Not covered: whether the signing key is still good.** The check takes any key of the
  returned key ring that has the signature's key id, and records the fingerprint of the ring's
  primary key. It does not check that the signing key is bound to that primary key, nor whether
  either was revoked or has expired. So a recorded fingerprint says which key ring a signature's
  key came with, and not more. Found by the review of 0.1.0 and left for later by the owner
  (2026-12-02).
- **Trusted input: the Java 17 of the second test run.** `slowCheck` runs the library tests
  again on a Java 17 that is already installed on the machine. The build downloads none: it has
  no repository for Java toolchains, and a machine without a Java 17 skips the run and says so.
- **Trusted input: the Java that runs Gradle.** `gradle/gradle-daemon-jvm.properties` asks for
  Java 25. On a machine that has none, Gradle downloads one by itself from the addresses in that
  file (the foojay Disco API, which redirects to a vendor's download), before any build script
  runs. No checksum of ours covers that download: dependency verification does not see it, and
  it is the program that would do the verifying. Install a JDK 25 from a source you trust
  before the first build, and Gradle downloads nothing. The same holds for the copy of the file
  in `lakepile-android/`.
- **Test-only dependencies.** 0.1.2 ran its property tests on `kotest-property`, which brought
  about sixty artifacts of its own onto the test classpath (among them a terminal library, an
  XML library and JNA). 0.1.3 runs them on a runner of its own in `lakepile-testkit` (ADR 0006).
  Those artifacts are gone from the build, and their 55 components from the verification
  metadata.
- **kotlinx-datetime 0.8.0, since 0.1.9.** The one runtime dependency this version adds, to
  `lakepile` only. By the admission rule: it has artifacts for every target (JVM, iOS on a
  device and on the simulator); its licence is Apache-2.0; JetBrains maintains it, and its
  newest release is the one used; a search on 2026-12-14 found no advisory against it. Forty lines of own
  code would not do: the rules of the time zones, with their history and their changes, are
  the zone database, and reading it rightly on each platform is what the library is. It has no
  1.0 yet, so what the engine uses of it is in one file, no type of it is in a public
  declaration, and `checkModuleRules` keeps it to `lakepile` (`engine`). Its checksums for all
  three targets are in the verification metadata. It brought no other new artifact: the
  metadata of an older kotlinx-serialization that it names is recorded, and the build resolves
  the version it already had.
- **The compiler plugin of kotlinx.serialization, since 0.1.12.** It is part of Kotlin, in its version
  and under its licence, and writes the serializers of the classes in the tests and in the guide.
  Nothing of it is in a published library. Its two artifacts are in the verification metadata.
- **Not covered: what Kotlin/Native downloads itself.** The Kotlin/Native compiler fetches its
  own dependencies (LLVM, system roots) into `~/.konan` outside Gradle's dependency resolution.
  Dependency verification does not see them.
- **Not covered: the `lakepile-android` build.** It is a separate Gradle build and has no
  verification metadata of its own yet.
- **Not covered: a compromised developer machine**, or a dependency that is malicious as
  published.
