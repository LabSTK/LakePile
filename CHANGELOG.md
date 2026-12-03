# Changelog

Every version of LakePile is listed here, newest first.

The `0.x` versions are development versions. They are built and tried out locally and are not
published. They promise nothing: the public API, the file format and the HTTP protocol can change
between any two of them, and a lake written by one is not opened by another.

## 0.1.2 (2026-12-03)

The first version with a lake in it: values, records, the calls that write and read them, and a
lake that lives in memory. There are no queries yet and nothing is kept on disk.

From this version on the minor number counts finished milestones, and every phase and every
round of fixes is a patch version.

### Added

- **Values** (`PileValue`): null, Bool, Int, Float, Text, Time, List and Object, with
  `pileObject { }`, `pileListOf(...)` and `PileValue.of(...)` to make them, and one total order
  over all of them (`PileValueOrder`).
- **JSON**: `toJson()` and `PileValue.fromJson(...)`, from text or from UTF-8 bytes, and the same
  to and from kotlinx.serialization's `JsonElement`. A time is written as `{"@time": "…"}`.
- **Records**: `PileRecord`, `RecordDraft`, and the JSON form of a record on one line.
- **The lake**: the `LakePile` and `PileCollection` interfaces with `add`, `insert`, `put`,
  `putAll`, `get`, `patch`, `delete`, `clear`, `batch`, `collections`, `dropCollection` and
  `info`; and `LakePile.inMemory()`.
- **Failures**: `LakePileException`, with a stable code, a message and a hint.
- **Limits** on what a lake accepts (`PileLimits`): record size, nesting depth, the length of
  ids and field names, and the size of a batch.
- **Versions**: `HybridTimestamp`, `ReplicaId`, `PileOperation`, and `LakePileAdmin.apply` for
  changes that arrive with their version (experimental).
- The first page of the guide, [Store anything, without a class](docs/guide/store-anything.md),
  and the specification of the [data model](docs/spec/data-model.md).
- `check` fails when a public symbol of a published library has no KDoc.

### Changed

- The first runtime dependencies: `kotlinx-serialization-json` in `lakepile-core` and
  `kotlinx-coroutines-core` in `lakepile`.

## 0.1.1 (2026-12-02)

Fixes for what the review of 0.1.0 found. Still the build foundation only.

### Fixed

- The fuzzer now sees the code it fuzzes. Jazzer got no coverage feedback from the other
  modules of the build, so every target was fuzzed with blind random input. `slowCheck` now also
  fuzzes a target with a planted bug (`:fuzz:fuzzFindsPlantedBug`) and fails when the bug is not
  found.
- `checkModuleRules` reads every Kotlin and Java file of a main source set. It missed Java files
  in a multiplatform source set, and files in a directory named for the other language.
- `checkModuleRules` sees a fully qualified name that follows a range operator
  (`0..javax.crypto.Cipher...`).
- `updateVerificationMetadata` fails closed. An artifact for another host is refused when a
  signer is recorded for it and it has no signature, and when a signature cannot be fetched.
  Before, both ended in a warning and a recorded checksum.
- The guide check refuses Kotlin whatever its code block calls the language
  (`kotlin,ignore`, `kts`), a fenced block that names no language, and an indented code block.
  A snippet marker without its closing marker is an error; it used to take the closing marker
  of the next snippet, and `updateGuideSnippets` then deleted the text in between.
- `-PotherHostsOnly=false` switches the option off. It used to switch it on.
- `lakepile-android` is compiled with the Kotlin compiler's extra checks and with warnings as
  errors, like the modules of the root build.

### Corrected in the documents

- 0.1.0 said that every build has explicit API mode, the compiler's extra checks and warnings as
  errors. `lakepile-android` had neither of the last two (fixed above), and
  `lakepile-server-app`, a program with no API, has no explicit API mode. `AGENTS.md` says so
  now.
- The threat model lists two inputs the build trusts and did not name: the Java that Gradle
  downloads by itself when no JDK 25 is installed, and the key servers. It also states a limit
  that is left for later: the signature check does not verify that a signing key belongs to the
  recorded key, nor whether it was revoked or has expired.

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
