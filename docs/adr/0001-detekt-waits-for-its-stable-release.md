# 0001. detekt waits for its stable 2.0 release; the compiler's extra checks come first

- **Status:** Accepted (owner, 2026-12-02)
- **Date:** 2026-12-02
- **Version:** 0.1.0

## Context

The design puts two code quality tools into `check`: ktlint, through Spotless, and detekt.

On the toolchain of this repository (Gradle 9.9.3, Kotlin 2.4.21, Gradle running on Java 25),
tried in a scratch project on 2026-12-02:

- **detekt 1.23.8**, the last release of the 1.x line (February 2025), cannot run. The Kotlin
  2.0.21 compiler it embeds stops on the Java version (`IllegalArgumentException: 25.0.5.1`), and
  its Gradle plugin uses methods that Gradle will remove. It could only run on a second, older
  JDK, outside Gradle's own process.
- **detekt 2.0.0-alpha.7** (2026-11-29) works: it read Kotlin 2.4 syntax, reported findings,
  added no deprecation and worked with the configuration cache. But it is an alpha. There have
  been eight alphas since September 2025 and no beta. The 2.0.0 milestone of its issue tracker
  had 29 open issues and no date, and no roadmap was found.

## Decision

`check` does not run detekt for now.

In its place the convention plugins switch on the Kotlin compiler's own extra checks
(`extraWarnings`), for every module and every target. They report unused and never-read values
and redundant code. Warnings are already errors, so a finding fails the build.

detekt is adopted when 2.0.0 is released as a stable version. Its state is looked at again at
the start of each phase, with the other versions.

## Consequences

- No new dependency, and nothing in the build depends on a pre-release.
- Until detekt arrives there are no limits on complexity (long or deeply nested functions), no
  configurable bans (for example on calling the system clock directly), and none of its rules
  for likely bugs, exception handling and coroutines. Reviews have to look for those.
- When detekt is adopted, the code written until then gets one clean-up pass.
- No security control changes: detekt has no security rules.

## Alternatives considered

- **Adopt 2.0.0-alpha.7 now**, pinned and checksum-verified. It works, and the first product code
  would be written against it. Not chosen, because nothing says when 2.0 becomes stable and an
  alpha may change its rules and configuration from one version to the next.
- **Run 1.23.8 on JDK 21 through its command-line tool.** Every machine would need a second JDK,
  and that line cannot read current Kotlin. Not chosen.
- **Neither tool.** Not chosen: the compiler's checks cost nothing and catch real mistakes.
