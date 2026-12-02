# Changelog

Every version of LakePile is listed here, newest first.

The `0.x` versions are development versions. They are built and tried out locally and are not
published. They promise nothing: the public API, the file format and the HTTP protocol can change
between any two of them, and a lake written by one is not opened by another.

## 0.1.0 (2026-12-02)

The build foundation. There is no library code yet, so there is nothing to call. What can be
tried is the build itself, on each system.

### Added

- The build: seven modules and the separate `lakepile-android` build, with Gradle 9.9.3 and
  Kotlin 2.4.21, for the JVM (Android, Windows, macOS, Linux) and iOS.
- `./gradlew check`, the fast check: JVM tests, formatting, the public API dumps, the module
  rules and the guide's snippets.
- Code quality in every build: explicit API mode, the Kotlin compiler's extra checks, all
  warnings as errors, and ktlint through Spotless. detekt is not used yet
  (`docs/adr/0001-detekt-waits-for-its-stable-release.md`).
- `./gradlew slowCheck`, the slow run: everything in `check`, then tests tagged `slow`, a
  fuzzing run of every fuzz target and the tests on the iOS simulator (on a Mac).
- `checkModuleRules`: the rules between modules and between packages are checked on every
  `check`. The rules are data, in `gradle/module-rules.txt`.
- Dependency verification: every artifact the build downloads is checked against
  `gradle/verification-metadata.xml`, on Linux, macOS and Windows.
  `./gradlew updateVerificationMetadata` brings that file up to date after a dependency changes.
- A fuzz harness (Jazzer) in `fuzz/`, with one trivial target.
- Tested documentation: the Kotlin snippets in `docs/guide/` are regions of example sources that
  are compiled and run, and `check` fails when a page differs from them.
- `./gradlew publishToMavenLocal` publishes `lakepile-core`, `lakepile`, `lakepile-client` and
  `lakepile-server` under `dev.labstk.lakepile`.
- `SECURITY.md`, the threat model in `docs/security/threat-model.md`, `AGENTS.md`, the template
  for decision records and the stub of the HTTP contract.
- The Apache-2.0 licence.
