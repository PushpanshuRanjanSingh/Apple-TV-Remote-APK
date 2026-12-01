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

- **Sequential queue:** Workflow runs use `concurrency` (`android-apk-queue`, `cancel-in-progress: false`), so builds run one by one in order without parallel overlap.
- **Push to `main` or manual workflow run:** Every push to `main` and every manual run in **Actions → Android APK → Run workflow** builds the signed `prodRelease` APK (`versionCode = github.run_number`, `versionName = 1.0.<run_number>` or custom `version_name`), uploads `app-prod-release-apk` as a workflow artifact, and publishes a GitHub Release (`v1.0.<run_number>`).
- **Tagged GitHub Release:** Push a version tag such as `v1.0.0` to publish a release for that exact tag.
