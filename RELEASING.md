# Building and releasing the Android APK

Pull requests, pushes to `main`, and manual workflow runs execute unit tests and production release lint checks. No debug APK is assembled or published.

## Configure release signing

In **Settings → Environments → Prod**, add these environment secrets:

- `ANDROID_KEYSTORE_BASE64`: the release keystore encoded as Base64
- `ANDROID_KEYSTORE_PASSWORD`: keystore password
- `ANDROID_KEY_ALIAS`: signing key alias
- `ANDROID_KEY_PASSWORD`: signing key password

Keep the keystore and its passwords private. The same signing key must be retained for future app updates.

## Publish a release or run a manual release build

- **Manual workflow run (APK artifact):** In GitHub **Actions → Android APK → Run workflow**, keep `build_release_apk` enabled (optionally set `version_name`) to build and download `app-prod-release-apk` directly from the workflow run.
- **Tagged GitHub Release:** Push a version tag such as `v1.0.0`. The workflow runs tests, builds the signed `prodRelease` APK using the `Prod` environment secrets, uploads the artifact, and attaches `app-prod-release.apk` to a GitHub Release for that tag.
