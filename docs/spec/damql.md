# DamQL

This is the normative description of DamQL, the query language of LakePile: what a query is,
how it is written as text, how it is printed, and what is checked before it runs. Where it and
the code differ, one of them has a bug.

Status: version 0.1.11. A query can be written, checked, printed and run, and a lake runs every
part of the language. Everything here can still change between `0.x` versions.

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
only when the query runs, in the query's time zone (§8.7).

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
  | a date | `@2026-11-22` | a local time: the start of that day in the query's time zone (§8.7) |
  | a date and a time of day | `@2026-11-22T10:00:00` | a local time, in the query's time zone (§8.7) |
  | the same with `Z` or an offset | `@2026-11-22T10:00:00Z`, `@2026-11-22T12:00:00+02:00` | a literal of kind `Time` |

  The time of day is `HH:MM:SS` with an optional fraction of one to nine digits; digits beyond
  the third are cut off. The rules of the data model for RFC 3339 times apply (the date exists,
  `T` and `Z` are upper case).

  An offset has its colon: `+02:00`. A sign directly after a time of day and then two or four
  digits without a unit, `@2026-11-22T10:00:00+0200`, is a syntax fault and not a number of
  milliseconds that is added to the time. With spaces around the sign it is that number.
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
| `if` | 3 | |
| `lower`, `upper`, `trim`, `len` | 1 | |
| `concat` | 2 or more | |
| `substr` | 2 or 3 | |
| `abs`, `floor`, `ceil`, `toInt`, `toFloat` | 1 | |
| `round` | 1 or 2 | |
| `now` | 0 | |
| `time`, `year`, `month`, `day`, `weekday`, `hour` | 1 | |
| `bucket` | 2 | |
| `has` | 2 | |
| `typeOf` | 1 | |
| `count` | 0 or 1 | yes |
| `sum`, `avg`, `min`, `max`, `countDistinct`, `first`, `last` | 1 | yes |
| `argMax`, `argMin` | 2 | yes |

What each of them does is in §6.1, §6.2 and §6.3. Every function is pure: none reads a file, the
network, the environment or a clock, apart from `now`, which is the one moment the whole run of
a query shares (§8). There are no regular expressions.

A lake refuses a stage, an operator or a function it does not know. It never skips what it does
not understand, so a query written for a later version fails clearly on an earlier one.

### 6.1 What the operators do

Three things hold for every operator and every function:

- **Nothing fails because of what a record holds.** Given a value of a kind it does not take,
  an operator or a function gives null, or `false` where its answer is true or false.
- **A missing argument counts as null.** Only `exists` and `typeOf` tell the two apart. So an
  operator or a function never gives missing: `if` gives null when the value it chooses is
  missing.
- **A result that no value can hold is null:** a whole number outside 64 bits, a fractional
  number that is not finite, a time outside the years 0000 to 9999.

| Operator | Gives |
|---|---|
| `a or b` | `true` when `a` is true or `b` is true, otherwise `false`. §8 rule 1 says what counts as true |
| `a and b` | `true` when `a` is true and `b` is true, otherwise `false` |
| `not a` | `true` when `a` is not true, otherwise `false`. So `not null` and `not 5` are `true` |
| `a == b` | `true` when the two stand at the same place in the order of the data model, a missing one counting as null. So two numbers are equal when they are the same number (`1 == 1.0`), two lists item by item, two objects field by field whatever the order of their fields, and two values of different kinds never |
| `a != b` | what `not (a == b)` gives |
| `a < b`, `a <= b`, `a > b`, `a >= b` | `true` when both are numbers, both are texts or both are times, and the order of the data model puts them that way. Otherwise `false` (§8 rule 3) |
| `a =~ b` | `true` when both are texts that are the same once each is in lower case, as `lower` makes it |
| `a in b` | `true` when `b` is a list and `a == item` holds for one of its items |
| `a contains b`, `a startsWith b`, `a endsWith b` | `true` when both are texts and `b` stands somewhere in `a`, at its start, or at its end, once each is in lower case. An empty `b` is found in every text |
| `a like b` | `true` when both are texts and the whole of `a` fits the pattern `b`, once each is in lower case. In a pattern `*` stands for any characters, none included, `?` for exactly one, and every other character for itself |
| the four with `CaseSensitive` | the same as the one without, with both texts as they are |
| `a + b`, `a - b`, `a * b` | for two numbers: the sum, the difference, the product. For times: below |
| `a / b` | for two numbers: the quotient, always a `Float`. `7 / 2` is `3.5` |
| `a % b` | for two numbers: what is left over when `a` is divided by `b`, with the sign of `a`. `-7 % 3` is `-1` |
| `-a` | for a number: the number with the other sign |

**Numbers.**

- Two `Int`s give an `Int` with `+`, `-`, `*` and `%`. An `Int` with a `Float` gives a `Float`:
  the `Int` is first made the nearest `Float`, which beyond 2 to the power of 53 is not always
  the same number.
- Dividing by zero gives null, with `/` and with `%`.

**Times.** `Time - Time` is the `Int` of milliseconds between the two. `Time + Int`,
`Int + Time` and `Time - Int` are the `Time` that many milliseconds later or earlier. No other
arithmetic takes a time.

**Durations.** A duration in seconds, minutes, hours, days or weeks is the `Int` of its
milliseconds wherever a value can stand: `90s` is `90000`, and `1d` is `86400000`. So
`(now() - _createdAt) / 1d` is an age in days, and `_createdAt > now() - 7d` keeps the last
seven days. A duration in months or years has no fixed length and is no number. It is refused
before the query runs (`misplaced_duration`, §7) everywhere but as the unit of `bucket`. The
hint says so, and to write a length of time in days.

**Texts.**

- A character is a Unicode code point, as in the order of the data model: an emoji outside the
  basic plane is one character. That is what `len`, `substr` and the `?` of a pattern count.
- Lower and upper case are those of Unicode, with no regard to any one language: `I` is `i`
  everywhere. A runtime knows the letters of the Unicode version it was built with, so a letter
  that Unicode added lately can keep its case on an older runtime.
- Texts are compared character by character. Two ways of writing the same letter, as one
  character or as a letter followed by an accent, are two different texts.
