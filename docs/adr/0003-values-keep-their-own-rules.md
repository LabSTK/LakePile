# 0003. Values keep their own rules from the moment they are made

- **Status:** Accepted
- **Date:** 2026-12-03
- **Version:** 0.1.2

## Context

The design shows every kind of `PileValue` as a Kotlin data class over a plain Kotlin type, and
leaves the rules (no NaN, millisecond precision, a nesting limit) to a check when the value is
written to a lake.

Two things are wrong with that. A data class over a `Map` or a `List` holds whatever map it was
given: the caller can change it after the lake has checked it, and a lake in memory would then
hold content that was never checked. And code that walks a value (the JSON writer, the order,
`toString`) recurses as deep as the value is nested, so a value built by hand, never written to
a lake, could exhaust the stack.

## Decision

- `PileValue.List` and `PileValue.Object` are ordinary classes. They copy what they are given,
  and they refuse to be nested more than 128 levels deep (`limit_exceeded`).
- `PileValue.Time` is an ordinary class. It cuts the time it is given to whole milliseconds and
  refuses a time outside the years 0000 to 9999.
- `PileValue.Float` refuses NaN and the infinities in its constructor.
- `Null`, `Bool`, `Int`, `Float` and `Text` stay data classes.

So a value that exists is a value a lake could hold, apart from the limits a lake sets itself
and text that is not valid UTF-8, which are checked on writing.

## Consequences

- A value cannot change after it was checked, and no walk over a value can run away.
- `List`, `Object` and `Time` have no `copy` and no destructuring. Their `equals`, `hashCode`
  and `toString` are written by hand.
- Making a list or an object copies its items once.
- A constructor can throw. `PileValue.Float(Double.NaN)` fails where it is written, not later
  where the value is stored.

## Alternatives considered

- **Data classes, with a deep copy when a value is written.** It keeps the design's shape, but
  it copies every record on every write and leaves the stack question open.
