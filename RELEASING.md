# Building and releasing the Android APK

Pull requests, pushes to `main`, and manual workflow runs execute unit tests and production release lint checks. No debug APK is assembled or published.

## Configure release signing

In **Settings → Environments → Prod**, add these environment secrets:

- `ANDROID_KEYSTORE_BASE64`: the release keystore encoded as Base64
- `ANDROID_KEYSTORE_PASSWORD`: keystore password
- `ANDROID_KEY_ALIAS`: signing key alias
- `ANDROID_KEY_PASSWORD`: signing key password

Keep the keystore and its passwords private. The same signing key must be retained for future app updates.

## Publish a release or run a release build

- **Push to `main` or manual workflow run (APK artifact):** Every push to `main` and every manual run in **Actions → Android APK → Run workflow** (with `build_release_apk` enabled) builds the signed `prodRelease` APK using the `Prod` environment secrets and uploads `app-prod-release-apk` as a workflow artifact.
- **Tagged GitHub Release:** Push a version tag such as `v1.0.0`. The workflow runs tests, builds the signed `prodRelease` APK, uploads the artifact, and attaches `app-prod-release.apk` to a GitHub Release for that tag.