- `contains`, `startsWith`, `endsWith` and their `CaseSensitive` forms take time in proportion
  to the lengths of the two texts, whatever the texts hold.
- A pattern of `like` is at most **256** characters. A longer one ends the query with
  `limit_exceeded`: the time `like` takes grows with its pattern, and a pattern can come from a
  parameter or a field.
- There is no way to write a `*` or a `?` that stands for itself in a pattern. `contains`
  finds one.

### 6.2 What the functions do

| Function | Gives |
|---|---|
| `exists(x)` | `true` when `x` is there, also when it holds null; `false` when it is missing |
| `if(c, a, b)` | `a` when `c` is true, otherwise `b`. Null when the one it gives is missing (§6.1): `project x = if(c, a, b)` gives every row a column `x` |
| `typeOf(x)` | the kind of `x`, as a text: `"null"`, `"bool"`, `"int"`, `"float"`, `"text"`, `"time"`, `"list"`, `"object"`, or `"missing"` |
| `lower(t)`, `upper(t)` | the text in lower case, in upper case. For a few letters that is longer than the text was: `upper("ß")` is `"SS"`. A text grows by this at most three times, and no further when the function is used on its own result |
| `trim(t)` | the text without the white space at its two ends: the space, the tab, the line ends, and the other characters that Unicode calls white space |
| `len(x)` | of a text, the number of its characters; of a list, the number of its items |
| `concat(a, b, …)` | the texts, joined. Null when one of them is not a text. It is the one function that can make a text longer without end, so what it makes is held to the limit `memoryBytes` (§8.4), in bytes of UTF-8: a longer text ends the query with `limit_exceeded` |
| `substr(t, start)`, `substr(t, start, length)` | the part of the text that begins at the character `start`, counted from 0, and is `length` characters long or runs to the end. A part that would reach beyond the end stops there, and a `start` beyond the end gives the empty text. Null when `start` or `length` is below 0 or is no `Int` |
| `abs(n)` | the number without its sign |
| `floor(n)`, `ceil(n)` | the nearest whole number that is not above `n`, not below `n`, as an `Int` |
| `round(n)` | the nearest whole number, as an `Int`. A number halfway between two goes away from zero: `round(2.5)` is `3`, and `round(-2.5)` is `-3` |
| `round(n, digits)` | `n` rounded to that many digits after the point, from 0 to 15, as a `Float`: `n` times 10 to the power of `digits`, rounded as `round(n)` rounds, and divided again, each step in 64-bit floating point. An `Int` is given back as it is |
| `toInt(x)` | an `Int` as it is; a `Float` without its fraction (`3.9` is `3`, `-3.9` is `-3`); a text that is a whole number as §3.1 writes one, with or without `-` in front; a time as its milliseconds since 1970-01-01T00:00:00Z |
| `toFloat(x)` | a `Float` as it is; an `Int` as the nearest `Float`; a text that is a number as §3.1 writes one, with or without `-` in front |
| `now()` | the moment the run of the query started, a `Time`. Every row sees the same (§8 rule 10) |
| `time(x)` | a `Time` as it is; a text in the form of RFC 3339 with `Z` or an offset, as the data model reads one; an `Int` as that many milliseconds since 1970-01-01T00:00:00Z |
| `has(list, value)` | `true` when `list` is a list and `value == item` holds for one of its items |
| `year(t)`, `month(t)`, `day(t)`, `hour(t)` | of a time, the year, the month (1 to 12), the day of the month (1 to 31) and the hour (0 to 23) that a calendar and a clock in the query's time zone show at that moment, each an `Int` |
| `weekday(t)` | of a time, the day of the week in the query's time zone, an `Int`: 1 for Monday to 7 for Sunday |
| `bucket(t, unit)` | of a time, the start of the window of time that it lies in, a `Time`. The unit says how long the windows are (below) |

Whatever a row of this table does not name gives null, and `false` with `exists` and `has`:
`lower(5)` is null, and so are `len` of an object and `year` of a text.

**The windows of `bucket`.** `bucket` cuts time into windows that follow one another without a
gap, and gives the start of the one a time lies in. So every time of one window gives the same
value, which is what a `summarize` groups by. The unit is written as a duration (§3.1):

| Unit | The windows |
|---|---|
| `s`, `m`, `h`, with any amount from 1 | have that fixed length and are laid end to end from 1970-01-01T00:00:00Z. `bucket(t, 15m)` starts a window at every quarter of an hour, and `bucket(t, 6h)` at 00:00, 06:00, 12:00 and 18:00 UTC |
| `1d` | are the days of the calendar in the query's time zone: each starts with the first moment of its day there |
| `1w` | are the weeks of the calendar there, each starting with the first moment of its Monday |
| `1mo` | are the months of the calendar there, each starting with the first moment of its first day |
| `1y` | are the years of the calendar there, each starting with the first moment of 1 January |

- The windows of seconds, minutes and hours do not depend on the time zone and not on when the
  query runs: the same query cuts time the same way on every run. In a time zone that is not a
  whole number of windows away from UTC they do not start at a round time of the local clock:
  those of `6h` start at 01:00, 07:00, 13:00 and 19:00 in `Europe/Warsaw` in winter, and those
  of `1h` at half past in `Asia/Kolkata`.
- A day of the calendar is 23 or 25 hours long when the clocks change, and its window is as
  long as the day.
- Anything else in the place of the unit is refused before the query runs (`invalid_unit`, §7):
  a number, a field or a parameter; an amount of 0; an amount other than 1 of days, weeks,
  months or years; and a length of more than 2 to the power of 63 milliseconds.
- Periods that are counted back from the moment a query runs are arithmetic, not windows:
  `floor((now() - _createdAt) / 15m)` is how many quarters of an hour ago a record was made.

### 6.3 What the aggregates do

An aggregate stands in a `summarize` (§8.1) and gives one value for the rows of a group. Each
works its arguments out for every row of the group, in the order the rows come in.

| Aggregate | Gives |
|---|---|
| `count()` | the number of rows |
| `count(x)` | the number of rows in which `x` is there and not null |
| `sum(x)` | the sum of the numbers among the values of `x`. `0` when there is none |
| `avg(x)` | their sum divided by how many they are, a `Float`. Null when there is none |
| `min(x)`, `max(x)` | the value of `x` that stands first, or last, in the order of the data model. Null when there is none |
| `countDistinct(x)` | how many different values `x` has. Two values are the same when `==` holds for them |
| `first(x)`, `last(x)` | the first, or the last, value of `x` in the order the rows come in. Null when there is none |
| `argMax(by, value)`, `argMin(by, value)` | `value` of the row in which `by` is largest, or smallest, in the order of the data model. Null when no row has a `by` |

