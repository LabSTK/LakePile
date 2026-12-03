# 0002. The size of a record is measured on its JSON

- **Status:** Accepted (owner, 2026-12-03)
- **Date:** 2026-12-03
- **Version:** 0.1.2

## Context

The design limits the "encoded record size" to 1 MiB and expects every write to be checked
against it from the first version on. The encoding it has in mind is the binary one of the file
engine, which is built several phases later, and one of its details (how a time is tagged) is
only decided then. The first lake, in memory, has no encoding at all.

## Decision

The limit `recordBytes` is on the content of a record written as compact typed JSON, in bytes of
UTF-8: exactly what `PileValue.toJson()` returns. `docs/spec/data-model.md` §7 defines it.

## Consequences

- A client in any language can work out whether a record fits before sending it.
- The number is the same for a lake in memory, on disk and on a server, and does not change when
  the file engine arrives.
- It is not the size on disk. A record usually takes somewhat less in a file than the number
  that is checked. The file engine has to size its own buffers from its own encoding, not from
  this limit.
- Writing a record costs one pass over its content to count the bytes.

## Alternatives considered

- **The size in the binary encoding.** It matches the disk, but it would have to be computed
  before the encoding is settled, and other languages could not easily predict it.
