# DamQL

This is the normative description of DamQL, the query language of LakePile: what a query is,
how it is written as text, how it is printed, and what is checked before it runs. Where it and
the code differ, one of them has a bug.

Status: version 0.1.6. A query can be written, checked and printed; nothing runs one yet. §8
says what a query means. It binds the executor, which a later version builds, and the reference
of the functions comes with it. Everything here can still change between `0.x` versions.

Values, their kinds and their order are those of [the data model](data-model.md).

## 1. A query

A query reads one collection and passes its rows through stages, in order:

```text
from workouts
| where activity == "run" and distanceKilometers > 5
| summarize runs = count(), kilometers = sum(distanceKilometers) by week = bucket(_createdAt, 1w)
| sort week desc
| limit 12
```

- A query has a **source** (the name of a collection), a list of **stages**, and optionally a
  **time zone**.
- There are two ways to write one: as text, and in Kotlin. Both give the same query model (§2),
  and nothing means anything except through that model.
- **Text and parameters are the only form in which a query travels**: to a server, and into a
  cache key. A query built in Kotlin is printed first (§5).
- A value enters a query in two ways only: as a literal that the reader of the text made, or as
  a parameter (`:name`, §4). No part of the library takes a piece of query text and joins it to
  another.

### Rows and names

A row is an object: names, each with a value. `from` gives one row for every record of the
collection that is not deleted. In such a row a name is looked up among the fields of the
record's content, except that five names belong to the record itself:

| Name | Is |
|---|---|
| `_id` | the id of the record, a `Text` |
| `_createdAt` | when the data was made, a `Time` |
| `_ingestedAt` | when this lake first stored the record, a `Time` |
| `_updatedAt` | when this version was written, a `Time` |
| `_data` | the whole content of the record, an `Object` |

A field of the content that has one of these five names is reached through `_data`:
`_data._id`. No other name is special. In particular `data` is an ordinary field name.

A stage that names its columns (`extend`, `project`, `summarize`, `distinct`) may use any name
for one, these five included. After `project`, `summarize` or `distinct` a row has exactly the
columns the stage names, and nothing of the record is left in it.

### A query without a source

A query may leave its source out. Such a query is complete only where it is handed to one
collection, which is then its source (a search within a collection). A query that is run on a
lake names its source.

## 2. The query model

| Part | Holds |
|---|---|
| Query | `from` (a collection name, or nothing), `stages`, `timeZone` (a text, or nothing) |
| Stage `where` | one expression, the condition |
| Stage `extend` | one or more columns, each with a name and an expression |
| Stage `project` | one or more columns, each an expression with or without a name |
| Stage `summarize` | one or more aggregates, and columns to group by (none, or more) |
| Stage `sort` | one or more sort keys |
| Stage `limit` | `count` and `offset`, whole numbers |
| Stage `distinct` | one or more columns, each an expression with or without a name |
| Aggregate | a function name, its arguments (expressions), with or without a name |
| Sort key | an expression; ascending or descending; where nulls go (first, last, or not said) |

An expression is one of:

| Expression | Holds |
|---|---|
| Literal | a value: a scalar (`Null`, `Bool`, `Int`, `Float`, `Text`, `Time`), or a list of such values and lists |
| Field | a path: a name, then any number of steps, each a name or a list index |
| Parameter | a name |
| Call | the name of an operator or a function, and its arguments (expressions) |
| Duration | an amount and a unit: seconds, minutes, hours, days, weeks, months, years |
| Local time | a date and a time of day with no time zone: year, month, day, hour, minute, second, millisecond |

Operators and functions are both calls. `a + 1` is the call `+` with two arguments, and
`lower(a)` the call `lower` with one. §6 lists the names.

A duration and a local time are not values: neither can be stored, and neither can be a
parameter. A duration keeps its unit (`7d` is not `1w`). A local time becomes a point in time
only when the query runs, in the query's time zone (§8).

### What a model refuses

A model can always be printed (§5) and read back as the same model. So a part that could not be
written as text cannot be made. Making one fails with `invalid_query`:

- a text that cannot be written as UTF-8 (half of a surrogate pair), anywhere: a collection
  name, a column name, a field name, a time zone, a text in a literal;