- **Every aggregate skips null and missing.** A row in which the argument is null or missing
  counts for nothing: not for `count(x)`, not as the `first`, not as the smallest. `sum` and
  `avg` also skip every value that is not a number. `argMax` and `argMin` skip the rows in
  which `by` is null or missing; the `value` of the row they choose is given as it is, and as
  null when it is missing.
- **`min` and `max` take every kind.** Over values of several kinds the order of the data model
  decides, so a number is below a time and a time below a text. Of several values that stand at
  the same place, `1` and `1.0`, the first one met is given. So it is for the rows that are
  equal in the `by` of `argMax` and `argMin`: the first of them is chosen.
- **A sum of whole numbers is exact.** The `Int`s of a group are added without a limit on the
  total while they are added, so the sum is the same in whatever order the rows come. It is an
  `Int`.
- **A sum that no `Int` can hold is null, with a warning.** An `Int` has 64 bits. When the
  total of a group lies outside them, the sum of that group is null and the result carries the
  warning `sum_too_large` (§8.3): a sum is never made approximate without a word. `avg` has no
  such limit: its answer is a `Float`.
- **A sum with a fractional number in it is a `Float`, and approximate.** The whole numbers are
  added exactly and made a `Float`, the fractional ones are added to one another in
  the order of the rows, and the two totals are added. A `Float` holds some fifteen digits, so
  such a sum can differ from the sum on paper in its last digits, and by the order of the rows
  there. `0.1` is not exactly a tenth before anything is added. An application that needs
  exact amounts, of money for example, stores whole numbers: cents. A sum or an average that
  is not finite is null, with the same warning.

## 7. Checks before a query runs

Reading a text and checking a model never fail with an exception. They give **diagnostics**.

| Part of a diagnostic | Is |
|---|---|
| `code` | one of the codes below, for programs |
| `message` | a sentence for people: what was found, what was expected, and where |
| `hint` | what to do, when there is something useful to say |
| `severity` | `error` or `warning`. Every check of this section gives an error. The warnings come with a result (§8.3) |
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
| `unknown_column` | A stage reads a column that the stages before it cannot give (§7.1). The hint names the nearest one they give, or lists up to ten of them |
| `text_for_a_field` | A text literal stands alone as an argument of an aggregate or of `exists`: `sum("minutes")`, `exists("email")`. The first adds up a text, the second asks whether the text is there, which it always is. The hint says to write the field: without quotes in a text, as `field("minutes")` in Kotlin |
| `misplaced_duration` | A duration in months or years stands where a value is expected: anywhere but as the unit of `bucket` (§6.1). The hint says that months and years are units of `bucket`, and to write a length of time in days |
| `invalid_unit` | The second argument of `bucket` is not a unit it takes (§6.2): it is no duration, its amount is 0, it is more than one day, week, month or year, or it is longer than a whole number of milliseconds can say |
| `invalid_collection_name` | The source is not a collection name an application can use (data model §7) |
| `not_record_preserving` | Records were asked for, and the query has a stage other than `where`, `sort` and `limit` |
| `query_too_long` | The text is longer than the limit `textBytes` |
| `query_too_deep` | An expression is nested deeper than the limit `nestingDepth` |
| `too_many_stages` | The query has more stages than the limit `stages` |

A message for a misspelled stage, option, function or unit suggests the nearest one
("Did you mean 'bucket'?"), and a word of another query language suggests DamQL's own
(`select`: `project`). So does a form of another language: a list in parentheses
(`type in (1, 2, 3)`), `sort by a`, `summarize … group by a`, and `count(*)`. A function that
DamQL left out says so, and what to write in its place where there is something: `coalesce`,
`integerDivide`, `shift`, `median` and `percentile`.

A lake that is handed a query with an error does not run it: it fails with `invalid_query`, or
with `limit_exceeded` for the last three codes. §8.2 says what else a lake checks before it
runs a query.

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

**A column that cannot be there.** After a `project`, a `distinct` or a `summarize` a row has the
columns that stage names, and those a later `extend` adds. They are known before the query runs,
so a stage that reads any other name is refused with `unknown_column`:

```text
from workouts | summarize n = count() by week = bucket(_createdAt, 1w) | sort wek desc | limit 2

unknown_column: Unknown column 'wek' in the sort stage, at line 1, column 79.
Hint: Did you mean 'week'?
```

- It holds for every expression of every later stage, and for the five names of a record (§1): a
  row that is no longer a record has none of them, unless a column was given the name.
- Inside one `extend` a column is there for the columns behind it, and not for the ones in front.
- Only the first name of a path is looked at. What lies below a column is not known:
  `week.x` is refused for `week` alone.
- While its rows are still records nothing is known, because a record can have any field. A
  misspelled field there gives no row and no word, apart from what §8.3 counts.
- A column that is named and has no value in any row is no fault: it is there, and missing.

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
  lake (data model §7). The limits on running a query (rows, memory, time) are in §8.4.

## 8. What a query means

These rules say what the rows of a query are, on whichever lake it runs.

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
   result (§8.3).
4. **Equality across kinds is false**, except that an `Int` and a `Float` are equal when they
   are the same number.
5. **Sorting** uses the order of the data model, in which missing stands just before null.
   `asc` puts missing and null first and `desc` puts them last, unless the key says
   `nulls first` or `nulls last`. A sort is stable: rows whose keys compare as equal keep the
   order they came in. **Grouping and `distinct`** use the same order, except that missing and
   null are one group, reported as null.
6. **Arithmetic** on anything but numbers gives null, apart from what rule 8 says of times. So
   do a whole number that overflows and a division by zero. `Int / Int` is a `Float`.
7. **Aggregates skip** null and missing. `sum` and `avg` also skip what is not a number. `min`
   and `max` use the order of the data model over what is left. `count()` counts rows, and
   `count(x)` the rows in which `x` is there and not null. The `sum` of nothing is `0`; `avg`,
   `min` and `max` of nothing are null.
