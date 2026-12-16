# Data model

This is the normative description of what a record is, as built. Where it and the code differ,
one of them has a bug. It covers values, their order, their JSON form, records, operations,
version stamps, and the limits on what a lake accepts.

Status: version 0.1.11. Everything here can still change between `0.x` versions.

## 1. Values

The content of a record is a tree of values. There are eight kinds, and no others.

| Kind | Holds | Notes |
|---|---|---|
| `Null` | nothing | A field holding `Null` is present. A field that is absent is *missing*, which is not a value |
| `Bool` | `true` or `false` | |
| `Int` | a whole number, 64 bits with a sign | |
| `Float` | a 64-bit IEEE 754 number | NaN and the two infinities are not values. `-0.0` is a value, distinct from `0.0` in equality and equal to it in order |
| `Text` | a string | Must be writable as UTF-8: half of a surrogate pair is refused when the value enters a lake |
| `Time` | a point in time, in whole milliseconds | From `0000-01-01T00:00:00.000Z` to `9999-12-31T23:59:59.999Z`. Anything finer than a millisecond is cut off (towards the earlier millisecond), not rounded |
| `List` | values, in order | |
| `Object` | fields: a name and a value each | The order of the fields is kept. It is not part of equality |

Rules that hold for every value, wherever it comes from:

- A value is immutable. A `List` and an `Object` copy what they are made from, and the items and
  fields they hand out cannot be changed: not through a cast, and not from Java.
- No value is nested more than **128** levels deep. A scalar has depth 0; a list or an object
  has the depth of its deepest item plus one. Making a deeper value fails with `limit_exceeded`.
- Making a `Float` from NaN or an infinity, or a `Time` outside its range, fails with
  `invalid_argument`.
- `Int` and `Float` are different kinds: `Int(1)` does not equal `Float(1.0)`.
- Two objects are equal when they have the same field names with equal values, in any order.

## 2. Order

One total order covers all values and the missing field. It is what sorting and grouping use.

`missing < Null < Bool < number < Time < Text < List < Object`

| Kind | Order within the kind |
|---|---|
| `Bool` | `false` before `true` |
| number | `Int` and `Float` together, by exact mathematical value. No conversion that could round is used: `Int(9007199254740993)` is greater than `Float(9007199254740992.0)`. `0.0` and `-0.0` compare as equal, and so do `Int(1)` and `Float(1.0)` |
| `Time` | earlier first |
| `Text` | by Unicode code point (not by UTF-16 unit); a text that is the start of another comes first |
| `List` | item by item; when all shared items compare as equal, the shorter list comes first |
| `Object` | the fields of each are sorted by name (by code point); then pair by pair, name first and value second; when all shared pairs compare as equal, the object with fewer fields comes first |

Two values can compare as equal without being equal.

## 3. JSON

JSON is the form in which values travel: export and import, and the HTTP API.

| Value | JSON |
|---|---|
| `Null`, `Bool`, `Text` | `null`, `true` / `false`, a string |
| `Int` | a number with no fraction and no exponent |
| `Float` | a number with a fraction or an exponent. A whole one is written with `.0` |
| `Time` | `{"@time":"2026-11-22T10:00:00.000Z"}` |
| `List`, `Object` | an array, an object |

### Writing

- The text is compact and on one line: no space or line break outside strings.
- In a string, `"`, `\`, line feed, carriage return and tab are written as `\"`, `\\`, `\n`,
  `\r`, `\t`; every other character below U+0020, and half of a surrogate pair, as `\uXXXX`
  with lowercase hex digits. Everything else is written as it is.
