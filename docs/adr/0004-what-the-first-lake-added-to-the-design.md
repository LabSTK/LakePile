# 0004. What the first lake added to the designed interfaces

- **Status:** Accepted
- **Date:** 2026-12-03
- **Version:** 0.1.2

## Context

Building the lake in memory showed four places where the designed interfaces did not say enough
to be implemented.

1. A deletion is stored as a row with a creation time and an update time, but the designed
   `Delete` operation carries neither. Two copies of a lake that apply the same deletion must
   end with the same row.
2. `dropCollection` is in the public interface, and the design says a drop is not an operation.
   The storage engine interface had no way to drop anything.
3. Several types that an application never needs (the hybrid logical clock, the check of what
   may enter a lake) are used by more than one LakePile module, and Kotlin's `internal` does not
   reach across modules.
4. The maintenance interface, `LakePileAdmin`, is implemented by the local lake, and nothing
   said how an application gets from a `LakePile` to it.

## Decision

1. `PileOperation.Delete` carries `createdAt` and `updatedAt`, as `Put` does. The lake fills
   `createdAt` with that of the record it deletes.
2. `StorageEngine` has `dropCollection(name)`. It removes the collection and every version in
   it, has no version of its own, and is announced as a commit that names the collection and
   carries no operations.
3. Such types are public and carry `@InternalLakePileApi`, an opt-in marker at error level: an
   application that uses one does not compile unless it says, by name, that it knows.
4. `LakePile.admin()` returns the maintenance side of a lake, and fails with `invalid_argument`
   for a lake that has none. It and `LakePileAdmin` are marked `@ExperimentalLakePileApi`.

Left for the phases that need them: `changesSince` and `maintenance` on `StorageEngine` (their
types belong to replication and to compaction), and the format version in `LakeInfo` (there is
no file format yet).

## Consequences

- The public API dump of `lakepile-core` lists the marked types. A reviewer reads the marker,
  not the absence of a symbol.
- The file engine implements `dropCollection` as the design describes it: a log entry of its
  own kind.
- An exported or replicated deletion carries two more times than the design showed.

## Alternatives considered

- **Derive a deletion's times from its version.** It works for `updatedAt` but loses the
  creation time of the record, which the file engine sorts by.
- **Put the shared types into `lakepile`.** `lakepile-client` and `lakepile-server` need the
  same checks and do not depend on `lakepile`.
- **Have the application cast a lake to `LakePileAdmin`.** It works and reads badly.
