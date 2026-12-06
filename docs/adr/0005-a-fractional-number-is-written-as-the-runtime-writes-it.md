# 0005. A fractional number is written as the runtime writes it

- **Status:** Accepted (owner, 2026-12-06)
- **Date:** 2026-12-06
- **Version:** 0.1.3

## Context

The specification of 0.1.2 said that a `Float` is written to JSON "in the shortest form that
reads back as the same number", and ADR 0002 said that a client in any language can work out
whether a record fits its size limit, because the size is measured on that JSON.

The text of a `Float` comes from Kotlin's `Double.toString`, which is the runtime's own. The
review of 0.1.2 measured it on two Java versions: the number 2e23 is written `2.0E23` on Java 25
and `1.9999999999999998E23` on Java 17. Java before version 19 does not always give the shortest
text. The libraries are compiled for JVM 11 and are used on Android, so they run on such
runtimes. Every test had only ever run on Java 25 and on the iOS simulator.

Both texts read back as exactly the same number, on every runtime.

## Decision

A `Float` is written as the runtime writes it. What LakePile promises is that the text reads
back as exactly the same number. It does not promise the same digits on every runtime.

The size of a record stays what ADR 0002 made it: the bytes of its JSON as this lake writes it.

## Consequences

- The same record can measure a few bytes more on one runtime than on another: up to about
  fifteen for a fractional number, and only for the few numbers the older runtimes write longer.
  A record within that distance of its limit can be accepted by one lake and refused by another.
- A client in another language can work out the size of a record closely, not exactly: it
  writes fractional numbers in its own way too.
- Tests and fixtures that compare JSON compare the values read from it, never the text of a
  fractional number.
- Nothing has to be written or kept correct to print numbers.

## Alternatives considered

- **A formatter of our own that gives the same text everywhere.** It removes the difference at
  its root. It is, by the reviewer's estimate, some 150 lines of number code that has to be right
  for every one of 2^64 inputs, on two platforms. Not now. It is looked at again with the wire format (P09), if the
  same bytes on every runtime turn out to matter there.
- **Count every fractional number as a fixed number of bytes when measuring a record.** The
  limit would be the same everywhere, and a record with many short numbers would measure far
  more than its JSON, which surprises more than a difference of a few bytes at the limit.
