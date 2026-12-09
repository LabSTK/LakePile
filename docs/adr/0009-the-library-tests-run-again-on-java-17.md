# 0009. The library tests run again on Java 17

- **Status:** Accepted (owner, 2026-12-06)
- **Date:** 2026-12-09
- **Version:** 0.1.4

## Context

The libraries are compiled for Java 11, because the same artifact is what an Android app uses.
Every JVM test ran on the Java that runs Gradle, which is Java 25, and the common tests also on
the iOS simulator. Nothing ran the libraries on an older Java.

The compiler already refuses a Java API that Java 11 does not have (`-Xjdk-release=11`). What
it cannot show is behaviour that differs between versions of Java. The review of 0.1.2 found one
such difference by hand: a fractional number is written to JSON with other digits before Java 19
(ADR 0005).

The design promises Java 11. The owner's machine has a Java 17 and no Java 11, and the owner
does not want the build to download a Java by itself.

## Decision

`slowCheck` runs the fast JVM tests of every library module a second time, on Java 17.

- The task is `jvmTestOnOlderJava` in a multiplatform module and `testOnOlderJava` in a JVM
  library. It runs the same compiled test classes as the fast task.
- The Java is looked for among the ones installed on the machine, with Gradle's toolchain
  service. Nothing is downloaded: the build has no repository for Java toolchains.
- On a machine without a Java 17 the tasks are skipped, and `slowCheck` says so in a warning.
  The work is then not done until `slowCheck` has passed on a machine that has one, as with the
  iOS simulator on a machine that is not a Mac.
- `-Plakepile.olderJava=<version>` names another version, from 11 on.
- Every test task tells its tests which Java it means to run them on, and `TestJavaTest`
  compares that with the Java it finds itself on. A run that says "Java 17" and uses the Java
  that runs Gradle fails.
- The `fuzz` module is left out. It is no library, and the flags it gives Jazzer are written
  for the Java that runs Gradle.

Gradle keeps what a build was configured with in its configuration cache, and that includes the
answer "no Java 17 here". An experiment showed that the answer stays after a Java 17 is
installed. So when the Java is missing, the build reads a value that is new every time, which
makes Gradle configure, and look, again on the next `slowCheck`. A Java that was found is kept
in the cache; if it is removed afterwards, the run fails and does not skip.

## Consequences

- A difference in behaviour between Java 17 and Java 25 fails `slowCheck`. A difference that
  only Java 11 to 16 has is still not seen.
- `slowCheck` takes a few seconds longer.
- On a machine without a Java 17, every `slowCheck` configures the build anew, which costs a
  few seconds each time.
- Nothing is weakened: no test runs less than before.

## Alternatives considered

- **Java 11, as promised.** It is the right version in the end. It is not on the owner's
  machine, so it would be a download, or a run that is always skipped. `-Plakepile.olderJava=11`
  does it wherever a Java 11 is installed.
- **A toolchain repository, so that Gradle fetches the Java.** The owner decides what is
  downloaded; a build that fetches a Java by itself takes that away.
- **All tests on Java 17 only.** The fuzz harness and the build itself are set up for Java 25.
- **A hint in the warning to run once without the configuration cache.** It works, and it is
  one more thing to remember exactly when something was just skipped.
