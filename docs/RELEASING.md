# Signing and releasing

Both apps, test builds and releases use **one signing key**. Android only updates an app when
the key matches, and PhotoSort and the Updater only trust each other when both have it. If the
key is lost, the apps can never be updated, only reinstalled (which clears PhotoSort's list of
names, corrections and moves, but not the photos). Keep two private backups.

## One-off: make the key (maintainer)

Java is not needed, only OpenSSL. Use Termux on an Android phone (`pkg install openssl-tool`),
Git Bash on Windows, or a terminal on macOS or Linux. Run these in a private folder:

```
openssl req -x509 -newkey rsa:4096 -sha256 -days 10000 -nodes -subj "/CN=PhotoSort" -keyout key.pem -out cert.pem
openssl pkcs12 -export -name photosort -inkey key.pem -in cert.pem -out photosort.p12
openssl pkcs12 -in photosort.p12 -noout && rm key.pem cert.pem
base64 photosort.p12 > photosort-key.txt
```

The second command asks for a new password twice; use a strong one. The third asks for it again
to check the file, then removes the unprotected parts. The name must be `photosort`. Back up
`photosort.p12` and its password. Never commit them or paste them into a chat, and delete
`photosort-key.txt` once the secret is saved.

Then in the repository: Settings, Secrets and variables, Actions, New repository secret:

| Secret | Value |
| --- | --- |
| `SIGNING_KEYSTORE_BASE64` | everything in `photosort-key.txt` |
| `SIGNING_KEYSTORE_PASSWORD` | the password |

## Test builds

Every push to a pull request replaces its `pr-N` pre-release, and every push to `main` replaces
`latest-debug`. Install both APKs from the same build. The Updater then follows that pull request
while it is open, and `main` afterwards. Its "Versions of PhotoSort" list
switches PhotoSort to any open pull request, `main` or a release without losing anything. That works
because every build has the same `versionCode` and database version. A pull request that raises either
must say so, because Android and the database refuse to go back. Without the secrets, builds still run but publish nothing.

## Releases

1. Raise `versionCode` and `versionName` in **both** `app/build.gradle.kts` and `updater/build.gradle.kts`, and merge to `main`.
2. Tag it: `git tag v0.1.0 && git push origin v0.1.0`. The Release workflow refuses a tag that does not match.