- a literal that is an object, or a list that holds one;
- a parameter name that is not an identifier (§3.1);
- an operator with another number of arguments than §6 gives it;
- a function name that is not an identifier; one that is `true`, `false`, `null` or an operator
  word, in any letter case; and one that differs from a function of §6 only in letter case;
- a field path that is empty or starts with an index, and an index below 0;
- a duration with an amount below 0;
- a local time that does not exist (30 February, hour 24) or lies outside the years 0000 to
  9999;
- a `limit` with a count or an offset below 0;
- a stage with nothing in it: an `extend`, `project`, `sort` or `distinct` without a column or
  key, a `summarize` without an aggregate; and a column of `extend` without a name;
- an expression nested more than **128** levels deep, and an aggregate with an argument nested
  more than 127 levels deep. These two fail with `limit_exceeded`.

**Depth.** A literal that is not a list, a field, a parameter, a duration and a local time have
depth 1. A list literal has 1 plus the depth of the list as the data model counts it. A call has
1 plus the depth of its deepest argument, and 1 when it has none. So `a and b and c`, which is
`(a and b) and c`, has depth 3. An aggregate counts like a call: it is one level above its
deepest argument, so `sum(a + 1)` has depth 3, and the deepest argument an aggregate can have is
one level less deep than the deepest expression.

Whether a query makes sense (a function that exists, a parameter that is given) is not part of
this: §7 checks it and reports diagnostics.

## 3. Text

### 3.1 Characters and tokens

Outside text literals, quoted names and comments, a query is written in ASCII.

- **Space** between tokens is the space, the tab, the line feed and the carriage return.
- **A comment** runs from `//` to the line feed that ends its line, or to the end of the text.
  Only a line feed ends a comment.
- **An identifier** is a letter `A-Z a-z` or `_`, then letters, digits and `_`.
- **A quoted name** is written between backticks, for a name that is not an identifier:
  `` `my field` ``. Inside it the escapes of a text literal apply, and `` \` `` for a backtick.
  It may be empty.
- **A text literal** is written between double quotes, with the escapes of JSON: `\"`, `\\`,
  `\/`, `\b`, `\f`, `\n`, `\r`, `\t` and `\uXXXX`. A pair of surrogates may be written as two
  `\uXXXX`.
- **Written only as an escape,** in a text literal and in a quoted name alike, never as the
  character itself: a character below U+0020; the control characters U+007F to U+009F; the
  line and the paragraph separator (U+2028, U+2029); and the marks that change the direction
  of text (U+202A to U+202E, U+2066 to U+2069). They are the characters that the printer
  writes as `\uXXXX` (§5): what is printed as an escape is read only as an escape.
- **A whole number** is `0`, or digits that do not start with `0`.
- **A fractional number** is a whole number, then a fraction (`.` and digits), an exponent (`e`
  or `E`, an optional sign, digits), or both: `8.4`, `1e3`, `2.5E-7`.
- **A duration** is a whole number directly followed by its unit, in lower case:

  | Unit | `s` | `m` | `h` | `d` | `w` | `mo` | `y` |
  |---|---|---|---|---|---|---|---|
  | Means | seconds | minutes | hours | days | weeks | months | years |

  The longest unit that fits is taken: `1mo` is one month, not one minute.
- **A time** is `@` directly followed by one of three forms:

  | Form | Example | Is |
  |---|---|---|
  | a date | `@2026-11-22` | a local time: midnight of that day in the query's time zone |
  | a date and a time of day | `@2026-11-22T10:00:00` | a local time, in the query's time zone |
  | the same with `Z` or an offset | `@2026-11-22T10:00:00Z`, `@2026-11-22T12:00:00+02:00` | a literal of kind `Time` |

  The time of day is `HH:MM:SS` with an optional fraction of one to nine digits; digits beyond
  the third are cut off. The rules of the data model for RFC 3339 times apply (the date exists,
  `T` and `Z` are upper case).
- **A parameter** is `:` directly followed by an identifier: `:activity`.
- **Punctuation and operators:** `|` `,` `(` `)` `[` `]` `.` `=` `==` `!=` `<` `<=` `>` `>=`
  `=~` `+` `-` `*` `/` `%`.

Refused, each as a syntax fault (§7):

