# Building and releasing the Android APK

Pull requests and pushes to `main` run the production-debug unit tests and build a debug APK. The APK is available from the workflow run's `apple-tv-remote-debug-apk` artifact.

## Configure release signing

In the repository's **Settings → Secrets and variables → Actions**, add these repository secrets:

- `ANDROID_KEYSTORE_BASE64`: the release keystore encoded as Base64
- `ANDROID_KEYSTORE_PASSWORD`: keystore password
- `ANDROID_KEY_ALIAS`: signing key alias
- `ANDROID_KEY_PASSWORD`: signing key password

Keep the keystore and its passwords private. The same signing key must be retained for future app updates.

## Publish a release

Push a version tag such as `v1.0.0`. The workflow runs tests, builds the signed `prodRelease` APK, and attaches `app-prod-release.apk` to a GitHub Release for that tag.