8. **A duration keeps its unit**, and what it means depends on where it stands.
   - In arithmetic, `s`, `m`, `h`, `d` and `w` are an exact number of milliseconds (`1d` is
     86 400 000), an `Int`. `mo` and `y` have no fixed length and are refused there.
   - As the unit of `bucket`, `s`, `m` and `h` are fixed lengths, and `d`, `w`, `mo` and `y`
     are units of the calendar in the query's time zone: a day is a local day (23 or 25 hours
     long when the clocks change), and a week starts on Monday. This argument is written as a
     duration; a number or a parameter there is refused (§6.2).
   - `Time - Time` is an `Int` of milliseconds, and `Time ± Int` is a `Time`. So
     `(now() - _createdAt) / 1d` is an age in days.
9. **The time zone** of a query is UTC unless another is given (§8.7). It decides what a local time
   is (`@2026-11-22` is the start of that day there; with no zone set, the same as
   `@2026-11-22T00:00:00Z`), where the days, weeks, months and years of `bucket` begin, and
   what `year`, `month`, `day`, `weekday` and `hour` give. §8.7 has the rules.
10. **`now()`** is one moment for the whole run of a query: every row sees the same.
11. **The order of rows.** `from` gives the rows of a collection in the order in which the lake
    first stored their records: by `_ingestedAt`, the earliest first, and records with the same
    `_ingestedAt` by `_id`, as the data model orders texts. A record that is changed keeps its
    place. One that is deleted and written again is a new record and comes last. Every stage
    but `sort` keeps the order of the rows it lets through. So a query without a `sort` answers
    in the order of arrival, `limit 5` alone gives the five records that arrived first, and the
    rows that a `sort` finds equal stay in the order of arrival. A query on one lake therefore
    gives its rows in one order, whatever runtime the lake is on. `_ingestedAt` is each lake's
    own (data model §4): in a lake that was filled from an export, the order of arrival is the
    order in which the export was read.

A query whose stages are only `where`, `sort` and `limit` gives back records as they are, and is
called *record-preserving*. Any other stage gives rows that are no longer records.

### 8.1 What each stage does

| Stage | Does |
|---|---|
| `where c` | lets through the rows for which `c` is true |
| `extend n = e, …` | gives each row a column `n` with the value of `e`. A column of that name is replaced where it stands, and a new one is added at the end. The columns are worked out from left to right, and each sees the ones before it: after `extend a = 1, b = a + 1`, `b` is `2` |
| `project …` | gives rows with exactly the columns it names, in that order. Each is worked out from the row as it came in, so `project a = b, b = a` swaps the two |
| `distinct …` | gives one row for each different combination of the values of its columns, with exactly those columns, at the place of the first row that had the combination. Two values are the same here when `==` holds for them, and of two that are the same the first one met is reported |
| `sort k, …` | puts the rows in the order of its first key; rows that are equal in it in the order of the next key, and so on (rule 5). Rows that are equal in every key keep the order they came in |
| `limit n offset m` | drops the first `m` rows and lets the next `n` through |
| `summarize a, … by g, …` | puts the rows into groups, and gives one row for each group: the group columns `g, …` with the values the group has in them, and then one column for each aggregate `a, …` with what it gives for the rows of the group (§6.3) |

- **The groups of a `summarize`.** Two rows are in one group when `==` holds between their
  values of every group column, a missing one counting as null (rule 5). The groups come in the
  order in which the first row of each came in. Of the values that are the same, `1` and `1.0`,
  the one of that first row is given, and a missing one is given as null. So every row of a
  `summarize` has all its columns.
- **A `summarize` without `by`** takes all rows as one group and gives exactly one row, also
  when no row comes in: `count()` is then `0`, `sum(x)` is `0`, and every other aggregate is
  null. With `by` and no row coming in, it gives no row.

- **A column that is missing.** When the expression of a column of `extend` or `project` is
  missing, the row has no such column afterwards. Missing is not a value; null is one, and
  stays. `distinct` reports a missing value as null (rule 5), so each of its rows has all its
  columns.
- **Reading a path.** `a.b` is the field `b` of `a` when `a` is an object that has one. `a[2]`
  is the third item of `a` when `a` is a list that has one. Every other step gives missing: a
  field of something that is no object, an index beyond the end of a list.
- **A record as a row.** In a result (§8.3) a row that is still a record has the four names
  `_id`, `_createdAt`, `_ingestedAt` and `_updatedAt` first, and then the fields of its content
  in their order. `_data` is not written out: it would repeat the content.
- **A field of the content that has a name of a record.** Five names belong to a record (§1):
  those four and `_data`. A field of the content that has one of the five is not written out in
  such a row either. In a query the name means the record's own, and a column of that name
  would mean one thing in the result and another in the query that gave it. The field is
  reached through `_data` (`_data._id`, `_data._data`), and `project` gives it another name. A
  column that an `extend` gives one of these names is a column like any other from there on.

### 8.2 Running a query

A lake runs a query on the records it holds at the moment the run starts. A write that is made
while the query runs changes nothing of what the query sees.

**What is checked first.** Before a record is read, the lake reads the text (§3) and makes the
checks of §7 with the parameters it was given: a parameter that the query uses and that was not
given is an `unknown_parameter`. A parameter that is given to a query and not used is no fault:
one set of parameters can serve several queries. The condition of a `deleteWhere` is stricter
(§8.6). The lake then makes six checks of its own:

| Code | When |
|---|---|
| `missing_source` | A query without a source is handed to a lake. The hint says to start it with `from`, or to hand it to a collection |
| `wrong_source` | A query that names one collection is handed to another |
| `unknown_time_zone` | The time zone of the query or the condition is one that this lake does not know (§8.7). The hint names the nearest one it knows, or says how a zone is named |
| `conflicting_time_zone` | The query sets a time zone, and another was handed over next to it (§8.7) |
| `always_true` | A condition that is handed to `deleteWhere` is true without looking at a record (§8.6) |
| `unused_parameter` | A parameter was given to `deleteWhere` and its condition does not use it (§8.6) |

A query with an error is not run, and no record is read. The call fails with `invalid_query`,
or with `limit_exceeded` for the three limits of §7.2. The failure carries all the diagnostics,
and its message and hint are those of the first.