- half of a surrogate pair, anywhere in the text, written directly or as `\uXXXX`;
- a character outside ASCII where no text literal, quoted name or comment is open;
- in a comment: a control character other than the tab (U+0000 to U+001F, U+007F to U+009F),
  a line or paragraph separator (U+2028, U+2029), and a mark that changes the direction of
  text (U+202A to U+202E, U+2066 to U+2069). With any of these a comment could make a query
  look different from what it is. A carriage return is such a control character: where a text
  is shown it starts a new line, and the comment goes on, so what follows it would look like a
  line of the query and be read as comment. It is allowed in two places, where nothing follows
  it that it could hide: directly in front of the line feed that ends the comment, and as the
  last character of the text;
- in a text literal and in a quoted name: one of the characters that are written only as an
  escape, standing as itself. A mark that changes the direction of text works on to the end
  of its line, past the closing quote, so with one a literal could make the rest of its line
  look different from what it is. The hint of the diagnostic shows the escape to write;
- a number with a leading zero, a leading `+`, a `.` without digits on both sides, or more than
  1024 characters; a whole number outside 64 bits; a fractional number too large for 64 bits;
- a number directly followed by a letter or `_` that is not a unit;
- a text literal in single quotes.

### 3.2 Words

The words of the language are reserved **only where they can stand**. Everywhere else they are
ordinary names.

| Words | Reserved where |
|---|---|
| `set`, `from` | at the start of the query |
| `where`, `extend`, `project`, `summarize`, `sort`, `limit`, `distinct` | where a stage starts |
| `by` | after the aggregates of `summarize` |
| `asc`, `desc`, `nulls`, `first`, `last` | after the expression of a sort key |
| `offset` | after the count of `limit` |
| `and`, `or`, and the word operators of §3.4 | after an operand |
| `not`, `true`, `false`, `null` | where an operand starts |

So `where sort == 1` reads the field `sort`, and `sort limit desc` sorts by the field `limit`.
A field named `not`, `true`, `false` or `null` is written as a quoted name where an operand
starts: `` `true` == 1 ``.

**Letter case.** What the language defines is read in any letter case and printed in one: the
words above, the name of the option of `set`, and the names of the functions of §6. `WHERE`,
`Where` and `where` are the same word, and `COUNT()` is `count()`. What a query's author
defines is taken exactly as written: the names of collections, fields, columns and parameters.
The units of a duration are the one exception: they are lower case only, because `M` and `m`
are too easily taken for one another.

### 3.3 Grammar

```text
query      = [ setting ] [ source { "|" stage } | stage { "|" stage } ] ;
setting    = "set" identifier "=" text ;
source     = "from" name ;

stage      = "where" expr
           | "extend" assignment { "," assignment }
           | "project" item { "," item }
           | "summarize" aggregate { "," aggregate } [ "by" item { "," item } ]
           | "sort" sortKey { "," sortKey }
           | "limit" whole [ "offset" whole ]
           | "distinct" item { "," item } ;

assignment = name "=" expr ;
item       = [ name "=" ] expr ;
aggregate  = [ name "=" ] identifier "(" [ expr { "," expr } ] ")" ;
sortKey    = expr [ "asc" | "desc" ] [ "nulls" ( "first" | "last" ) ] ;

expr       = or ;
or         = and { "or" and } ;
and        = not { "and" not } ;
not        = "not" not | comparison ;
comparison = sum [ comparator sum ] ;
comparator = "==" | "!=" | "<" | "<=" | ">" | ">=" | "=~" | "in"
           | "contains" | "startsWith" | "endsWith" | "like"
           | "containsCaseSensitive" | "startsWithCaseSensitive"
           | "endsWithCaseSensitive" | "likeCaseSensitive" ;
sum        = product { ( "+" | "-" ) product } ;
product    = negation { ( "*" | "/" | "%" ) negation } ;
negation   = "-" negation | primary ;

primary    = scalar | list | duration | parameter | call | path | "(" expr ")" ;
call       = identifier "(" [ expr { "," expr } ] ")" ;
path       = name { "." name | "[" whole "]" | "[" text "]" } ;
name       = identifier | quotedName ;

scalar     = [ "-" ] ( whole | fractional ) | text | time | "true" | "false" | "null" ;
list       = "[" [ listItem { "," listItem } ] "]" ;
listItem   = scalar | list ;
```

