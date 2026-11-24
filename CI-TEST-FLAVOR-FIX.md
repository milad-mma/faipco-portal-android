# CI fix - Android test build, 1.0.6

Root cause: Android Gradle Plugin rejects a ProductFlavor starting with `test`.
The former `testing` flavor has been renamed to `staging`.

The Android test app itself has NOT changed:
- Application ID: `ir.faipco.portal.test`
- Portal host: `https://portal-test.faipo.ir`
- Display name: `FAIPCO TEST`
- Version: `1.0.6-test` / code `10006`
- Signing: reuse the same existing GitHub Actions signing secrets.

The update is coordinated across:
- `app/build.gradle.kts` -> `create("staging")`.
- `app/src/staging/res/` -> dedicated icon, labels and shortcut URLs.
- GitHub Actions test tasks: `testStagingDebugUnitTest`, `assembleStagingRelease`.
- Artifact APK path: `app/build/outputs/apk/staging/release/app-staging-release.apk`.
- The test source assertion paths, Gradle notes and diagnostics artifact paths.

When applying the PATCH zip over your existing repo, copy the included files at
matching paths. You may delete the obsolete `app/src/testing/` folder from Git;
it is ignored by the renamed flavor and should not be used in future changes.
Do not remove `app/src/main/`, signing secrets or font files.

Build using GitHub > Actions > Build Test APK > Run workflow.
Expected output: signed test APK plus SHA256SUMS.txt.
This patch was statically verified; full Gradle build still requires CI Android SDK.

Caution: the user specified `portal-test.faipo.ir` (without the second `c`).
Verify this hostname really is the correct test origin before deployment.