**Rows or records.** A query is run in one of two ways:

| Asked of | Gives | Takes |
|---|---|---|
| a lake (`query`) | rows, with what §8.3 says about them | any query that names its source |
| a collection (`find`) | the records themselves, in the order of the query | a record-preserving query without a source, or with that collection as its source. Any other query is a `not_record_preserving`, with a hint to ask the lake |

A query without a stage gives every record of its collection.

### 8.3 The result

| Part | Is |
|---|---|
| `columns` | the names of the columns, in order. After a `project`, a `distinct` or a `summarize`: the names that stage gives (of a `summarize` the group columns, then the aggregates), then those a later `extend` adds, whether or not a row has a value for each. For rows that are still records: the four names of a record, then every other name that a row has, in the order in which the rows first have them |
| `rows` | the rows, in the order of the query: each an object with the columns it has |
| `statistics` | `rowsScanned`, how many rows the lake read from the collection; `rowsReturned`, how many rows the result has; and `kindMismatches`, the comparisons that could not be made (below) |
| `warnings` | diagnostics of severity `warning`. A result with a warning is the whole and right answer to the query as it was written; the warning says that the query may not be what was meant |

**Comparisons that could not be made.** Rule 3 makes a comparison false when its two sides are
not of a kind, and says nothing. So a lake counts. For each `==`, `<`, `<=`, `>` and `>=` of a
query it counts the rows in which the comparison was false for the kinds of its sides alone:
both sides held a value other than null, and the two could not be compared. For `==` that
means two different kinds, an `Int` and a `Float` apart; for the other four, anything but two
numbers, two texts or two times.

- The statistics have one entry for each such comparison and each pair of kinds it met: the
  comparison, the two kinds as `typeOf` names them, and the number of rows.
- A comparison is counted in the rows in which it was worked out. `and` and `or` do not work
  out their right side when the left one decides, and `if` works out only the one of its two
  values that it gives.
- When such a comparison was true for no row of the run, the result carries a warning with the
  code `kind_mismatch`. It names the comparison, the two kinds it met most often and in how
  many rows, and its hint says what probably was meant: for a time and a text, to hand the
  value over as a time; for a time and a number, that a time is written with `@` in front
  (`_createdAt >= 2026-10-25` compares with the number 1991).
- A comparison is named as the query prints it without its values (§9) and, when the query came
  from text, by its place in the text.
- The statistics have every comparison.

**Sums that were too large.** A `sum` whose total no `Int` can hold, or that is not finite, is
null for its group (§6.3). For each such `sum` or `avg` of a query the result carries one
warning with the code `sum_too_large`. It names the column and says in how many groups the
value is null for this reason, and its hint says how to get an approximate total:
`sum(toFloat(x))`.

A result carries at most **100** warnings: the first hundred, comparisons before sums, each
kind in the order of the query.

A query that hands over a time as a text gets no rows, and is told why:

```text
from events | where happenedAt >= :since          since is the text "2026-11-01T00:00:00Z"

kind_mismatch: The comparison happenedAt >= :since was true for no row: in 300 rows it compared
a time with a text in the where stage, at line 1, column 32.
Hint: A time and a text are never in order. Give the value as a time: @2026-12-01 in a text, an
Instant as a parameter. time(…) takes a text in its full form only: "2026-12-01T00:00:00Z".
```

### 8.4 Limits on running a query

| Limit | Bounds | Default | Hard maximum |
|---|---|---|---|
| `rowsScanned` | the rows a query reads from its collection | 10 000 000 | 1 000 000 000 000 |
| `rowsReturned` | the rows of a result, and the records of a `find` | 10 000 | 1 000 000 |
| `memoryBytes` | the data a query holds at one time: the rows that a `sort` or a `distinct` keeps, the keys that a `sort` has for its rows, the groups of a `summarize` with what their aggregates hold, the rows of the result, and what the query makes for the row it is at | 64 MiB | 1 GiB |
| `runTime` | how long a query runs | 30 seconds | 1 hour |

- A query that goes beyond a limit ends with `limit_exceeded`. The message names the limit and
  its value, and the hint says what to do: narrow the query, add a `limit`, or open the lake
  with a higher limit.
- **It gives nothing.** There is no result that was cut off at the limit: such a result could
  be taken for the whole answer. For the same reason a query has no `limit` unless it says one.
  A query without `limit` gives all its rows, or fails.
- **The rule.** Nothing is made, copied or measured before it is counted. What a query holds and
  what it makes count together against `memoryBytes`, and the work of both against `runTime`. The
  points below say what that comes to.
- **What is counted as memory.** The size of a row is counted as the data model counts the size
  of a record (§7 there): the bytes of its columns as compact JSON. A row that is still a record
  counts for its content, its id, and 160 bytes for its names and times. That counts the data.
  The memory a runtime needs to hold it is several times as much.
- **The keys of a sort.** A `sort` holds, next to each row, a place for each of its keys, which
  counts 16 bytes for each key of each row. The value of a key that is a field of the row
  (`sort minutes`, `sort route.name`) is held by the row already and counts nothing more. Nor
  does the value of a key that is the same for every row, which is held once. The value of every
  other key, one that is worked out for the row (`sort concat(first, last)`), counts as the bytes
  of its JSON for as long as the sort holds the row.
- **What a `distinct` and a `summarize` remember.** A `distinct` holds the values of every row
  it gives, to tell the next from them. A `summarize` holds its groups. Each such row, and each
  group, counts as the bytes of the JSON of its values and 64 bytes more: many small things
  take room too. An aggregate of a group counts 32 bytes, and what it holds besides: `min`,
  `max`, `first`, `last`, `argMax` and `argMin` the JSON of the value they hold at the moment,
  and `countDistinct` every different value it has met, each with 64 bytes more. So a
  `summarize` over a column with a different value in every row ends with `limit_exceeded`
  where it would otherwise fill the memory of its device.