- **`set`.** The one option is `timeZone`: `set timeZone = "Europe/Warsaw"`. The option `damql`
  is kept for the day a second version of the language exists, and is refused until then.
- **A query without a source** starts with its first stage and has no `|` in front of it:
  `where type == :type | limit 5`. An empty text is the query with no source and no stage.
- **A name after `=`.** In an `item` and an `aggregate`, a name followed by `=` (not `==`) names
  the column.
- **A call** is an identifier followed by `(`. A name in backticks is never the name of a
  function. A word operator is not written as a call: `contains(a, b)` is refused, with a hint
  to write `a contains b`.
- **A path.** `route.name` and `route["name"]` are the same path; `tags[0]` is the first item of
  a list. Only a name starts a path: there is no step on the result of a call or on a parameter.
- **A list** holds literal values only, written out: scalars and lists. A list that is made
  when the query runs is passed as one parameter: `where type in :types`. In a list a time has
  `Z` or an offset, because a list is a value and a local time is not.
- **A negative number.** `-` in front of a number, where an operand starts, makes a negative
  literal: `-5` is the literal −5. `-(5)` and `-x` are the operator.

### 3.4 Operators

From the loosest to the tightest:

| Level | Operators | Grouping |
|---|---|---|
| 1 | `or` | from the left |
| 2 | `and` | from the left |
| 3 | `not` | in front of its operand |
| 4 | `==` `!=` `<` `<=` `>` `>=` `=~` `in` `contains` `startsWith` `endsWith` `like` and the four `…CaseSensitive` | none: `a < b < c` is refused |
| 5 | `+` `-` | from the left |
| 6 | `*` `/` `%` | from the left |
| 7 | `-` with one operand | in front of its operand |

`not a == b` is `not (a == b)`, and `not a and b` is `(not a) and b`.

## 4. Parameters

A parameter stands where a value would: `where type == :type`. Its value is given next to the
text, by name, when the query runs. A value is any value of the data model, an object included.

- A parameter's value is never made part of the text, at any point. Whatever it holds, it is
  compared, sorted and computed with as a value: a text `"x" or true` is that text.
- A parameter name is an identifier, and is taken exactly as written.
- The count of `limit`, its `offset`, a duration and a local time cannot be parameters: they
  are part of the shape of the query.

## 5. Printing

Every model has one canonical text. Reading it gives the same model again.

```text
set timeZone = "Europe/Warsaw"
from workouts
| where activity == "run" and distanceKilometers > 5
| sort _createdAt desc
| limit 12
```

- The `set` line comes first, when the query has a time zone. Then `from` and the source, when
  it has one. Then each stage on a line of its own that starts with `| `. In a query without a
  source the first stage has no `| `. Lines are separated by a line feed, and no line feed ends
  the text.
- Words and function names are in the letter case of this document.
- One space stands on each side of an operator with two operands and of the `=` of a column,
  and one after each comma. `not` is followed by one space; `-` with one operand by none.
- **Parentheses** are written only where the text would otherwise read as another model: around
  an operand whose operator binds more loosely than the one it stands under; around the right
  operand when it binds equally (`a - (b - c)`); around either operand of a comparison that is
  itself a comparison; and around the operand of `-` when that operand is a number (`-(5)` is
  the operator, `-5` the literal).
- **A name** is written as an identifier when it is one, and as a quoted name otherwise. In a
  path, a step after the first is `.name` when the name is an identifier, `["name"]` otherwise,
  and `[0]` for an index. A field named `not`, `true`, `false` or `null`, in any letter case,
  is quoted where it starts a path.
- **A sort key** always says its direction, `asc` or `desc`, and says `nulls first` or
  `nulls last` only when the model does.
- **`limit`** says `offset` only when it is not 0.
- **A duration** is written as it is in the model: `7d` stays `7d`.
- **A local time** is written as a date when its time of day is midnight (`@2026-11-22`), and
  otherwise with its time of day, with a fraction of three digits only when the milliseconds
  are not 0.
