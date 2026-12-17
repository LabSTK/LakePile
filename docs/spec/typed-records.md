# Typed records

This is the normative description of how a class that is marked `@Serializable` becomes the content
of a record, and how a record becomes a class again. Where it and the code differ, one of them has a
bug. What a value and a record are is in [the data model](data-model.md).

Status: version 0.1.13. Everything here can still change between `0.x` versions.

## 1. What stands underneath

A typed collection is a way to look at a collection, and not another kind of collection.
`lake.collection<Workout>("workouts")` and `lake.collection("workouts")` are the same records. A lake
knows no class and asks for no schema: whatever else writes to the collection may store what it
likes, and the class finds out when it reads.

The class needs `@Serializable` and the compiler plugin of kotlinx.serialization, and nothing else. A
class becomes an `Object`, so `T` is a class, an object, a sealed hierarchy or a map. Any other `T`
fails with `invalid_argument` where the collection is asked for.

## 2. From a class to a value

| In the class | Is stored as |
|---|---|
| `Boolean` | `Bool` |
| `Byte`, `Short`, `Int`, `Long` | `Int` |
| `UByte`, `UShort`, `UInt`, `ULong` | `Int`. A `ULong` beyond the largest `Long` is refused |
| `Float`, `Double` | `Float`, also when it has no fraction. NaN and the infinities are refused. A Kotlin `Float` has 32 bits, and is stored with exactly the value it has: `8.4f` as 8.399999618530273 |
| `String`, `Char` | `Text` |
| `kotlin.time.Instant` | `Time`, so it is cut to whole milliseconds |
| An enum | `Text`: the name of the entry, or its `@SerialName` |
| null | `Null` |
| A list, a set, an array | `List` |
| A map | `Object`. A key has to be stored as a `Text`: a `String`, an enum, a value class around one. Any other key is refused, and so are two keys that give the same text |
| Another class, an `object` | `Object`, with one field for each property under its name or its `@SerialName` |
| A value class | What the value in it is stored as |
| A sealed class or interface | `Object`: the field `type` first, with the name of the subclass, then the fields of the subclass (§5) |
| A type that brings a serializer of its own | What that serializer writes. `kotlin.time.Duration`, `kotlin.uuid.Uuid` and the dates of kotlinx-datetime write text |

**Every property is stored, also one that holds its default, and one that holds null.** So what a
query sees is what the class shows: `where done == false` finds a record whose `done` was never
mentioned when it was made. And a default that changes in a later version of the class changes no
record that is stored already. There is no setting for it. kotlinx.serialization's own
`@EncodeDefault(NEVER)` on a property leaves that property out while it holds its default.

An open class or interface is refused, because which class to read would be up to the data. A typed
collection refuses one where it is asked for, also as the type of a property, however deep inside and
whatever the property holds. An interface that is not marked `@Serializable` itself counts as open, also a
sealed one whose subclasses are marked: the program knows no subclasses of it.

A value nested more than 128 levels deep is refused before it is built, so an object that holds itself
ends in `limit_exceeded`. So does one that holds one part so many times that no record could hold it.

## 3. From a value to a class

Nothing is changed without a word: a value that does not fit is refused.

| Stored | The class asks for | Gives |
|---|---|---|
| A field that the class does not have | | It is ignored |
| No such field | A property with a default | The default |
| No such field | A property without a default that can be null | null |
| No such field | Any other property | A failure |
| `Null` | A property that can be null | null |
| `Null` | Any other property, also one with a default | A failure |
| `Int` | A whole number | The number, when the type can hold it; otherwise a failure |
| `Float` | A whole number | The number, when it has no fraction (`5.0`) and the type can hold it; otherwise a failure |
| `Int` | `Double`, `Float` | The number, when a `Double` holds it exactly; otherwise a failure |
| `Float` | `Float` | The nearest 32-bit number; a failure when there is none |
| A text that is no name of the enum | An enum | A failure |
| Any other kind than the one in §2 | | A failure. A text is never read as a number or as a time |