- **What a query makes** counts too, together with what it holds: the text that `concat`,
  `upper`, `lower`, `trim` or `substr` makes, in bytes of UTF-8, and the copy that a `distinct`, a
  `summarize` or a `countDistinct` has to make of a list or an object to tell it from others.
  It copies one only when a fractional number in it is whole: `1.0` is the same as `1`.
  - What is made for a row counts until the query goes on to the next row, or until a `sort`, a
    `distinct`, the groups of a `summarize` or the result takes the row: from then on the row
    counts as held, and what was made for it and is not in it counts no longer.
  - What is the same for every row is made once, before the first row is read, and counts until
    the query ends. A query over an empty collection can therefore go beyond the limit.
  - A text is counted before it is made. Of `upper` and `lower` the text that goes in is counted
    first, and the difference after: for a few letters the text that comes out is longer, at most
    three times in all (§6.2).
  - `trim` and `substr` make no text when they give back the one they were given.
  - One text of `concat` that is larger than the limit has a message of its own.
  - What an operator makes on its way and lets go of before it answers is not counted: the lower
    case of the two texts of `contains`, or the characters that `like` goes through. It is one
    operation at a time, on texts that are counted.
- A `sort` that is directly followed by a `limit` keeps only the rows that the `limit` lets
  through and the ones it drops in front of them, with their keys. So the five largest of a
  million rows hold five rows, not a million.
- **Time** is measured by a clock that only runs forward. A lake counts the work of a run, and
  each time so much work is done it looks at the clock, wherever the run is: between two rows,
  inside one row, in the middle of a long `like`, and while it works out what is the same for
  every row, before the first row is read. Work is:
  - a row that is read from the collection;
  - a row that comes into a stage, by the number of parts the expressions of the stage have;
  - the characters of a text that an operator or a function reads;
  - the steps that `like` takes to fit a text to a pattern;
  - the items of a list that `in` or `has` looks through;
  - a comparison of two values, by the length of the shorter of two texts: of `==`, `!=`, `<`,
    `<=`, `>` and `>=`, of `in` and `has`, of a `sort`, of a `distinct`, and of `min`, `max`,
    `argMax` and `argMin`;
  - the values that a `distinct` tells apart, that a `summarize` groups by and that
    `countDistinct` counts, by the length of a text, and by the number of values in a list or an
    object with the lengths of their texts and names;
  - the items of a list that `_id` is looked for in, once more for each such condition of the
    first `where` stages: a hint for storage is made of them (§8.5);
  - measuring what is held or copied, by the bytes it counts as memory: the value that `min`,
    `max`, `first`, `last`, `argMax`, `argMin` or `countDistinct` takes to hold, each time it
    takes one; the keys that a `sort` works out for a row; and a row that a `sort`, a `distinct`,
    a `summarize` or the result takes to hold. A row is measured column by column, and each column
    is counted before the next is measured. A row of more bytes than `memoryBytes` is not measured
    to its end;
  - the columns that an `extend` sets.

  So a query ends a moment after its time is up, not at that instant, whatever it is made of
  and however few rows it reads. What is not interrupted is one operation on one text other
  than `like` (a search, a change of case, a join), measuring one value, and telling one row from
  the rows before it. A query can overrun its time by one pass over the longest text, the largest
  value or the largest row it holds, none of which is larger than `memoryBytes`, or than the
  largest value among its parameters.
- A caller that gives up is obeyed at the same looks: when the call is cancelled, the query
  ends a moment's work later, also in the middle of a row.
- The four are set when a lake is opened, together with the three of §7.2, each between 1 (one
  millisecond for `runTime`) and its hard maximum. A lake reports them.
- They hold for every way of running a query: `query`, `find`, `explain`, and the search of
  `deleteWhere` (§8.6). An explanation gives no rows, so `rowsReturned` does not hold for it.

### 8.5 Explain

`explain` runs a query as `query` does and gives, in place of the rows, what the lake did:

| Part | Is |
|---|---|
| `steps` | what the lake did, in order. Each step has a kind, the part of the query it carries out as DamQL text, a note where there is more to say, the number of rows that came into it and the number that left it |
| `text` | the query and its steps as text for a person |
| `statistics`, `warnings` | as in a result (§8.3) |

| Kind of step | Does |
|---|---|
| `read` | reads the rows of the collection: in the order of arrival, or from the last arrival back |
| `where`, `extend`, `project`, `distinct`, `summarize`, `sort`, `limit` | what the stage of that name does (§8.1) |
| `top` | a `sort` and the `limit` after it as one step, which keeps only the rows it will give |

The note of a `read` step says in which direction it read, and which names the lake gave its
storage a hint on so that it could skip records: `_id`, a range of `_ingestedAt` or of
`_createdAt`, a range of another field at the top of the content. Storage may skip on these or
not. Every condition of the query is still checked on every row that is read.

**What a lake may do to answer sooner.** This is the whole list for this version, and none of
it changes the rows of a result or their order:

- tell its storage what the first `where` stages ask for, as above;
- leave out a `sort` by `_ingestedAt asc` alone, which is the order the rows have already;
- read from the last arrival back when the query sorts by `_ingestedAt desc` alone, and stop
  reading as soon as its `limit` has its rows;
- stop reading as soon as a `limit` has its rows, when no `sort` and no `distinct` stands in
  front of it;
- carry out a `sort` and the `limit` after it as one `top` step;
- move a `limit` in front of an `extend` or a `project`;
- work out once what is the same for every row: a part of an expression that reads no field.

```text
from workouts
| where activity == "run" and distanceKilometers > :minimum
| sort distanceKilometers desc
| limit 5

1. from workouts, in the order of arrival; hints for storage on activity, distanceKilometers: 1204 rows
2. where activity == "run" and distanceKilometers > :minimum: 1204 rows in, 87 out
3. sort distanceKilometers desc | limit 5, as one step that holds 5 rows at most: 87 rows in, 5 out

Rows read: 1204. Rows returned: 5.
```

```text
from workouts
| sort _ingestedAt desc
| limit 5

1. from workouts, from the last arrival back: 5 rows
2. limit 5: 5 rows in, 5 out

Rows read: 5. Rows returned: 5.
```

- The wording and the layout of the text are for people and can change. A program reads
  `steps`.
- **What an explanation shows.** A literal that stands in the query is shown as it stands
  there. A parameter is shown by its name, never by its value. Of the records only counts are
  shown.

### 8.6 Deleting by a condition

`deleteWhere` on a collection deletes the records for which a condition is true, and gives back
how many it deleted. The condition is one expression, as it stands after `where`.