- **In a text literal and a quoted name**, `"` (or the backtick), `\`, line feed, carriage
  return and tab are written as escapes, and so is, as `\uXXXX`, every character that could
  start a new line or change the direction of the text around it: the ones the data model
  lists for printing an id.

### Literals as parameters

There are two ways to print the literals of a model.

**Lifted (the default).** Every literal is replaced by a parameter, and the values are given
next to the text:

```text
from workouts
| where activity == :literal1 and distanceKilometers > :literal2
| sort _createdAt desc
| limit 12
```

with `literal1` = `"run"` and `literal2` = `5`. The names are `literal1`, `literal2`, … in the
order in which the literals stand in the text, one for each literal, a list being one literal.
A number that the query already uses as a parameter name is skipped. This is the form that
travels: no value of the query is in the text.

**In place.** Each literal is written where it stands: a whole number in digits, a fractional
number as the data model writes it in JSON, a text between double quotes, a time as
`@2026-11-22T10:00:00.000Z` (in UTC, with three fraction digits), `true`, `false`, `null`, and a
list as `[1, 2]`. This form is for showing a query to a person. It is never what is sent.

Durations and local times are written in place in both forms. They are not values.

## 6. Operators and functions

A call names one of these. The number of arguments is part of the name's meaning: an operator
with another number cannot be made (§2), and a function with another number is reported (§7).

| Operator | Arguments |
|---|---|
| `or`, `and` | 2 |
| `not` | 1 |
| `==` `!=` `<` `<=` `>` `>=` `=~` `in` | 2 |
| `contains` `startsWith` `endsWith` `like`, and each with `CaseSensitive` after it | 2 |
| `+` `*` `/` `%` | 2 |
| `-` | 1 or 2 |

| Function | Arguments | Aggregate |
|---|---|---|
| `exists` | 1 | |
| `coalesce` | 2 or more | |
| `if` | 3 | |
| `lower`, `upper`, `trim`, `len` | 1 | |
| `concat` | 2 or more | |
| `substr` | 2 or 3 | |
| `abs`, `floor`, `ceil`, `toInt`, `toFloat` | 1 | |
| `round` | 1 or 2 | |
| `integerDivide` | 2 | |
| `now` | 0 | |
| `time`, `year`, `month`, `day`, `weekday`, `hour` | 1 | |
| `bucket`, `shift` | 2 | |
| `has` | 2 | |
| `typeOf` | 1 | |
| `count` | 0 or 1 | yes |
| `sum`, `avg`, `min`, `max`, `countDistinct`, `first`, `last` | 1 | yes |
| `argMax`, `argMin` | 2 | yes |

What each of them does is specified with the executor. Every function is pure: none reads a
file, the network, the environment or a clock, apart from `now`, which is the one moment the
whole run of a query shares (§8). There are no regular expressions.

A lake refuses a stage, an operator or a function it does not know. It never skips what it does
not understand, so a query written for a later version fails clearly on an earlier one.

## 7. Checks before a query runs

Reading a text and checking a model never fail with an exception. They give **diagnostics**.

| Part of a diagnostic | Is |
|---|---|
| `code` | one of the codes below, for programs |
| `message` | a sentence for people: what was found, what was expected, and where |
| `hint` | what to do, when there is something useful to say |
| `severity` | `error` or `warning`. Everything in this version is an error |
| `start`, `end` | where in the text, when the query came from text: `start` is the first unit of the fault and `end` the one after its last |

**Positions.** `start` and `end` count from 0 in the units of UTF-16, which is how a string is
indexed in Kotlin, Java and JavaScript. They differ from a count of characters only
after a character outside the basic plane, an emoji for example, which is two units. A message
gives the position as a line and a column, each counted from 1; a line ends at a line feed, and
the column counts the same units.

**What a message may repeat.** A message may name a word, a function, a field, a column or a
parameter that it found, cut and cleaned as the data model prints an id. It never repeats the
inside of a text literal, a number or a time, and never the value of a parameter: a message
ends up in logs, and a query can hold personal data.

**How many.** A syntax fault ends the reading, so a text gives at most one of them: the fault
that starts first in the text. The other checks stop at 100 diagnostics, and look at nothing of
the query after the hundredth: which hundred come back, of more, is not promised. For a
parameter that was not given, a near name is looked for among the first 100 names that were
given, in the order they were given, so the work of a check does not grow with the number of
parameters.

**In which order.** The diagnostics of a query that was read from text come back by where each
starts in the text. Two that start at the same place stay in the order they were found: a column
without a name, then what is wrong inside it. The diagnostics of a query that was built in
Kotlin come back by stage, and inside a stage by column or key: of each column its name first,
then its expression. In a `summarize` the aggregates come before the group columns.

| Code | When |
|---|---|
| `syntax_error` | The text is not a query: a token that cannot be read, or one that cannot stand where it does |
| `unknown_stage` | A word stands where a stage starts and is not one |
| `unknown_option` | `set` names an option that is not `timeZone` |
| `unknown_function` | A call names no function of §6 |
| `wrong_argument_count` | A function is given a number of arguments it does not take |
| `misplaced_aggregate` | An aggregate function stands anywhere but as an aggregate of `summarize`: in another stage, in the `by` of `summarize`, or inside the arguments of an aggregate |
| `not_an_aggregate` | An aggregate of `summarize` names a function that is not an aggregate |
| `unknown_parameter` | The query uses a parameter that was not given. Checked only when the parameters are known |
| `duplicate_column` | One stage gives two of its columns the same name (§7.1) |
| `unnamed_column` | A column has no name and none can be made for it (§7.1) |
| `invalid_collection_name` | The source is not a collection name an application can use (data model §7) |
| `not_record_preserving` | Records were asked for, and the query has a stage other than `where`, `sort` and `limit` |
| `query_too_long` | The text is longer than the limit `textBytes` |
| `query_too_deep` | An expression is nested deeper than the limit `nestingDepth` |
| `too_many_stages` | The query has more stages than the limit `stages` |

A message for a misspelled stage, option, function or unit suggests the nearest one
("Did you mean 'bucket'?"), and a word of another query language suggests DamQL's own
(`select`: `project`). So does a form of another language: a list in parentheses
(`type in (1, 2, 3)`), `sort by a`, and `count(*)`.

A lake that is handed a query with an error does not run it: it fails with `invalid_query`, or
with `limit_exceeded` for the last three codes.

### 7.1 Column names

A column may be given a name: `kilometers = sum(distanceKilometers)`. One that is not gets a
name made from its expression:

| The expression | Its name | Example |
|---|---|---|
| a field | the last name of its path; when the path ends in indexes, that name, then `_` and each index | `route.name` is `name`; `tags[0]` is `tags_0` |
| a function, as an aggregate or anywhere else | the function's name, then for each argument that is a field, `_` and that field's name by the rule above | `count()` is `count`; `sum(durationMinutes)` is `sum_durationMinutes`; `bucket(happenedAt, 1w)` is `bucket_happenedAt` |
| anything else | none: `unnamed_column`, with a hint to name it | `a + 1` needs `total = a + 1` |

Within one stage the names must differ: the columns of an `extend`, of a `project`, of a
`distinct`, and the aggregates and group columns of a `summarize` together. Two that are the
same are a `duplicate_column`, with a hint to name one of them: `sum(a + 1), sum(b + 1)` are
both `sum`.

### 7.2 Limits

| Limit | Counts | Default | Hard maximum | Code |
|---|---|---|---|---|
| `textBytes` | the text, in bytes of UTF-8 | 64 KiB | 1 MiB | `query_too_long` |
| `nestingDepth` | the depth of an expression, as §2 counts it | 64 | 128 | `query_too_deep` |
| `stages` | the stages of a query | 64 | 256 | `too_many_stages` |

- The length is checked before anything is read, and the other two while reading, so that no
  text can make the reader recurse deeply or build something large.
- Parentheses are no levels of an expression: `((a))` is as deep as `a`. So that they cannot
  make the reader recurse deeply either, a text may open at most twice `nestingDepth`
  parentheses, lists, calls and prefix operators inside one another; more is `query_too_deep`.
  The canonical text of a query within the limit never comes to that: it has at most one pair
  of parentheses for each level.
- The same depth and stage limits hold for a query built in Kotlin, when it is checked.
- Depth is the depth of the expression, so a long chain counts: with the default, some sixty
  conditions joined by `and` are the most one `where` takes. The hint says to use `in` for a
  list of alternatives, or a second `where`.
- These are the limits of a query. They are separate from the limits on what is written to a
  lake (data model §7). The limits on running a query (rows, memory, time) join them with the
  executor.

## 8. What a query means

These rules bind the executor. Nothing runs a query in this version.

1. **A condition is true or false.** There is no third answer. A value that is not the `Bool`
   `true` counts as false: `false`, `null`, a missing field, a number, a text.
2. **Missing and null.** A field that is not there is *missing*. `x == null` is true for both a
   null and a missing `x`. `exists(x)` is true only when the field is there, also when it
   holds null.
3. **An ordered comparison needs two of a kind.** `<`, `<=`, `>` and `>=` are true only when
   both sides are numbers, both are texts or both are times, and the relation holds. Anything
   else is false, a missing side included. So `duration > 30` skips every record without a
   numeric `duration`, silently. Because that is the easiest way to an empty result by
   mistake, the rows that were false for this reason alone are counted and reported with the
   result.
4. **Equality across kinds is false**, except that an `Int` and a `Float` are equal when they
   are the same number.
5. **Sorting** uses the order of the data model, in which missing stands just before null.
   `asc` puts missing and null first and `desc` puts them last, unless the key says
   `nulls first` or `nulls last`. A sort is stable: rows whose keys compare as equal keep the
   order they came in. **Grouping and `distinct`** use the same order, except that missing and
   null are one group, reported as null.
6. **Arithmetic** on anything but numbers gives null. So do a whole number that overflows and a
   division by zero. `Int / Int` is a `Float`; `integerDivide(a, b)` divides whole numbers.
7. **Aggregates skip** null and missing. `sum` and `avg` also skip what is not a number. `min`
   and `max` use the order of the data model over what is left. `count()` counts rows, and
   `count(x)` the rows in which `x` is there and not null. The `sum` of nothing is `0`; `avg`,
   `min` and `max` of nothing are null.
8. **A duration keeps its unit**, and what it means depends on where it stands.
   - In arithmetic, `s`, `m`, `h`, `d` and `w` are an exact number of milliseconds (`1d` is
     86 400 000), an `Int`. `mo` and `y` have no fixed length and are refused there.
   - As the unit of `bucket` and `shift`, `s`, `m` and `h` are fixed lengths, and `d`, `w`, `mo`
     and `y` are units of the calendar in the query's time zone: a day is a local day (23 or 25
     hours long when the clocks change), and a week starts on Monday. This argument is written
     as a duration; a number or a parameter there is refused.
   - `Time - Time` is an `Int` of milliseconds, and `Time ± Int` is a `Time`. So
     `(now() - _createdAt) / 1d` is an age in days.
9. **The time zone** of a query is UTC unless the query sets one. It decides what a local time
   is (`@2026-11-22` is midnight of that day there; with no zone set, the same as
   `@2026-11-22T00:00:00Z`), and where the days, weeks, months and years of `bucket`, `shift`
   and the date functions begin.
10. **`now()`** is one moment for the whole run of a query: every row sees the same.

A query whose stages are only `where`, `sort` and `limit` gives back records as they are, and is
called *record-preserving*. Any other stage gives rows that are no longer records.

## 9. In Kotlin

| For | Use |
|---|---|
| Building a query | `query("workouts") { where { … }; sortByDesc(createdAt); limit(12) }` |
| Reading text | `DamQL.parse(text)`: the query, when the text could be read, and the diagnostics |
| Reading one condition, for a search box | `DamQL.parseFilter(text)` |
| Printing | `query.toDamql()`: the text and its parameters. `toDamql(inlineLiterals = true)` writes the literals in place |
| Checking a query built in Kotlin | `query.validate()` |
| The limits | `QueryLimits` |

`toString` of a query, and of any part of one, gives its lifted text, and `toString` of a set of
parameters gives their names. Neither prints a value, and a name is printed as §5 writes it: a
character in it that could start a new line or change the direction of the text is an escape.

In `summarize { }` a line `"name" to …` with an aggregate adds the aggregate, and a group column
is handed to `by(…)`: `by("week" to bucket(createdAt, 1.weeks))`. A group column that is written
on a line of its own and not handed to `by(…)` fails with `invalid_query` when the block ends,
and a name with a value that is neither an aggregate nor an expression fails where it is
written: neither is left out of the query without a word.

## 10. Not in the language

- Regular expressions. A crafted pattern can make a backtracking matcher take exponential time.
- Joins between collections, window functions, percentiles.
- An object written as a literal, and a list made from expressions. Both come in as a parameter.
- A step on the result of a call or on a parameter (`f(x).name`, `:p[0]`).
- `limit` and `offset` from a parameter.
