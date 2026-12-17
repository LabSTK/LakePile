# 0018. What typed records settled beyond their design

- **Status:** Accepted (owner, 2026-12-17, for points 1 to 5; the rest for the owner to read)
- **Date:** 2026-12-17
- **Version:** 0.1.12

## Context

The design had a format for kotlinx.serialization over `PileValue` and a typed collection on top. Its
brief listed settings for defaults and nulls, a setting for the name of the field that tells
subclasses apart, a typed `patch`, and a second way to read that leaves out records that do not fit.
It also asked that the typed `update` loses no field that the class does not know, and left open how.

Checked against the repository and tried before it was built, some of it was out of date or not
needed, and some of it had a trap.

## Decision

Decided by the owner:

1. **Every property is stored, also one that holds its default or null,** and there is no setting for
   it. With defaults left out, `where done == false` finds no record whose `done` was never
   mentioned, and a default that changes later changes what old records say.
2. **No typed `patch`.** A part of a class cannot be written down as that class, and the typed
   `update` does the same with the compiler checking the names.
3. **`find` fails on a record that the class cannot read, and says why:** record, collection, class,
   field and what is wrong. There is no second way that leaves such records out. The guide shows
   how to read the records one by one.
4. **The field that tells subclasses apart is always `type`.** A subclass with a property stored under
   that name is refused where the collection is asked for.
5. **`update` keeps what the class does not have, and `put` removes it.** The lake cannot know whether
   a field was dropped from the class or written by a newer version of the application. `put` is
   the way to overwrite, and the guide has a section on what to do when a class changes. There are
   no schema versions and no automatic migrations. In a list that an `update` makes longer or
   shorter, an item that changed in the same step is stored as the class has it, because it cannot
   be told from a new one.

Settled while building:

6. **`kotlin.time.Instant` is recognised by the name of its descriptor.** kotlinx.serialization has a
   serializer for it that writes text, so the contextual one of the design was not needed, and
   without this rule every time would have been stored as text that no query treats as a time.
7. **A value is read back before it is stored.** The calls give what the record now says, with its
   times cut to milliseconds. Reading it after the write would have let a class that cannot read
   what it writes fail a call that had stored its record.
8. **No failure repeats the message of an exception that is not ours, and none carries it as its
   `cause`.** kotlinx.serialization names the subclass it did not find, a date names the text it could
   not read, and `require(…)` in a class prints what its author likes. All of that is stored data.
   The failure has the place and the kind of the exception.
9. **Classes are read and written on the dispatcher of the lake,** like everything else a call does.
   `lakepile-core` knows no dispatcher, so a collection can offer its own through `OwnDispatcher`, which
   is marked as internal to LakePile's modules. A lake on a server will offer one too.
10. **What is written is bounded while it is written:** 128 levels, and the 16 MiB that the largest
    record has. An object of a program can hold itself, or hold one part very many times.
11. **A missing field is null for a property that can be null and has no default,** as the query
    language has it. A stored null for a property that cannot be null fails, also when it has a
    default.
12. **Numbers change their kind only when nothing is lost.** `5` is read as a `Double`, `5.0` as an
    `Int`, and 2^53 + 1 is not read as a `Double`. A `Float` property is the exception: it takes the
    nearest 32-bit number, because hardly any number written by hand is one.
13. **`collection<T>(name)` is an extension in the package `serialization`.** The root package must work
    without that package, so the interface cannot have it. It takes one import line, which the
    guide shows: without it the compiler's message does not name the cause.

## Consequences

- No control is weaker. Stored data still cannot name a class to make.
- `PileFormat` has no settings, so two programs with the same class store the same record.
- Records are a little larger than with defaults left out. `@EncodeDefault(NEVER)` of
  kotlinx.serialization leaves out one property, for who needs it.
- The format uses API that kotlinx.serialization marks as experimental, to look at descriptors and to
  build an encoder. It is all inside `lakepile-core`, and nobody who uses the library has to accept
  it. A later version of kotlinx.serialization may ask for changes there.
- The build has one more compiler plugin, for the classes of its tests.
- A repeated `insert` fails with `already_exists` after the class got a new property, because the
  content is not the same any more.

## Alternatives considered

- **Going through `JsonElement`,** which takes two lines. A time becomes text, and the failures repeat
  what was stored.
- **Refusing an `update` of a list when a field could be lost.** An ordinary edit would then fail
  because of data that the application cannot see.
- **`update` storing what the class has.** An old version of an application would delete what a newer
  one stored.
- **A dispatcher of kotlinx-coroutines in `lakepile-core`.** It would not be the one the application
  gave the lake.