- The lake first finds the records, at one moment, as a query with that `where` would: with the
  checks of §8.2 and within the limits `rowsScanned`, `memoryBytes` and `runTime` (§8.4). It
  deletes nothing before it has found them all.
- Then it deletes each as `delete` does. More of them than one batch holds (`batchOperations`,
  data model §7) are deleted in several steps, each of which happens as a whole. When the call
  fails halfway, calling it again deletes the rest.
- **A record that the search found is deleted by its id,** whatever became of it since. Other
  writes can happen between the moment of the search and the delete. A record that was written
  again in between is deleted with what it holds by then, also when the condition is no longer
  true for it. One that was deleted and written again under the same id is deleted too: the
  mark is the id. One that was deleted in between and not written again is not counted in the
  number that comes back.
- **A condition that is true without looking at a record is refused** (`always_true`): `true`,
  `1 == 1`, a parameter that holds `true`, `x or true`. It would empty the collection, and
  nobody should do that by a slip. The hint names `clear()`, which says what it does. To decide
  it, the lake works out every part of the condition that reads no field, takes `x or true` as
  `true` and `x and true` as `x`, and looks whether `true` is left. It does not find every
  condition that happens to hold for all records: `_id == _id` is not refused.
- **A parameter that is given and not used is refused** (`unused_parameter`), before a record is
  read. `owner == :owner` deletes the records of one owner. With the colon forgotten,
  `owner == owner` compares the field with itself and is true for every record. The value that
  was handed over and went nowhere gives the slip away. It is looked for when nothing else is
  wrong with the condition, and there is one diagnostic for each such parameter.
- **A condition has no `set` line.** Its time zone is handed over next to it (§8.7), and is UTC
  when none is. It decides what a time without a zone in the condition means, and so what is
  deleted: `_createdAt < @2026-01-01` is everything made before midnight in UTC, and with
  `Europe/Warsaw` next to it everything made before midnight in Warsaw, an hour earlier. A time
  with `Z` or an offset, and a time in a parameter, are moments and mean the same in every zone.

### 8.7 The time zone

A query has one time zone. It is UTC unless another is given, in one of two ways:

- **The query sets it:** `set timeZone = "Europe/Warsaw"` as the first line of a text,
  `timeZone = "Europe/Warsaw"` in a query built in Kotlin.
- **It is handed over next to the text,** as a value, like a parameter. Every call that takes a
  text takes it: `query`, `explain`, `find` and `deleteWhere`. This is the way for a zone that
  an application holds as a value, such as that of its user: a value is never written into the
  text of a query. `deleteWhere` takes it for a condition built in Kotlin too.

A zone that is handed over holds for a text that sets none. When the text sets one, the two have
to be the same: if they differ, also when one of them is `UTC`, the query is refused with
`conflicting_time_zone`.

What a zone is and does:

- **A time is a moment, and has no zone.** `happenedAt > @2026-11-22T10:00:00Z` means the same
  in every query. The time zone decides only three things: what moment a local time is, where
  the days, weeks, months and years of `bucket` begin, and what `year`, `month`, `day`,
  `weekday` and `hour` give.
- **Which names there are.** `UTC`, and every name that the zone database of the device lists
  on which the lake runs: the names of the IANA database, `Europe/Warsaw`, `America/New_York`.
  A name is written exactly as it is listed, capitals included. An offset such as `+02:00` is
  no time zone of a query: it knows of no summer time. Any other text is refused before the
  query runs, with `unknown_time_zone` (§8.2) and the nearest name the lake knows. A text of
  four characters or fewer gets a near name only when it differs from one in the case of its
  letters alone (`utc`): among names that short, one changed letter is another zone, hours away
  (`EST` and `EET`). For three or four capital letters the hint says that an abbreviation is no
  time zone here. One that the database of the device does list, such as `CET`, is a name like
  any other.
- **A local time** (`@2026-11-22T10:00:00`) is the moment at which a clock in the time zone
  shows that date and time of day. A date alone (`@2026-11-22`) is the first moment of that day
  there.
- **On a day the clocks change** a local time can name no moment, or two:
  - A time that the clock skips is moved forward by what was skipped. In `Europe/Warsaw` the
    clock goes from 02:00 straight to 03:00 on 2026-03-29, so `@2026-03-29T02:30:00` is the
    moment at which the clock there shows 03:30.
  - A time that the clock shows twice is the earlier of the two. In `Europe/Warsaw` the clock
    goes from 03:00 back to 02:00 on 2026-10-25, so `@2026-10-25T02:30:00` is the first 02:30
    of that night.
  - A day whose midnight is skipped starts with its first moment: the window of `bucket(t, 1d)`
    and a date alone both start there.

  No query fails because of a date.
- **The rules of a time zone come from the device.** When summer time starts in a zone is in
  the zone database of the system the lake runs on, and governments change it. Two devices can
  therefore disagree about a date that lies after the older of their two databases was made,
  and one can know a name that the other does not. For dates in the past they agree.
- A local time whose moment lies outside the years 0000 to 9999 is null, as every time that no
  value can hold (§6.1).

A week of runs, as people in Warsaw count their weeks:

```text
set timeZone = "Europe/Warsaw"
from workouts
| where activity == "run" and _createdAt >= @2026-10-01
| summarize runs = count(), kilometers = sum(distanceKilometers) by week = bucket(_createdAt, 1w)
| sort week asc
```

The week of Monday 2026-10-19 comes back as `2026-10-18T22:00:00.000Z`, which is midnight in
Warsaw while summer time lasts, and the week after as `2026-10-25T23:00:00.000Z`: between the
two the clocks went back, so the week of the 19th is an hour longer than seven days.

## 9. In Kotlin

