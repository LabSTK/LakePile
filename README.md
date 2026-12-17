# LakePile

> **Not released.** This repository holds a library that is still being written. What exists so
> far is a lake that lives in memory: records can be stored, read, changed and deleted, and
> queries run on them, written as text or in Kotlin, with totals per group and per week in a time
> zone. A record can be one of your own `@Serializable` classes.
> There are no files and no server. Nothing is published. The versions built
> here are `0.x` development versions, which promise nothing. The [guide](docs/guide/README.md)
> shows what can be tried today; everything else below is what LakePile is going to be.

## What LakePile will be

An embedded data lake for JSON-like records, in pure Kotlin, with a server that exposes the same
engine over HTTP.

- **As a library**, for Android and iOS, and for Windows, macOS and Linux through the JVM. An app
  opens a directory and gets collections of records that it can add, replace, patch and delete,
  a query language (DamQL) with filters, time buckets and aggregations, and queries that update
  live.
- **As a server**, with a documented HTTP API, so that an application in any language can store
  and query. A Kotlin client offers the same interface as the local lake, so code does not
  change when a lake moves from the device to a server.
- **Together**: an app that uses a server can keep a local cache of what it has read, so reading
  still works without a connection.

"Lake" describes how the records are stored: in files that are never modified once written, with
snapshots, and with updates applied when reading.

## The two priorities

Everything else comes after these two.

1. **Security.** Safe when used in the most obvious way: secure defaults, no access without a
   credential, no home-made cryptography, hostile input survived, and an honest statement of
   what is not protected. See [SECURITY.md](SECURITY.md) and the
   [threat model](docs/security/threat-model.md).
2. **Ease of use.** A first query from about ten lines of code, with one dependency and no
   configuration. The same code for a local lake and a server. Errors that say what to do.

Where the two pull apart, the default is the secure option, and the secure option is made short.

## The libraries

There will be one library for each thing a user can choose, and a shared base under them.

| Library | For |
|---|---|
| `lakepile` | An app that keeps data on the device |
| `lakepile-client` | An app that talks to a LakePile server |
| `lakepile-server` | A backend that serves the HTTP API from its own Ktor application |
| `lakepile-android` | An Android app, in place of `lakepile`: it will add Android's key store and app directories. It holds nothing yet, so until it does an Android app uses `lakepile` |
| `lakepile-core` | Nobody by name. It comes with the others |

The Maven group is `dev.labstk.lakepile`.

## Building

You need a JDK 25 installed (Gradle runs on it), and Xcode on a Mac for the iOS targets. The
main build needs no Android SDK; only the separate build in `lakepile-android/` does.

| Command | What it does |
|---|---|
| `./gradlew check` | The fast check, for every change: JVM tests, formatting, the public API dumps, the module rules and the guide's snippets |
| `./gradlew slowCheck` | The slow run: everything in `check`, then slow tests, a fuzzing run and the tests on the iOS simulator (on a Mac) |
| `./gradlew build` | Compiles every target and runs `check` |
| `./gradlew spotlessApply` | Fixes formatting |
| `./gradlew publishToMavenLocal` | Puts the libraries in the local Maven repository, to try a version from another project |

On Windows, use `gradlew.bat` in place of `./gradlew`.

Every artifact the build downloads is checked against the checksums in
`gradle/verification-metadata.xml`. After changing a dependency, run
`./gradlew updateVerificationMetadata`.

More for contributors, people and agents alike, is in [AGENTS.md](AGENTS.md).

## Licence

Apache License 2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE).
