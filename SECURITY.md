# Security policy

LakePile stores what applications give it, and that is often personal data. Reports of security
problems are welcome and are handled before anything else.

## Reporting a vulnerability

Please report it **privately**. Do not open a public issue for it.

Use GitHub's private reporting: on the repository page, open **Security**, then **Report a
vulnerability**. That opens a report only the maintainers can read.

A useful report says:

- which version or commit it is about;
- what an attacker can do, and what they need for it (access to the device, to the network, a
  valid token, a crafted file);
- how to reproduce it, as exactly as you can. A file or request that triggers it helps most.

## What to expect

- An answer within seven days that says the report was received and who is looking at it.
- An assessment after that: whether it is confirmed, how serious it is, and what will happen.
- For a confirmed vulnerability: a fix in a new version, an entry in the changelog, and a
  published advisory that credits you unless you prefer otherwise.

Please give us the time to release a fix before you publish details.

## Supported versions

LakePile is **not released yet**. The `0.x` versions are development versions built on the way
to `1.0.0`. They are not published and promise nothing: the public API, the file format and the
HTTP protocol can change between any two of them.

| Version | Security fixes |
|---|---|
| `0.x` (development) | In the next development version only. Nothing earlier is patched. |
| `1.0.0` and later | This table will say which versions are patched when `1.0.0` is released. |

## What LakePile protects against, and what it does not

The threat model is in [docs/security/threat-model.md](docs/security/threat-model.md). It lists
each threat, the control planned or in place for it, and the things LakePile does not protect
against. A finding that one of those controls does not hold is a vulnerability. So is a statement
in that file that is wrong.
