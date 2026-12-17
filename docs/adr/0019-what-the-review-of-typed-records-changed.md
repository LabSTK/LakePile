# 0019. What the review of typed records changed

- **Status:** Accepted (owner, 2026-12-17, for points 1 and 2; the rest for the owner to read)
- **Date:** 2026-12-17
- **Version:** 0.1.13

## Context

Version 0.1.12 stores classes ([0018](0018-what-typed-records-settled-beyond-their-design.md)). A fresh
review of it on 2026-12-17 found eight things. The one that mattered most: the typed `update` took the
item at a place in a stored list and the item at the same place in the list that the class had read for
the same item. A `HashSet` has an order of its own. With `[3,1,2]` stored and the 1 removed, `[1,2]` was
stored: the 3 was lost and the 1 was still there. Nothing failed. With typed calls alone, 334 of 1000
random sets of twelve numbers were wrong after one number was removed.

One thing was a question of design. A Kotlin `Float` has 32 bits, so `8.4f` is stored as
8.399999618530273, and `where kilometers == 8.4` does not find it.

## Decision

Decided by the owner:

1. **A `Float` is stored with the value it has, in the 64 bits of every fractional number,** and the
   guide says to use `Double`. The review had first recommended to store the shorter 8.4. The owner
   pointed out that `==` on fractional numbers needs an approximation anyway, which is so for a
   `Double` too: `2.8 * 3` is not 8.4 either. The guide shows `round` and a range. `==` stays exact,
   because `distinct` and the groups of a `summarize` go by it.
2. **An entry of an enum that is given as a value is refused with a hint of its own,** and the guide
   says what an `id` in a class is.

Settled while building:

3. **What an `update` stores is read once more before it is stored,** and has to be what the function
   gave. When it is not, each field of the record that changed is taken as the class has it: what the
   class does not have inside that field is lost, and nothing that it has is ever wrong. When that is
   not right either, the class reads a field that it does not write, and the `update` is refused.
   Storing it would hide the change, and leaving the field out would break the promise that `update`
   keeps what the class does not have.
4. **What lies inside a field that did not change is not touched,** also where the class would add a
   property with its default there. Before, such properties were added, and a key that the class reads
   in another form was then there twice.
5. **An open class is refused where the collection is asked for,** wherever the class holds it. An
   interface that is not marked `@Serializable` gets the serializer of open classes from
   kotlinx.serialization, also a sealed one. The failure names the interface, and the hint says to
   mark it. Before, a property of such a type failed at the first write, with a hint about
   constructors. On iOS kotlinx.serialization has no serializer at all for such an interface itself, as
   the type of a collection; the failure there says so, with the hint to mark it.
6. **The field `type` is taken away before a subclass is read.** A subclass that is a value class
   around a map had it as an entry of its map.

## Consequences

- An `update` of a record with fields that the class does not have costs one more reading and two more
  writings of it. Without such fields it costs what it did.
- A class with a property of an open type that was always null could be stored, and is refused now.
- A class whose serializer reads an old name of a field and writes the new one cannot `update` a record
  that has the old name. It can `put` it.
- The promise of `update` has exceptions that the guide now names one by one. One goes the other way: an
  object in the place of another keeps the hidden fields of the old one.

## Alternatives considered

- **Comparing each stored item with the item that was read,** to find out which belong together. A class
  may read a value as anything, so it cannot be known from the two values. Reading the result again asks
  the class itself.
- **Refusing a `HashSet`.** It is one of several ways to read in another order, and a serializer that
  sorts cannot be told from one that does not.
- **An `==` that takes near numbers for equal.** No distance fits every field, and a number near to two
  others would join groups that are not near to each other.
