# 0006. Property tests run on a runner of our own

- **Status:** Accepted (owner, 2026-12-06)
- **Date:** 2026-12-06
- **Version:** 0.1.3

## Context

The design names `kotest-property` for the property tests, and 0.1.2 used it. It brought about
sixty artifacts onto the test classpath, among them a terminal library, an XML library and JNA,
and the type that carries a seed is marked experimental. Of all that, two things were used: a
runner that takes a seed, and `arbitrary { }` around generators that were plain functions over
`kotlin.random.Random` anyway. Nothing was shrunk.

## Decision

`lakepile-testkit` has its own `checkProperty(seed, generator, iterations) { }`, and a generator
is a function from a `Random` to a value. Every round draws its value from a random source of
its own; the first round's is seeded with the seed of the run. A failure names the round, the
value and the seed of that round, so that the one round can be run again alone.

`kotest-property` is out of the build, and its components are out of the verification metadata.

## Consequences

- The test classpath is the Kotlin test library, the coroutine test library and what the
  libraries themselves need.
- There is no shrinking: a failure shows the value as it was drawn. The generators draw small
  values and the edge cases by name, which is what made the failures of 0.1.2 readable.
- The runner is some thirty lines, with a test of its own (`CheckPropertyTest`).
- A later phase that needs a generator of queries writes it as a function over `Random`.

## Alternatives considered

- **Keep `kotest-property`.** It works. It widens what runs on a developer's machine during
  tests for two functions' worth of use, against the project's rule of forty lines of own code
  before a dependency.