- A `Float` is written so that it reads back as exactly the same number, with a fraction, and
  with an exponent when it is large or small (`1.0E300`). The digits are the ones the runtime
  gives (Kotlin's `Double.toString`). Most runtimes give the shortest text that reads back as
  the number; some give a longer one for a few numbers: Java before version 19 writes `2.0E23`
  as `1.9999999999999998E23`. The number is the same on every runtime. Its text, and with it
  the size of a record as §7 measures it, can differ by a few bytes (ADR 0005).
- A `Time` is written in UTC with exactly three fraction digits.
- **The key escape.** A field named `@time` or `@end`, and any field whose name starts with
  `@@`, is written with one more `@` in front: `@@time`, `@@end`, `@@@x`. Every other name is
  written as it is, including names that start with one `@`.
- **Plain output** writes a `Time` as a bare string, `"2026-11-22T10:00:00.000Z"`, and is
  otherwise the same. It is for readers that only display. It does not read back as a `Time`.

### Reading

The reader accepts JSON as RFC 8259 defines it, and in addition:

- A number with no fraction and no exponent is an `Int`. Outside 64 bits it is refused; it is
  not turned into a `Float`. `-0` is `Int(0)`.
- Any other number is a `Float`. One too large for 64 bits (`1e999`) is refused.
- An object whose only key is `@time`, with a string that is an RFC 3339 time, is a `Time`.
  An object in which `@time` stands next to other keys, or has any other value, is refused, and
  the failure names the escape.
- A key that starts with `@@` stands for the same key with one `@` less.
- The key `@end` as written is refused inside a value. It marks the last line of a stream of
  records.
- An object with the same key twice is refused. The comparison is made after the escape is removed.
- A string with half of a surrogate pair, written directly or as `\uXXXX`, is refused.
- Text nested more than 128 levels deep is refused with `limit_exceeded`, and so is a number
  written with more than 1024 characters.
- A kotlinx.serialization `JsonElement` is read by the same rules. One nested more than 128
  levels deep is refused with `limit_exceeded` before anything walks it.
- Given as bytes, the text must be valid UTF-8. Bytes that are not (a cut-off sequence, an
  overlong form, an encoded surrogate, a value above U+10FFFF) are refused. Nothing is replaced.
- A byte order mark, a comment, a trailing comma, a single-quoted string, `NaN`, `Infinity`, a
  leading `+` or a leading zero is refused, as is any text after the value.

Every refusal is `invalid_argument` unless stated. No message repeats any of the text read; it
gives the position of the fault as a character number counted from 1: where a key stands the
second time, where a number, a string or an object with `@time` starts. Two refusals have no
position, because there is no text yet: bytes that are not UTF-8, and a `JsonElement` that is
nested too deep.

### RFC 3339 times

Accepted: `YYYY-MM-DD`, `T`, `HH:MM:SS`, an optional fraction of one to nine digits, and `Z` or
an offset `+HH:MM` / `-HH:MM`. `T` and `Z` are upper case. The date must exist (no 30 February,
29 February only in a leap year), the hour is at most 23, minute and second at most 59 (a leap
second is not accepted), and the resulting time must lie in the range of `Time`. Digits beyond
the third of the fraction are cut off.

## 4. Records

A record is:

| Field | Type | Set by |
|---|---|---|
| `id` | text | the caller, or the lake when the caller gives none |
| `data` | `Object` | the caller |
| `createdAt` | time | the caller, or the lake when the caller gives none: when the data was made, at its source |
| `ingestedAt` | time | the lake, each copy for itself: when this lake first stored the record |
| `updatedAt` | time | the lake that wrote this version: when the version was written |
| `version` | version stamp (§6) | the lake that wrote this version |
| `deleted` | `true` or `false` | the lake. `true` only on a record read with deleted ones asked for |

The three times, each in whole milliseconds (ADR 0008):

- **`createdAt`** says when the data was made. `add`, `insert` and `put` may give it. A time
  that is given is cut to whole milliseconds, and it is refused with `invalid_argument` when it
  is more than `aheadOfClock` (§7) ahead of the lake's wall clock. When a write gives none, a
  new record gets the lake's wall clock at that write, and an existing record keeps the
  `createdAt` it has. A `put` that gives one replaces it. `patch` and `delete` never change it.
  There is no bound on how old it may be, within the years 0000 to 9999.
- **`ingestedAt`** says when this copy of the lake first stored the record. Only the lake sets
  it: no write and no operation carries one, and it does not travel between copies of a lake.
  Every later version of the record keeps it, and so does the deletion that ends the record.
- **`updatedAt`** says when this version was written. It is the time in the version stamp.
- A record written again after it was deleted is a new record: it gets a new `createdAt` and a
  new `ingestedAt`.

Which clock gives what:

- The **wall clock** of a lake is the clock of its device, kept within 1970 and the end of the
  year 9999. It gives `createdAt` where a write gives none, so `createdAt` goes backwards when
  the device's clock does.
- The **lake's own clock** is the one that makes version stamps (§6): the wall clock, or the
  last time it handed out when the wall clock is behind that. It never goes backwards. It gives
  `updatedAt`, and it gives `ingestedAt`: to a record made by a write through the lake, the time
  of the first stamp of that write; to a record that `apply` brings, the time of the lake's own
  clock when the operations are applied.
- A write reads the wall clock once, whatever number of changes it makes. That one reading is
  the `createdAt` of its new records, the time a given `createdAt` is checked against, and what
  its version stamps are made from.
- So a record that is new, written without a `createdAt`, on a lake whose device clock runs
  forward, has the same time in all three. `ingestedAt` minus `createdAt` is how long the data
  took to reach this lake, as far as the two clocks agree.
- Nothing says that `createdAt` lies before `updatedAt` or `ingestedAt`: a write may give a
  `createdAt` up to `aheadOfClock` ahead, and the clock of a source may run ahead of the lake's.

Other rules:

- **An id the lake makes** is a UUID of version 7 (RFC 9562) in its usual text form. Its first
  48 bits are the lake's clock in milliseconds; its 74 random bits come from the platform's
  cryptographic random source. Ids made in the same millisecond are in no particular order.
- **Printing.** `toString` of a record, of a draft and of an operation gives the id, the times
  and the version, and the number of fields in place of the content. The id is cut to 40
  characters, and every character that could start a new line or change the direction of the
  text around it is shown as `?`: a control character (U+0000 to U+001F, U+007F to U+009F), a
  line or paragraph separator, a direction mark (U+202A to U+202E, U+2066 to U+2069) and each
  half of a surrogate pair, so a character outside the basic plane is shown as `??`. A failure
  message shows an id the same way.

### The JSON form of a record

One object, on one line, with the fields in this order:

```json
{"id":"0193582a-6b2e-7c4f-9d1a-3b5e8f2a6c7d","createdAt":"2026-11-22T10:00:00.000Z","ingestedAt":"2026-11-22T10:00:00.000Z","updatedAt":"2026-11-22T10:00:00.000Z","version":"0193582a6b2e-0000-0123456789abcdef","data":{"type":"run"}}
```

- `createdAt`, `ingestedAt` and `updatedAt` are bare RFC 3339 strings, written in UTC with three
  fraction digits. `version` is the text form of §6. `data` follows §3.
- `ingestedAt` is that of the lake the record was read from. It is there to be read; a lake that
  is handed the record again, as an operation, sets its own.
- A deleted record has `"deleted":true` before `data`, and its `data` is `{}`. Any other record
  leaves `deleted` out.
- Reading accepts the fields in any order and `"deleted":false`. It refuses a missing field
  (other than `deleted`), a field twice, a field of any other name, and a `data` that is not an
  object.

## 5. Operations

Every change to a lake is an operation on one record. There are two.

| Operation | Carries |
|---|---|
| `Put` | `collection`, `id`, `version`, `createdAt`, `updatedAt`, and the complete `data` of the new version |
| `Delete` | `collection`, `id`, `version`, `createdAt`, `updatedAt` |

An operation is what travels between copies of a lake, so it carries what is the same in every
copy. `ingestedAt` is not part of it. `updatedAt` of an operation is the time in its `version`.

- A `Put` always carries the whole record, never a difference. `patch` reads the record, applies
  a JSON merge patch (RFC 7396) and writes a `Put`. In a merge patch a field set to `null` is
  removed, so `patch` cannot store a `Null`; `put` can.
- A `Delete` is itself a version of the record, and is kept. Its `createdAt` is that of the
  record it deleted.
- **The rule between versions:** for one record, the operation with the larger `version` wins.
  An operation whose version is not larger than the stored one is dropped. The rule does not
  depend on the order of arrival, and applying an operation twice changes nothing.
- A `version` names one operation. Two different operations never have the same version.
- Operations committed together become visible together, or not at all.
- **Dropping a collection** is not an operation. It has no version and takes no part in the
  rule above: it removes the collection and every version in it, deletions included, from this
  copy of the lake, at once.

### Operations that arrive from outside

`LakePileAdmin.apply` takes operations that already have a version. Each passes the same checks
as any other write (§7), and these, each refused with `invalid_argument`, after which nothing of
the call is applied:

- `updatedAt` must be the time in the operation's `version`, to the millisecond.
- The `version` must not be more than `aheadOfClock` (§7) ahead of the lake's wall clock.
- `createdAt` must not be more than `aheadOfClock` ahead of the lake's wall clock.

The caller can switch the last two off by name (`acceptVersionsFromTheFuture`), to restore data
that a device with a wrong clock stamped. After applying, the lake's own clock is past every
version it applied. A record that the operations bring, and that this lake did not hold or held
only as a deletion, gets the lake's own clock at that moment as its `ingestedAt`; a record the
lake holds keeps the one it has.

## 6. Version stamps

A version stamp is the reading of a hybrid logical clock:

| Part | Size | Meaning |
|---|---|---|
| `milliseconds` | 48 bits, unsigned, at most 253402300799999 | wall-clock time, in milliseconds since 1970-01-01T00:00:00Z. The largest value is 9999-12-31T23:59:59.999Z, the last `Time` there is, so the time of a version is always a time a record can have (ADR 0007) |
| `counter` | 16 bits, unsigned | distinguishes stamps within one millisecond |
| `replica` | 64 bits, unsigned | the copy of the lake that made the stamp; random, fixed when the lake is created |

Order: by `milliseconds`, then `counter`, then `replica`, each as an unsigned number.

**Text form:** `mmmmmmmmmmmm-cccc-rrrrrrrrrrrrrrrr`: twelve, four and sixteen lowercase hex digits,
34 characters. The texts sort, as plain strings, in the order of the stamps. Reading accepts
exactly this form, and refuses `milliseconds` beyond their largest value.

**The clock.** For each stamp it hands out, with `wall` the wall clock (kept within 0 and the
largest value of `milliseconds`):

1. If `wall` is later than the last stamp's `milliseconds`: the stamp is (`wall`, 0).
2. Otherwise, if the counter is below 65535: (the last `milliseconds`, counter + 1).
3. Otherwise: (the last `milliseconds` + 1, 0). When the last `milliseconds` is already the
   largest value, there is no later stamp, and the clock fails with `conflict`.

When the clock is shown a stamp from another replica, it moves its last (`milliseconds`,
`counter`) up to that stamp's if those are later. So every stamp is larger than all the clock
handed out or was shown before.

## 7. What a lake accepts

Every value that enters a lake passes the same checks, through whichever way it comes.

| Check | Default limit | Hard maximum | Failure |
|---|---|---|---|
| A collection name: 1 to 128 characters from `A-Z a-z 0-9 _ . -`; the first is a letter or a digit; the last is not `.` | — | — | `invalid_argument` |
| A record id: not empty, and writable as UTF-8 | — | — | `invalid_argument` |
| The length of a record id, in bytes of UTF-8 (`idBytes`) | 256 | 1024 | `limit_exceeded` |
| The size of a record's `data` (`recordBytes`): the bytes of its JSON as §3 writes it (compact, not plain), as UTF-8 | 1 MiB | 16 MiB | `limit_exceeded` |
| The nesting depth of `data`, as §1 counts it (`nestingDepth`) | 64 | 127 | `limit_exceeded` |
| Text and field names in `data`: writable as UTF-8 | — | — | `invalid_argument` |
| The length of a field name, in bytes of UTF-8 (`keyBytes`) | 1024 | 4096 | `limit_exceeded` |
| The number of changes committed as one (`batchOperations`) | 100 000 | 1 000 000 | `limit_exceeded` |
| How far ahead of the wall clock a time from outside may be (`aheadOfClock`): the version of an applied operation, and a `createdAt` that a write or an operation gives | 5 minutes | 24 hours | `invalid_argument` |

- A limit is set when the lake is opened, between 1 (one second for `aheadOfClock`) and its hard
  maximum. A lake reports its limits.
- The hard maximum of `nestingDepth` is one level less than the 128 that any value can have. A
  row of a query that holds the whole content of a record as a column (`project d = _data`) is
  one level deeper than the content, and no query fails for what a record holds (DamQL §6.1).
- The size of a record is measured on its JSON, not on what it takes in a file, so that a
  client in any language can work it out, and so that it does not depend on how a lake keeps its
  records. Two runtimes can differ in it by the few bytes by which they differ in writing a
  fractional number (§3).
- A name starting with `_` belongs to LakePile. No application can use one: such a collection
  is not listed and is reached only from inside the library.
- **Lake names** follow the rule for collection names, and must not be a device name of Windows:
  `CON`, `PRN`, `AUX`, `NUL`, `COM1` to `COM9`, `LPT1` to `LPT9`, in any letter case, with or
  without an extension.
- A failure names the collection and the record id, the id as §4 prints it. It never repeats
  the content of a record, nor a field name.

## 8. What each write does with an id that exists

| Call | The id is free | The id is taken |
|---|---|---|
| `add` | creates the record, with an id from the lake | (the lake makes a new id) |
| `insert` | creates the record | the same content, and no `createdAt` given or the one the record has: nothing changes, the existing record is returned. Otherwise: `already_exists` |
| `put` | creates the record | replaces it; `ingestedAt` stays, and `createdAt` stays unless the `put` gives one |
| `patch` | `not_found` | merges the patch into it; `createdAt` and `ingestedAt` stay |
| `update` | `not_found`, and the function is not run | replaces its content by what the given function makes of it; `createdAt` and `ingestedAt` stay |
| `delete` | nothing changes; returns `false` | deletes it; returns `true` |

"Taken" means a record that is not deleted. `batch` and `putAll` make several of these changes
as one: if one of them fails, none happens. A batch takes changes only while its block runs:
once the block has ended, the batch and every collection taken from it fail with `conflict`.

**`update` reads and writes as one step.** A lake makes one write at a time, and `update` reads
the record, runs the function and stores what it gives while no other write can come in between.
So eight callers that each add 1 to the same counter five hundred times leave 4000. With `get`
and then `put`, two callers can read the same 5 and both write 6.

- The function is given the content, and gives the whole new content. What it gives passes the
  checks of §7. When it throws, or when a check refuses what it gives, nothing changes.
- It works out a value and does nothing else. It must not call the lake: it runs while the lake
  holds its writer. It may be run more than once: a lake on a server will read, run the function
  and write on the condition that the record still has the version it read, and start again when
  it has not.
- It is one step on one copy of a lake. It does not join changes made on two devices that each
  have a copy: of those, the larger version wins (§5).

## 9. What a collection holds

A lake asks for no schema. `describe` on a collection says what its records hold, by looking at
them:

| Part | Is |
|---|---|
| `collection` | the name of the collection |
| `records` | how many records were looked at |
| `complete` | whether that was every record, and every field, of the collection |
| `fields` | one entry for each field that was found |

An entry for a field:

| Part | Is |
|---|---|
| `path` | where the field is, as DamQL writes a path: `distanceKilometers`, `route.name` |
| `records` | in how many of the records the field is there |
| `kinds` | the kinds of value it holds, each with the number of records that hold one: `null`, `bool`, `int`, `float`, `text`, `time`, `list`, `object` |

- A field is one at the top of the content of a record, or one level below it, inside an object.
  Fields further down, and the items of a list, are not listed.
- The records are looked at as they are at one moment, in the order of arrival (DamQL §8,
  rule 11). The limits `rowsScanned` and `runTime` of DamQL §8.4 hold here too, but going beyond
  one is no failure: the lake stops looking, and `complete` is `false`. The time is looked at
  by the work done, as for a query: a record that is read, and each field that is counted.
- At most **1000** fields are listed, the first thousand that are met. When the records have
  more, `complete` is `false`.
- The entries are in the order of their paths, as §2 orders texts.
- It holds names and counts, and no value of any record. Its `toString` gives the numbers of
  records and of fields, and no name.
