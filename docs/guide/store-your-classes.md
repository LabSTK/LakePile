# Store your own classes

A class that is marked `@Serializable` can be stored as it is. You write no mapping, and the lake still
asks for no schema: the same collection can be read without the class too, as
[Store anything, without a class](store-anything.md) shows.

## What your project needs

The compiler plugin of kotlinx.serialization, in the version of your Kotlin. The library itself comes
with LakePile.

```text
plugins {
    kotlin("plugin.serialization") version "2.4.21"
}
```

## A first program

<!-- snippet: FirstClass.kt#first-class -->
<!-- /snippet -->

Mind the line `import dev.labstk.lakepile.serialization.collection`. Without it the compiler says
"No type arguments expected for 'fun collection(name: String)'".

## The calls

The examples below use this class:

<!-- snippet: StoreYourClassesExample.kt#workout -->
<!-- /snippet -->

<!-- snippet: StoreYourClassesExample.kt#calls -->
<!-- /snippet -->

What comes back is a `Typed<Workout>`: your object in `value`, and what the lake knows about the
record in `id`, `createdAt`, `ingestedAt` and `updatedAt`. `add`, `insert` and `put` take a `createdAt`
when the data was made earlier, as they do without a class. `println` of a `Typed` prints the id and
the times and not the value, so that a log gives nothing away.

Everything else, such as `clear`, `deleteWhere` and `describe`, is on `lake.collection("workouts")`. It is
the same collection.

## What is stored

Every property is stored, also one that holds its default or null. So a query finds what you see in
the class:

<!-- snippet: StoreYourClassesExample.kt#defaults -->
<!-- /snippet -->

- A `kotlin.time.Instant` is stored as a time, in whole milliseconds, and queries treat it as one.
- An enum is stored as the name of its entry, a nested class as an object, a map as an object with
  the keys as field names.
- `@SerialName("…")` gives a property or an entry another name in the lake.

The whole table is in [the specification](../spec/typed-records.md).

## Several classes in one collection

<!-- snippet: StoreYourClassesExample.kt#sealed-classes -->
<!-- /snippet -->

<!-- snippet: StoreYourClassesExample.kt#sealed -->
<!-- /snippet -->

The lake adds the field `type`, and a query can use it: `where type == "fuel"`. Give every subclass a
`@SerialName`. Without one the full Kotlin name is stored, and a class that you move to another
package can no longer read its records. A property of your own cannot be called `type` in such a
class.

## Rows of a query as a class

<!-- snippet: StoreYourClassesExample.kt#row-class -->
<!-- /snippet -->

<!-- snippet: StoreYourClassesExample.kt#rows -->
<!-- /snippet -->

## When a record does not fit the class

`find` fails, and says which record and which field, and what is wrong. It never leaves a record out
without telling you.

<!-- snippet: StoreYourClassesExample.kt#unreadable -->
<!-- /snippet -->

To go on without the records that do not fit, read them one by one:

<!-- snippet: StoreYourClassesExample.kt#one-by-one -->
<!-- /snippet -->

## When your class changes

Records that are stored already do not change with your class. What you have to do depends on what
you changed:

| You | Old records | What to do |
|---|---|---|
| add a property with a default, or one that can be null | are read; the property has its default, or null | Nothing |
| add a property without a default | cannot be read: the field is missing | Give it a default |
| remove a property | are read; the old field is ignored, and stays in the record | Nothing, or remove the field (below) |
| rename a property | cannot be read, or show the default | Keep the old name with `@SerialName("old")`, or move the records (below) |
| change the type of a property | cannot be read, unless the value fits the new type | Move the records, as for a new name |

### update keeps what your class does not have, put removes it

Suppose a record has a field `mood`, and your class has no such property:

<!-- snippet: StoreYourClassesExample.kt#update-or-put -->
<!-- /snippet -->

| Call | Says | The field `mood` |
|---|---|---|
| `update(id) { … }` | "change this in the record" | stays |
| `put(id, value)` | "this is the record" | is removed |

`update` keeps it because the lake cannot know why the class does not have it. You may have removed
it. Or a newer version of your app wrote it, and an older one, on another device, is changing the
record now: it must not delete what it has never heard of.

There is one exception. When `update` makes a **list** longer or shorter and changes one of its items in the
same step, the changed item is stored as your class has it. The lake cannot tell an item that
changed from one that is new. Items that did not change keep everything.

### Move old records to the new class

Remove a field that your class does not have any more:

<!-- snippet: StoreYourClassesExample.kt#remove-property -->
<!-- /snippet -->

Give a field its new name. The class cannot read these records yet, so this works on the records
without it:

<!-- snippet: StoreYourClassesExample.kt#rename-property -->
<!-- /snippet -->

Both keep `createdAt` and `ingestedAt`, and both can be run again: they find only what is left to do. Run
them when the app starts, before anything else writes to the collection: the first one reads and then
writes, so a change made in between would be lost. `find` gives at most 10 000 records by default. For
more, add `| limit 1000` and repeat until nothing is found.