| For | Use |
|---|---|
| Building a query | `query("workouts") { where { … }; sortByDesc(createdAt); limit(12) }` |
| Setting its time zone | `query("workouts") { timeZone = "Europe/Warsaw"; … }` |
| Handing a time zone over next to a text | `lake.query(text, "name" to value, timeZone = zone)`, and the same for `explain`, `find` and `deleteWhere`; `collection.deleteWhere(timeZone = zone) { … }` |
| Reading text | `DamQL.parse(text)`: the query, when the text could be read, and the diagnostics |
| Reading one condition, for a search box | `DamQL.parseFilter(text)` |
| Printing | `query.toDamql()`: the text and its parameters. `toDamql(inlineLiterals = true)` writes the literals in place |
| Checking a query built in Kotlin | `query.validate()` |
| Running a query for rows | `lake.query(text, "name" to value)` or `lake.query(query)`: a `QueryResult` with `columns`, `rows`, `statistics` and `warnings` |
| Running a query for records | `collection.find(text, "name" to value)`, `collection.find { … }`, or `collection.find()` for every record: a `List<PileRecord>` |
| Deleting by a condition | `collection.deleteWhere(text, "name" to value)` or `collection.deleteWhere { … }`: the number of records deleted |
| Seeing what a query did | `lake.explain(text)` or `lake.explain(query)`: a `QueryExplanation` with `steps`, `text`, `statistics` and `warnings` |
| The limits | `QueryLimits`. They are set when a lake is opened, `LakePile.inMemory { queryLimits = QueryLimits(rowsReturned = 100_000) }`, and `lake.info().queryLimits` reports them |
| A query that is refused | a `LakePileException` with the code `invalid_query` or `limit_exceeded`, and its `diagnostics` |
| Seeing what a collection holds | `collection.describe()`: its fields, with the kinds of value in each ([data model](data-model.md) §9) |

`toString` of a query, and of any part of one, gives its lifted text, and `toString` of a set of
parameters gives their names. Neither prints a value, and a name is printed as §5 writes it: a
character in it that could start a new line or change the direction of the text is an escape.

In `summarize { }` a line `"name" to …` with an aggregate adds the aggregate, and a group column
is handed to `by(…)`: `by("week" to bucket(createdAt, 1.weeks))`. A group column that is written
on a line of its own and not handed to `by(…)` fails with `invalid_query` when the block ends,
and a name with a value that is neither an aggregate nor an expression fails where it is
written: neither is left out of the query without a word. Nor is an aggregate that went into no
column, such as `sum(field("km"))` on a line of its own: it fails with `invalid_query` too.

**What a block refuses.** A block of Kotlin gives its last line. In `where { }` and in
`deleteWhere { }` that line is the condition, so a condition on a line in front of it would be
left out, and a `deleteWhere` would delete records that nobody meant:

```text
notes.deleteWhere {
    field("kind") eq "draft"          left out, and refused for it
    field("owner") eq "ann"
}
```

- A comparison, an `and`, an `or`, a `not`, an `exists` or a `has` that was built in the block and
  is no part of what the block gives fails with `invalid_query` when the block ends. The hint says
  to join the lines with `and`.
- The same holds for a condition that is built in front of an `if` and used in one of its branches
  only. It is built inside that branch.
- **A condition goes into `where { }`.** One that is written straight into the block of `query` or
  `find`, or into the block of an `extend`, a `project`, a `distinct`, a `summarize` or a `sort`
  without becoming a column, a group, an argument or a key, fails with `invalid_query`:
  `notes.find { field("kind") eq "draft" }` would give every record. A condition that is built in
  front of a stage and used in it is part of the query.
- A field, a function or an operator of arithmetic on a line of its own is no condition, and is
  not looked for.
- A comparison whose left side is a comparison, or the result of `and` or `or`, fails where it is
  written: `field("km") gte 1 lte 10` and `field("a") eq 1 and field("b") gt 2`. Kotlin reads them
  as queries that mean something else. A condition is compared on purpose by writing it on the
  right-hand side: `field("done") eq (field("km") gt 5)`.

### Running a query

Every call that runs a query takes it as text or as a query built in Kotlin, and its parameters
as pairs of a name and a value or as `QueryParams`.

```kotlin
val lake = LakePile.inMemory()
val workouts = lake.collection("workouts")

// Rows, from text. The values are handed over next to the text, by name.
val longest =
    lake.query(
        """
        from workouts
        | where activity == :activity
        | sort distanceKilometers desc
        | limit 5
        """,
        "activity" to "run",
    )
for (row in longest.rows) println(row)

// The same rows, from a query built in Kotlin.
val sameRows =
    lake.query(
        query("workouts") {
            where { field("activity") eq "run" }
            sortByDesc("distanceKilometers")
            limit(5)
        },
    )

// Records of one collection. The collection is the source, so the query names none.
val runs: List<PileRecord> =
    workouts.find("where activity == :activity | limit 20", "activity" to "run")
val sameRuns = workouts.find { where { field("activity") eq "run" }; limit(20) }
val everything = workouts.find()

// Deleting by a condition.
val deleted: Long = workouts.deleteWhere("activity == :activity", "activity" to "test")
workouts.deleteWhere { field("activity") eq "test" }

// What a query did.
println(lake.explain("from workouts | sort _ingestedAt desc | limit 5").text)
```

- `find { … }` takes what `query("…") { … }` takes, and `deleteWhere { … }` what `where { … }`
  takes. Neither names the collection: it is the one the call is made on.
- `find` gives records, so it has no place for statistics and warnings. `lake.explain` with the
  same query, and the collection as its source, shows them.
- `toString` of a result gives its numbers of columns and rows, and `toString` of an
  explanation the kinds of its steps with their counts. Neither prints a value, so both can be
  logged. The `text` of an explanation shows the query with its literals in place, and whoever
  prints it decides where it goes.

## 10. Not in the language

- Regular expressions. A crafted pattern can make a backtracking matcher take exponential time.
- Joins between collections, window functions, percentiles.
- Moving a time by months or years of the calendar: the same day next month, a year later. A
  length of time is added and subtracted: `_createdAt + 7d`, `now() - 30d`. An application
  that needs a date of the calendar works it out from what a query gives.
- Windows of `bucket` of several days, weeks, months or years: a fortnight, a quarter.
- A decimal number that is exact in a sum. A `Float` is a binary fraction (§6.3).
- A time zone given as an offset.
- An object written as a literal, and a list made from expressions. Both come in as a parameter.
- A step on the result of a call or on a parameter (`f(x).name`, `:p[0]`).
- `limit` and `offset` from a parameter.
- Turning a number or a time into a text. `concat` joins texts only.
- A function for the first of several values that is not null, and one that divides whole
  numbers. `if(a != null, a, b)` and `floor(a / b)` do the same.
- A `*` or a `?` that stands for itself in a pattern of `like`.
