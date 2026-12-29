# Security policy

## Reporting a vulnerability

Please report security problems privately, not in a public issue.

Use GitHub's private vulnerability reporting: open the repository's **Security** tab and choose **Report a vulnerability**. Only the maintainer can see the report.

Please include:

- what the problem is and what an attacker could do with it,
- steps to reproduce it,
- the PhotoSort and PhotoSort Updater versions, phone model and Android version.

## What to expect

PhotoSort is a hobby project maintained by one person in their spare time, with no support and no warranty. There is no guaranteed response time. Reports may not be read or acted on for a long time, and some may never be fixed.

If a report is confirmed, the aim is to fix it and then publish an advisory that credits you, unless you would rather not be named. Please give a reasonable amount of time for a fix before disclosing the problem publicly.

## Scope

These are especially in scope:

- PhotoSort gaining network access, or photo information leaving the phone.
- Another app reading PhotoSort's data, or using the Updater's file provider or installer.
- A download being accepted when its address, size, SHA-256 or signature is wrong.
- A photo being lost, changed or overwritten.
- Photos showing without unlocking.

Problems in Shizuku, Android, One UI, LiteRT, OpenCV or the models belong with those projects.

## Supported versions

Only the latest release is supported.