## 4. Failures

Each is an `invalid_argument` whose message names the record, the collection, the class, the field
and what is wrong with it:

`Record 'trip-1' in collection 'workouts' cannot be read as Workout: the field 'legs[0].kilometers' holds a text, not a number.`

- The place is written with the names of the class. The key of a map is stored data and is shown as
  `[…]`. No message holds a value, a name that was stored, or the message of another exception.
- What a class refuses itself (`init { require(…) }`), and what a serializer of another library
  throws, gives the same failure with the kind of the exception. The exception is not its `cause`,
  because its message can repeat what was stored.
- **`find` fails when one of its records cannot be read.** It never leaves one out: a shorter list
  would look like a right one. A collection with records of several shapes is read through a
  condition that picks one shape, through a sealed hierarchy, or record by record (§7).
- A value is read back before it is stored. So a class that cannot read what it writes fails before
  anything is stored, and a call that failed in this way has changed nothing.

## 5. Sealed hierarchies

The field is always called `type`. Its value is the `@SerialName` of the subclass, or without one its
full Kotlin name. Reading chooses among the subclasses that were known when the program was
compiled. A record without the field, and one with a name that is none of them, fail. Stored data
cannot name a class to make.

A subclass with a property that is stored as `type` is refused where the collection is asked for: the
two would be one field. `@SerialName` gives the property another name.

A subclass can be a value class around a map. Its entries stand next to `type`, which is not an entry of
the map when it is read. An entry under the key `type` is refused when it is written.

Only a collection of the sealed type writes the field. `collection<Event>` does,
`collection<Event.Fuel>` does not.

## 6. The calls of a typed collection

`add`, `insert`, `put`, `get`, `delete` and `find` do what the calls of the same name do on a
collection ([data model](data-model.md) §8). They take and give the class, and come with the id and the
three times as a `Typed`. Its `toString` prints those and never the value. Everything else (`patch`,
`clear`, `deleteWhere`, `putAll`, `describe`) is on `lake.collection("workouts")`.

**`put` and `update` differ in what they do with a field that the class does not have:**

| Call | A stored field that the class does not have |
|---|---|
| `put(id, value)` | is removed: the record holds what the class has, and nothing else |
| `update(id) { … }` | stays: only what the function changed is changed |

`update` reads the record as the class, runs the function, and compares what the class would store
before and after. The difference goes into the stored content:

- A field that is the same before and after stays as it is stored, with all that lies inside it. If
  the record did not have it, it is added.
- A field that changed is replaced. When it held an object before and after, only what changed inside
  that object is replaced, by the same rule.
- A field that the class had before and does not have after is removed. So the fields of one subclass
  go when the function gives another.
- A field that the class never had stays.
- In a list, an item that is the same before and after stays as it is stored, wherever it stands
  now. When the list has as many items as before, the items that are left are taken in order for
  changed ones, each treated as above. **When the list has more or fewer items, the ones that are left
  are stored as the class has them:** which of them is an old one that changed cannot be known, so
  fields that the class does not have are lost from those items.
- A list whose items were not read one for one (a set that dropped a repeated one) is replaced when
  it changed.

**What is stored is read as what the function gave.** The rules above take what is stored and what was
read to belong together one by one, and a class need not read like that: a `HashSet` has an order of
its own, and a serializer can sort a list, or read two texts as the same key of a map. So the new
content is read once more before it is stored. When it is not what the function gave, each field of
the record that changed is taken as the class has it, and what the class does not have inside that
field is lost. When that is not right either, because the class reads a field that it does not write,
`update` fails with `invalid_argument` and changes nothing. `put` is the way to write such a record.

`update` is one step, as the untyped one is: no other write comes in between, and when the function
throws nothing is changed.

## 7. Values on their own

`PileFormat.encodeToPileValue(value)` and `PileFormat.decodeFromPileValue<T>(value)` do the same for
a single value, by the rules of §2 to §5: for a write inside a `batch`, for the rows of a query, and
for reading records one by one.
