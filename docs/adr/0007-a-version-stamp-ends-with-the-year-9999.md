# 0007. A version stamp ends with the year 9999

- **Status:** Accepted
- **Date:** 2026-12-06
- **Version:** 0.1.3

## Context

The design gives a version stamp 48 bits of milliseconds, which reach about the year 10889. A
`Time`, and the two times of a record, end with the year 9999. The lake makes the times of a
record from the stamp of its version.

The review of 0.1.2 applied one operation with a stamp between those two years, through
`LakePileAdmin.apply` with `acceptVersionsFromTheFuture`. It was accepted. From then on the
lake's clock stood past the year 9999, every record it tried to write got a time no record can
have, and `add`, `put`, `patch`, `delete` and `clear` all failed. In memory that lasts until the
lake is closed. With the clock saved on disk it would last for good.

## Decision

The milliseconds of a `HybridTimestamp` are at most 253402300799999, which is
9999-12-31T23:59:59.999Z. A stamp beyond that cannot be made: not in code, not read from text,
and so not handed to `apply`, with the switch or without. The wall clock of a lake is kept
within the same range, and a clock that stands at the last stamp fails with `conflict`.

## Consequences

- The time of a version is always a time a record can have. No check for it is needed anywhere
  else.
- The text form keeps its twelve hex digits; the largest is `e677d21fdbff`.
- `acceptVersionsFromTheFuture` can still move a lake's clock to the year 9999, on purpose. The
  lake then writes until the counter of the last millisecond is used up, and every record it
  writes carries that year. That is what the switch is named for.

## Alternatives considered

- **Check the stamp where operations are applied.** It closes the one door that was found, and
  leaves the stamp able to hold what a record cannot.
- **Let the times of a record reach as far as the stamp.** A time would then have five digits
  for its year, which RFC 3339 text does not have.
