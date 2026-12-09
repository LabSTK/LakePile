# 0008. A record has three times

- **Status:** Accepted (owner, 2026-12-06)
- **Date:** 2026-12-06
- **Version:** 0.1.4

## Context

The design gave a record two times, both set by the lake: `createdAt`, "when the record first
appeared in it", and `updatedAt`. A time of the application's own was to be a field of the
content.

The review of 0.1.2 showed that one field was doing two jobs. For a record written straight
into a lake, `createdAt` was the time the lake first saw it. For a record that came from
elsewhere, through `apply`, it was the time the record was made at its source, and nothing said
when it arrived here. The first lake also took both times from its version stamps, whose clock
never goes backwards, and not from the device's clock as the phase brief said. So after a change
arrived whose version was four minutes ahead, records added at 00:00, 00:01 and 00:03 all got
`createdAt` 00:04:00. And `apply` took the times an operation brought with it unchecked: one
with `createdAt` in 2031 and `updatedAt` in 2030 under a version of 2026 was stored, and the
next write moved its `updatedAt` back.

The owner decided that a record has three times, each with one job, and picked the three points
below that were open.

## Decision

| Time | Says | Set by | Travels to another copy of the lake |
|---|---|---|---|
| `createdAt` | when the data was made, at its source | the write, when it gives one; otherwise the lake, from the device's clock | yes |
| `ingestedAt` | when this lake first stored the record | each lake, for itself, from its own clock that never goes backwards | no |
| `updatedAt` | when this version was written | the lake that wrote the version: it is the time in the version stamp | yes |

1. **A write may give `createdAt`.** `add`, `insert` and `put` take one, and it is optional. It
   is cut to whole milliseconds and refused when it is more than `aheadOfClock` (five minutes)
   ahead of the lake's clock: data cannot have been made in the future. When a write gives none,
   a new record gets the device's clock as it is, and an existing record keeps what it has.
2. **`ingestedAt` belongs to the record, not to a version.** It is set when this lake first
   stores the record and kept through every later version. A record written again after it was
   deleted is a new record and gets a new one.
3. **`ingestedAt` is never taken from outside.** No write and no operation carries it. A copy
   of a lake that is restored from an export says when it was restored; `createdAt` and
   `updatedAt` come back as they were.

What follows from these:

- `updatedAt` of an operation is the time of its version. `apply` refuses an operation in which
  the two differ. A lake never writes such an operation.
- `apply` holds `createdAt` to the same five minutes as a version, and the same switch,
  `acceptVersionsFromTheFuture`, lifts both.
- The limit that was `versionAhead` is `aheadOfClock`: it bounds every time that comes from
  outside.
- A storage engine is told the time of each commit, and gives it to every record the commit
  brings that the engine does not hold already, or holds only as a deletion.
- A write reads the device's clock once. That reading is the `createdAt` of its new records and
  what its version stamps are made from, so a new record on a clock that runs forward has the
  same millisecond in all three times.
- `put` with a `createdAt` replaces the one the record has. `insert` of the same content is the
  same request only when it gives no `createdAt` or the one the record has.

## Consequences

- The difference between `ingestedAt` and `createdAt` is how long a record took to reach this
  lake. It is as good as the two clocks: it shows minutes and hours, not milliseconds. In a lake
  that only lives on one device it is zero unless the application gives `createdAt`.
- `createdAt` is what the writer says. It is not a time to trust for an audit; `ingestedAt` is
  the lake's own.
- `createdAt` no longer follows the order in which records arrive. The design sorts the files of
  a lake by it and skips files by it; the phases that build the files (P05, P06) have to decide
  what they sort by. `ingestedAt` follows the order of arrival and never goes backwards.
- A record has one more field in the public API and in its JSON form.
- A local cache of a remote lake holds records with its own `ingestedAt`, not the server's. The
  phase that builds the cache (P12) has to decide whether it shows the server's.
- The example in the guide stays as short as it was: giving `createdAt` is optional.

## Alternatives considered

- **Two times, as designed, with `createdAt` from the device's clock.** It leaves the record
  from elsewhere without a time of arrival, and nothing to measure a delay with.
- **Two times, both from the version stamps, as 0.1.2 built it.** Times never go backwards, at
  the price of a `createdAt` that can be minutes off and the same for many records.
- **`ingestedAt` for every version.** It would be almost the same as `updatedAt`.
- **`createdAt` only from the lake.** On a server it would be the time the request arrived, so
  the delay between a phone and a server could never be seen.
