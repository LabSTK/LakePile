# LakePile guide

LakePile is not released yet. This guide grows with the library: each phase that adds something
a user can call adds its page here first.

| Page | What it shows |
|---|---|
| [Store anything, without a class](store-anything.md) | A lake in memory: storing, reading, changing and deleting records, and what a failure looks like |
| [Store your own classes](store-your-classes.md) | Storing `@Serializable` classes: what is stored, several classes in one collection, rows as a class, a record that does not fit, and what to do when a class changes |
| [Write a query](write-a-query.md) | A query in Kotlin and as DamQL text: building, printing and checking one, where its values go, and what a mistake looks like |
| [Run a query](run-a-query.md) | Running a query for rows and for records, the order rows come in, the warning for a comparison that can never be true, the limits, `explain`, deleting by a condition, and `describe` |
| [Ask a question](ask-a-question.md) | Totals per group with `summarize` and the aggregates, windows of time with `bucket`, the time zone of a query, and a day on which the clocks change |

## How this guide is kept true

Every Kotlin snippet in this guide is code that was compiled and run. A snippet is not typed into
a page. It is a marked region of an example source, and the build copies it into the page and
checks that the two stay the same.

This one comes from `GuideHarnessExample.kt`, a test that runs in `./gradlew check`:

<!-- snippet: GuideHarnessExample.kt#join-words -->
```kotlin
val words = listOf("lake", "pile")
val name = words.joinToString("") { word -> word.replaceFirstChar(Char::uppercase) }
```
<!-- /snippet -->

### Adding a snippet

1. Write the example as a test in
   `lakepile-testkit/src/jvmTest/kotlin/dev/labstk/lakepile/guide/`. It uses the libraries only
   through their public API, as a reader of the guide would. The part that is shown calls no
   private function of the test: `check` refuses one that does, because a reader does not have it.
2. Mark the lines to show:

   ```text
   // snippet:start open-a-lake
   ...the code to show...
   // snippet:end open-a-lake
   ```

3. Name the region in the page, with nothing between the two comments:

   ```text
   <!-- snippet: QuickStartExample.kt#open-a-lake -->
   <!-- /snippet -->
   ```

4. Run `./gradlew updateGuideSnippets`. It fills in the code.

`./gradlew check` runs the examples and fails when a page differs from them, when a page names a
file or region that does not exist, and when a page contains a Kotlin block that does not come
from an example.

### Other code blocks

So that Kotlin cannot slip in unseen, every other code block in the guide is a fenced block that
names its language: `bash`, `json`, or `text` when it has none. `check` refuses a fenced block
without a language and a code block made by indenting, because either could hold Kotlin that
nobody ran.
