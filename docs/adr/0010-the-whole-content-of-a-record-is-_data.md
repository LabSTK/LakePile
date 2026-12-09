# 0010. In a query, the whole content of a record is `_data`

- **Status:** Accepted
- **Date:** 2026-12-09
- **Version:** 0.1.5

## Context

A row that comes from a record holds the fields of the record's content, and next to them the
names that belong to the record itself: `_id`, `_createdAt`, `_ingestedAt`, `_updatedAt`. A
field of the content that has one of these names has to stay reachable. The design reached it
through the whole content, which it called `data`: `data["_id"]`.

That made `data` a word with a meaning of its own in front of every row, and `data` is one of
the most common names a field has. For the record `{"kind": "y", "data": {"kind": "x"}}` the
condition `data.kind == "x"` would have read the `kind` of the content, found `"y"`, and given
nothing, silently. The field itself would have been `data.data`.

The owner decided on 2026-12-09, when the plan for the query language was discussed: no
`data.data`; the special name gets the mark the other special names have.

## Decision

The whole content of a record is `_data`. The names that belong to a record are five, and all
of them start with `_`: `_id`, `_createdAt`, `_ingestedAt`, `_updatedAt` and `_data`. Every
other name is a field of the content, `data` among them.

A field of the content that has one of the five names is reached as `_data._id`, and the
content's own field `_data` as `_data._data`.

## Consequences

- No name without `_` in front is special in a query. An application that keeps a field called
  `data` reads it as `data`.
- An application can keep its fields clear of the five names by not starting a name with `_`.
- `docs/spec/damql.md` §1 states the rule. The design documents that said `data["_id"]` are
  corrected.
- The builders in Kotlin offer `createdAt`, `ingestedAt` and `updatedAt`. The id and the whole
  content are written `field("_id")` and `field("_data")`: `id` and `data` are names that the
  class around a query often has for a property of its own, and inside a builder the builder's
  name would have won over it without a word.

## Alternatives considered

- **Keep `data`,** and say that a field of that name is written `data.data`. It is what the
  design had, and what the example above shows going wrong.
- **No name for the whole content.** Then a field of the content that is called `_id` could not
  be used in a query at all.
