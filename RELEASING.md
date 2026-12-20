# Releasing CaffeineDose

How release APKs are signed and published. For everyday debug builds, see [Building](README.md#building) in the README.

## Signing

Release builds are signed only when a signing configuration is provided. Never commit keystores or passwords:

| Gradle property (`caffeinedose.signing.…`) | Environment variable                  | Release workflow secret                              |
|--------------------------------------------|---------------------------------------|------------------------------------------------------|
| `storeFile`                                | `CAFFEINEDOSE_SIGNING_STORE_FILE`     | `CAFFEINEDOSE_SIGNING_KEYSTORE_BASE64` (base64 file) |
| `storePassword`                            | `CAFFEINEDOSE_SIGNING_STORE_PASSWORD` | `CAFFEINEDOSE_SIGNING_STORE_PASSWORD`                |
| `keyAlias`                                 | `CAFFEINEDOSE_SIGNING_KEY_ALIAS`      | `CAFFEINEDOSE_SIGNING_KEY_ALIAS`                     |
| `keyPassword`                              | `CAFFEINEDOSE_SIGNING_KEY_PASSWORD`   | `CAFFEINEDOSE_SIGNING_KEY_PASSWORD`                  |

Use the existing release key for updates. Replacing it can prevent installed copies from updating.
Keep the keystore outside the checkout. Local Gradle properties take precedence over environment variables.
Use a private user-level Gradle configuration or your CI secret store. The [release workflow](.github/workflows/release.yml)
reads the four secrets from the `release` environment or repository and checks the public certificate digest
against `SIGNING_CERT_SHA256`. The expected digest is in the [verification guide](README.md#verifying-a-download).

## Publishing a release

1. Update the version components in [app/build.gradle.kts](app/build.gradle.kts). A new release needs a unique
   version name and a higher version code. Check both with `./gradlew -q :app:printVersionName :app:printVersionCode`.
2. Write the release notes in `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`. Keep the notes
   for the current version in the working tree. Prior notes remain in the corresponding tags and releases.
3. Run `./gradlew assembleRelease test lint`. Without signing configuration, the local release APK is unsigned.
   Complete [the Android checks](README.md#checking-a-change) and merge the reviewed changes into `main`.
4. Run **Actions → Release → Run workflow** on `main`. Alternatively, push the matching `vX.Y.Z` tag on a
   commit already in `main`. Use one trigger per version. The manual workflow creates the tag at publication.
5. Check the published APK, checksum, release notes and provenance using the verification guide above.
   If signing fails, check the configured key and certificate before retrying.
