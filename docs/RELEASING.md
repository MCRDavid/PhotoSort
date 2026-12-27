# Signing and releasing

Both apps, test builds and releases use **one signing key**. Android only updates an app when
the key matches, and PhotoSort and the Updater only trust each other when both have it. If the
key is lost, the apps can never be updated, only reinstalled (which clears PhotoSort's list of
names, corrections and moves, but not the photos). Keep two private backups.

## One-off: make the key (maintainer)

On your own computer, with Java installed:

```
keytool -genkeypair -keystore photosort.jks -alias photosort -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=PhotoSort"
```

Use a strong password. The alias must be `photosort`. Never commit the file or paste it into a chat.

Turn it into text:

- Windows PowerShell: `[Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD\photosort.jks")) | Set-Clipboard`
- macOS: `base64 -i photosort.jks | pbcopy`
- Linux: `base64 -w0 photosort.jks`

Then in the repository: Settings, Secrets and variables, Actions, New repository secret:

| Secret | Value |
| --- | --- |
| `SIGNING_KEYSTORE_BASE64` | the text from the step above |
| `SIGNING_KEYSTORE_PASSWORD` | the password |

## Test builds

Every push to a pull request replaces its `pr-N` pre-release, and every push to `main` replaces
`latest-debug`. Install both APKs from the same build. The Updater then follows that pull request
while it is open, and `main` afterwards. Without the secrets, builds still run but publish nothing.

## Releases

1. Raise `versionCode` and `versionName` in **both** `app/build.gradle.kts` and `updater/build.gradle.kts`, and merge to `main`.
2. Tag it: `git tag v0.1.0 && git push origin v0.1.0`. The Release workflow refuses a tag that does not match.
