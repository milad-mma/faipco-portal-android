# FAIPCO Android — test environment, parallel installation

## Project and targets

Production: `ir.faipco.portal`, `https://portal.faipco.ir`.
Testing: `ir.faipco.portal.test`, `https://portal-test.faipo.ir` (exact host as requested).
Version baseline: 1.0.6; testing versionName: 1.0.6-test; testing versionCode: 10006.

Android application IDs do not permit a hyphen. Requested `ir.faipco.portal-test` is invalid; the valid and unique Android ID is `ir.faipco.portal.test`.

This repository produces **two separately installable APKs**, without changing portal source code or the production app ID.

## Build on GitHub Actions

1. Update the existing private `faipco-portal-android` repo with the patch or source package. Preserve the existing signed release keystore, all 4 GitHub Actions secrets, and your existing font files `vazirmatn_regular.ttf`, `vazirmatn_semibold.ttf`, `vazirmatn_bold.ttf`.
2. GitHub Actions > **Build Test APK** > Run workflow. Defaults `version_code=10006`, `version_name=1.0.6-test`.
3. Download artifact `faipco-testing-1.0.6-test-10006` containing the **signed** testing APK and SHA256SUMS.txt.
4. GitHub Actions > **Build Production APK** still builds production independently; build tasks use the production flavor.
5. Install the test APK alongside production, no uninstall required; test app appears as **FAIPCO TEST**.

The test APK uses the same signing certificate as the already-issued release. Do **not** regenerate the signing key and do not expose it.

## TWA association on the test host

A new Android application ID is a new Digital Asset Links association. The test server must serve `ASSETLINKS-TEST-EXAMPLE.json` as `https://portal-test.faipo.ir/.well-known/assetlinks.json` with Content-Type: application/json, HTTP 200, no redirect. The test certificate SHA256 was verified against the existing signed production APK.

If you do not configure the server's assetlinks.json, Chrome may show its address bar / launch a Custom Tab rather than verified full-screen TWA; delegated notifications might not work as intended. This package does **not** change the portal source. Preserve existing entries in any current test-domain assetlinks.json; merge the new entry instead of replacing other associations.

This package uses `faipco-test://pair` and `faipco-test://setup` for test native URLs to avoid hijacking production `faipco://` links. If the test portal still emits `faipco://` it may target the production app; use automatic linking or adjust test-site links separately.

## Important domain spelling

User supplied `portal-test.faipo.ir` (no `c` in faipo). Past project discussions used `portal-test.faipco.ir` (with `c`). We have NOT silently changed the requested value. Verify the correct host before deploying. If it is `portal-test.faipco.ir`, update **both** flavor settings (`app/build.gradle.kts`, `testing` host) and all 4 static shortcut URLs in `app/src/testing/res/xml/shortcuts.xml`, and host the assetlinks entry on the corrected domain.

## Functional separation

- Static launch shortcuts and 2x2 widget in testing target the test host only.
- App Links verification and TWA `asset_statements` also target test host.
- FileProvider authority is unique per app ID.
- Test and production local preferences, WorkManager state, geofences and notification delegates live in separate app packages.
- TWA uses Chrome. Cookies/sessions for *different origins* remain separate. Login to the test site as usual.
- `faipco-test://` avoids ambiguous native setup links.
- Native APIs under `/api/v1/mobile` must be enabled on the chosen test portal; the frontend can still open when native attendance features are disabled.

## Validation and limitations

Static checks validate the two Android package IDs, manifest placeholders, test shortcut routes, GitHub workflow outputs, XML and JSON. Final release verification must be done by GitHub Actions and an Android device. The container has no Android SDK/Gradle toolchain and cannot produce a release-signed APK here; the signing secrets are in the user's GitHub Actions account.
