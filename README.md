# FAIPCO Portal Android — Production

Private source repository: `milad-mma/faipco-portal-android`. Update the existing repository with this source package. The original repository was initialized as a clean import without the legacy Git history. The app connects to `https://portal.faipco.ir`.

This revision improves automatic device linking using the **existing** portal API; it contains Android changes only. The production signing key already generated for this repository must be reused. Persian setup notes, behavior and acceptance checks are in [AUTOLINK-FA.md](AUTOLINK-FA.md).

## Startup and existing-session continuity

The launcher now uses Android Browser Helper's supported asynchronous launch hook. Browser selection and durable linking-nonce preparation run on IO after the library's duplicate/task/restoration guards; the browser handoff remains on the UI thread. Cancellation discards only its own unlaunched attempt, concurrent launches are coordinated through the actual browser completion callback, and a storage failure opens a sanitized portal URL without fabricating a device registration. Process maintenance and setup-screen account/queue snapshots also run off the UI thread. A ten-second bound covers browser service/splash handoff only; a stuck connection is closed before ABH's normal Custom Tab fallback uses the same validated URL/provider. It is not a page-load or portal HTTP timeout.

A cached master-off state opens the portal without initializing protected device credentials or generating a linking nonce. Native workers check the switch before accessing their credentials; a public periodic feature refresh remains active so an administrator can re-enable integration. Successful concurrent feature checks are coalesced for five seconds in-process; an explicit feature-off response invalidates an older cached snapshot.

Browser choice preserves a supported remembered provider or the certificate-bound provider recorded by an earlier ABH version. A genuinely fresh installation prefers supported Chrome Stable, which lets the same Chrome profile's existing portal/PWA session remain available. Unsupported or removed browsers fall back through ABH's capability-aware selection. Setup may start optional asynchronous browser prewarming while the user grants permissions; portal entry never waits for it. Browser data is never copied or cleared.

**This is not a guarantee that all Web Push setup edge cases are solved without portal changes.** The existing frontend only attempts automatic subscription at login or initial panel mount. It needs foreground/permission/connectivity reconciliation to reliably recover in the same document without logout/login. The portal's duplicate session restoration and missing refresh-request timeout are also recorded for a future frontend change. All exact findings, acceptance scenarios and boundaries are in [AUTOMATIC-SETUP-AND-PERFORMANCE-FA.md](AUTOMATIC-SETUP-AND-PERFORMANCE-FA.md). No portal source, signing key, dependency version or production workflow changed.

## Independent entry requirements and portal-style setup

The native setup screen now uses the supplied portal's Vazirmatn font, real logo, blue/teal palette, rounded cards, RTL layout and light/dark colors. Required items and optional items are separate, each showing actual device state. Optional access is requested only by explicit user action; the primary button follows only required items. The screen follows Android's system theme, not the portal's browser-local manual theme preference.

Android now supports independent required/optional policies for fine location, background location, location services, notifications, battery optimization and OEM autostart confirmation. Shipped defaults are unchanged: notifications required; all other items optional. A required background-location item implies its foreground prerequisite, which is explained in the UI. Autostart remains user confirmation only, never a verified OS grant.

**The portal was not modified and does not yet have these administrative switches.** The app is prepared to accept an additive future `permission_policy` field on the existing public `/api/v1/mobile/app/latest` response. Legacy responses use bundled defaults; invalid/future-version policies or failed requests preserve the last valid configuration. Master-off overrides all native entry requirements. Independent build defaults are documented in `gradle.properties`. This controls native entry only and does not remove existing portal-side gates. See [PERMISSIONS-AND-DESIGN-FA.md](PERMISSIONS-AND-DESIGN-FA.md) for the exact future contract, dependencies, limitations and release instructions.

### Recorded portal navigation changes — not implemented

The user requested that the unified app/permissions page be reached from the user panel in place of the current notification-status/enable-notifications option. The existing user-facing Android app page must merge into that page, and its duplicate entry under Attendance must disappear for all current user roles. Notification activation remains available inside the unified page. These portal requirements remain documentation only; no portal route, menu or live setting was changed. The native startup changes described above do require building and installing an updated APK.

## Automatic attendance without notifications

The app no longer displays notifications for automatic entry or exit. This covers server messages after batch uploads, the single-event fallback, delayed uploads after connectivity returns, and local offline-detection messages. Event timestamps, ownership, validation, queue acknowledgement and retry behavior remain unchanged. Server diagnostics and attendance records still work as before; this change does not grant location access or enable monitoring without its required permissions.

On Android 8 and newer, app startup removes only the obsolete native `attendance` channel. It does not create a replacement or disable all app notifications. Portal Web Push through the TWA delegation service, its icon, notification permission and notification status reporting are preserved. The setup description now refers only to portal messages. No portal source change or new signing key is needed. Users must install this new build for the behavior to change.

## Temporary optional location at Android entry

This build defaults to `requireLocationOnEntry=false` in `gradle.properties`. Fine location, background location and the GPS switch no longer block native entry; the notification requirement is unchanged. The native setup page still offers location controls for users who choose to enable automatic presence monitoring. Permission reports remain truthful, and monitoring still checks real permissions.

**The existing portal has its own location gate.** This Android change alone does not remove that gate for non-exempt employees. The existing **Android app → Exemptions** panel can temporarily exempt selected employees while preserving automatic device linking, but it also removes their required-app/browser restriction. There is no existing portal setting that makes only location optional while retaining that restriction. No portal source or live settings were changed. Read [LOCATION-OPTIONAL-FA.md](LOCATION-OPTIONAL-FA.md) before deploying this build.

## Production identity and the existing signing key

- This repository's production signing key was already created during bootstrap. **Reuse that same key for this update and future releases.** An existing production installation signed with that key can be updated in place with a higher version code.
- `applicationId` remains `ir.faipco.portal`. Only a legacy installation signed with a different key requires a separate migration/uninstall; it cannot be updated with the production key. Uninstalling removes its local app data and unsent attendance events, so reconcile those before a legacy migration. Do not uninstall the current same-key production app merely to apply this source update.
- To allow old and new apps to coexist, a different `applicationId` is required, plus changes to Android intent handlers, portal pairing and Digital Asset Links. This package does **not** make that change.
- Never commit the private key, password, base64 key, or secrets to Git.

## Step 1 — Create the private GitHub repository

These bootstrap steps are retained for a new environment. If this repository and its production key already exist, keep them and proceed to building an updated APK in Step 4.

Create an **empty, Private** repository called `faipco-portal-android` under `milad-mma`. Do not add a GitHub README or .gitignore. Extract this archive and upload its contents as repository root, including hidden `.github/`. Or run:

```bash
git init -b main
git add .
git commit -m "Initialize FAIPCO production Android app"
git remote add origin git@github.com:milad-mma/faipco-portal-android.git
git push -u origin main
```

## Step 2 — Generate the NEW production signing key in GitHub Actions

**If the production key has already been created, skip key generation.** Download and back up that existing artifact and continue with secret registration below. Updating these workflow files does not require creating another key or changing any existing signing secret.

**No local Java, Android Studio, or keytool installation is needed.** Signing key creation and APK builds both run on GitHub-hosted Ubuntu runners. The signing key must be generated **only once** for this production app.

1. Open the **Private** GitHub repository and go to **Actions**.
2. Select **Create signing key** in the left sidebar and click **Run workflow**.
3. Select branch **main**, and enter the exact confirmation text `CREATE-NEW-FAIPCO-KEY`.
4. Run the workflow. After it succeeds, click the run and download the artifact **`signing-key-DELETE-AFTER-USE`** from **Artifacts**.
5. Unzip the artifact **on your own computer**. It contains:
   - `faipco-release.jks` — the only private signing keystore for this app.
   - `KEYSTORE_BASE64.txt` — base64-encoded copy of that keystore (equally sensitive).
   - `README-SECRETS.txt` — the generated password, alias, and public SHA-256 fingerprint.
6. In the GitHub repo, open **Settings > Secrets and variables > Actions > New repository secret**. Create the following four **repository secrets**, using the values from the files:

| Repository secret | Exact value |
| --- | --- |
| `KEYSTORE_BASE64` | Complete contents of `KEYSTORE_BASE64.txt` (one long line) |
| `KEYSTORE_PASSWORD` | Password from `README-SECRETS.txt` |
| `KEY_ALIAS` | `faipco` |
| `KEY_PASSWORD` | Same password as `KEYSTORE_PASSWORD` |

7. Back up `faipco-release.jks` **securely outside GitHub** (preferably in an encrypted offline backup). Store its password separately. Confirm the backup can be opened before deleting the original download.
8. **Delete the signing-key artifact from the Actions run** after successful secret registration and backup. An artifact contains **both the JKS and its password in plaintext form**; the workflow retains it for up to **one day**, but you should remove it sooner. Anyone with sufficient repository Actions permissions may be able to download it while present. The private repo is not a substitute for prompt deletion.
9. Keep the **public certificate SHA-256 fingerprint** printed in the workflow's **Summary** (also in `README-SECRETS.txt`); use it for the portal settings and `assetlinks.json`.

**Do not run Create signing key again.** The workflow blocks a new key when `KEYSTORE_BASE64` already exists, and also requires an explicit confirmation. Changing keys after publishing the app will prevent seamless upgrades on previously installed APKs. Do not commit the JKS, Base64 text, passwords, or artifact ZIP to the repository; do not share them in chat.

If you have not uploaded the `.github/workflows/create-keystore.yml` file, the workflow will not appear under **Actions**. Ensure the entire `.github` directory was imported to the **main** branch.

### Optional local fallback

If GitHub-hosted key creation is temporarily unavailable, `tools/create-signing-key.sh` is retained as an **optional** Linux/WSL/Git Bash fallback. It is not required for the normal setup described above.

## Android home-screen shortcuts

Four static shortcuts are available on supported Android launchers (Android 7.1+): the personal dashboard, request inbox, notices, and user profile. The full routes, test steps and limitations are in [APP-SHORTCUTS.md](APP-SHORTCUTS.md). They use the existing native entry/TWA flow; the portal source remains unchanged.

## Step 3 — Trust the production domain

For Android TWA, add the SHA-256 **signing certificate** fingerprint to the portal's Android app settings and ensure `https://portal.faipco.ir/.well-known/assetlinks.json` includes:

```json
[{"relation":["delegate_permission/common.handle_all_urls"],"target":{"namespace":"android_app","package_name":"ir.faipco.portal","sha256_cert_fingerprints":["REPLACE_WITH_NEW_CERT_SHA256"]}}]
```

If existing trusted apps or fingerprints are in the file, retain their entries unless intentionally revoking them. Verify the JSON is served publicly over HTTPS without redirect at this exact well-known path. A mismatch makes the TWA open with browser UI rather than trusted fullscreen behavior.

## Step 4 — Build or update the production APK using GitHub Actions

GitHub > Actions > **Build Production APK** > Run workflow. For an update, set `version_code` strictly higher than the last published APK and choose the display `version_name`. The values `version_code = 10001` and `version_name = 1.0.1` are first-release examples only; if `10001` has already been published, use at least `10002`. The output is an artifact containing the signed APK and SHA256SUMS.txt. `versionName` is display-only.

The build no longer runs on every push to prevent accidental production APK builds. The GitHub Actions workflow requires secrets and explicitly supplied version metadata. It runs the Android unit tests before producing the signed release; a failing test stops the release job.

### Action runtime update

Both workflows now use Node.js 24-compatible actions: `actions/setup-java@v5`, `actions/upload-artifact@v6`, and, in the build workflow, `actions/checkout@v5` and `gradle/actions/setup-gradle@v5`. The Android build still uses Java 17 and Gradle 8.7.

The Node.js 20 / setup-java v4 warnings from an older successful run do not require replacing its signing key. That run's historical annotations remain visible; the updated actions take effect on future runs. Continue with the four existing repository secrets and run **Build Production APK**. Do not rerun **Create signing key** to clear old warnings.

## Step 5 — Before deploying to users

1. Confirm the production server matches this source's `/api/v1/mobile/...` API contracts and that mobile integration is enabled.
   For use without location permission, first decide how the separate portal gate will be handled as described in `LOCATION-OPTIONAL-FA.md`.
2. Verify `assetlinks.json` and the actual production signing SHA-256 fingerprint.
3. Test APK install, pairing, Chrome/TWA display, geofencing, offline event synchronization, notifications, and reboot recovery on test devices.
4. Back up and reconcile pending local attendance data on any device running the old APK **before uninstalling**.
5. Publish the signed APK through the portal's Android app versions panel only after acceptance tests.

## Automatic device linking

On a genuine portal launch, Android supplies a random nonce in the URL fragment. The existing portal frontend recognizes the Android referrer and, after employee login, claims that nonce through `POST /api/v1/mobile/link`. Android polls `POST /api/v1/mobile/devices/register` and saves the returned device token and device ID. The user does not copy or enter a pairing code in this normal path. Login credentials remain in the browser's normal login flow.

When native integration is enabled, the launcher prepares a fresh durable nonce on IO only after Android Browser Helper permits a real launch. Incoming links must use the exact configured HTTPS origin. Existing path, query and fragment values are preserved while the native `source` and `link` parameters take precedence. An unlaunched attempt is cleaned up by its own ID; a newer attempt or issued credential is not erased. With cached integration off, no nonce is generated and caller-supplied `link` values are stripped.

Pending attempts survive process restarts and use a 30-minute, monotonic-clock waiting window. Network and temporary server failures retry through WorkManager in short bounded slices. This is an overall waiting window, not a promise of immediate execution or an extension of the server's own code lifetime. A reboot or expired/consumed code requires a fresh launch.

Automatic registration, manual recovery registration and token revocation share one coordinator. Issued credentials are saved synchronously before cancellation can lose them; an old 401 cannot clear a newer token. Attendance, connectivity and diagnostic uploads select queued records belonging to the returned device ID. Same-device token rotation preserves ownership; records from a different or unknown device identity stay local rather than being reassigned.

Cached configuration and presence state are also bound to that device ID. Geofence PendingIntents and request IDs carry a registration generation; a delayed broadcast from an old owner or generation cannot become a new owner's event. Owner changes invalidate old presence synchronously, and configuration application is serialized with credential replacement. Monitoring then waits for the new owner's configuration and OS registration.

Attendance and connectivity queues no longer discard their oldest entries merely on crossing the previous size cap. Unresolved records can therefore accumulate in the existing SharedPreferences queue; this revision does not migrate it to a database or provide a record-export tool. Diagnostics still retain at most 50 entries. The existing encrypted-storage fallback and background-location architecture are otherwise unchanged.

### Existing portal constraints

- The deployed portal must implement the same mobile API/frontend behavior as the supplied `faipco-portal-updated_274.zip`, with mobile integration enabled and an eligible employee account.
- The signing certificate SHA-256 is still a one-time administrator setting for Digital Asset Links and verified TWA display. No portal source patch is included or required for that setting.
- Android cannot observe arbitrary logout/account changes inside an already-open TWA. Close the app/browser task and launch the app again to supply a new nonce after changing accounts.
- If the web claim fails, an initial password change prevents it, or the server consumes a registration code but its response is lost, the current portal protocol may require closing and reopening the app. There is no server-side token-recovery/idempotency endpoint to fix those cases entirely in Android.
- Do not distribute the APK before checking login, pairing and background behavior on a real device against the production portal.

## Validation of the current startup update

On 2026-11-19, all **133 Android unit/Robolectric tests passed** across 13 suites, with zero failures, errors or skipped tests. This includes the previous 98 tests and 35 additional browser-provider, asynchronous startup, launch/cancellation ordering, feature-cache, safe-URL and setup responsiveness cases. Both `:app:assembleDebug` and `:app:minifyReleaseWithR8` completed successfully on this source, using Gradle 8.7, Android SDK 34/build tools 34.0.0 and Java 17. Environment-specific toolchain/network setup is outside the project and is not included in the source ZIP.

The production signing/build configuration, dependency versions and GitHub workflows were compared to the supplied Android baseline and are unchanged. All 663 extracted portal files were compared byte-for-byte with their supplied ZIP and are unchanged. No production signing key was read, no production APK was signed locally, and no live portal account or physical Android device was used. The tests do not measure real-phone launch speed or prove end-to-end browser session/Push delivery; the acceptance scenarios and deferred frontend changes are in [AUTOMATIC-SETUP-AND-PERFORMANCE-FA.md](AUTOMATIC-SETUP-AND-PERFORMANCE-FA.md).

## Previous baseline validation

On 2026-11-19, all **98 Android tests passed**, with no failed or skipped tests: the previous 64 regression cases, 25 new independent-policy/cache/permission-gate cases, and 9 native setup-screen layout/render/interaction cases. `:app:assembleDebug` and `:app:minifyReleaseWithR8` also completed successfully on the final source. Local validation used Gradle 8.7, Android SDK 34/build tools 34.0.0 and OpenJDK 21 with Java/Kotlin target 17; the GitHub workflow remains on Java 17. Environment-specific local network configuration is not part of the source package.

The setup tests render actual Android views using Robolectric native graphics on API 34. Twelve PNGs covered light/dark mode, 320/360/600dp widths, 1.5×/2× text, scrolling, grouping and action callbacks. Text clipping, horizontal overflow and 48dp touch targets were checked. The light/dark onboarding examples are included in `docs/previews/`. Measured ordinary text/button-label color pairs were at least 4.5:1; the 20sp bold gradient heading exceeded 3:1. This is not a claim of full accessibility certification or physical-device testing.

Source review confirmed that automatic attendance remains silent, queue/ownership behavior and TWA notifications are preserved, and late geofence responses no longer re-enable a cached master-off state. Production workflows and the private signing key were not changed.

All 663 extracted portal files were compared against the supplied portal ZIP and were unchanged. This validation did not access the production signing key, sign a production APK, log into the live portal, or run the app on a physical Android device. The production APK is built and signed in the existing GitHub Actions workflow using the existing repository secrets.

### درخواست اعلان در اولین اجرا

در نسخهٔ اصلاح‌شده، اگر مجوز اعلانِ APK در اندروید ۱۳+ داده نشده باشد، پنجرهٔ رسمی اندروید در اولین اجرا باز می‌شود، حتی وقتی کلید کلی امکانات Native در پرتال خاموش است. جزئیات و سناریوهای تست: [`NOTIFICATION-FIRST-LAUNCH-FA.md`](NOTIFICATION-FIRST-LAUNCH-FA.md).


## گزارش شکست تست GitHub Actions

اگر `:app:testDebugUnitTest` شکست خورد، راهنمای [CI-TEST-FAILURE-FA.md](CI-TEST-FAILURE-FA.md) را ببینید. Workflow گزارش شکست را در خروجی و Artifact ارائه می‌کند.


## رفع خطای Robolectric / Maven Central (HTTP 429)

جزئیات و راهنمای اجرای مجدد در فایل [`CI-MAVEN-429-FIX-FA.md`](CI-MAVEN-429-FIX-FA.md) آمده است.


### Native home-screen quick access widget (1.0.4)

The Android widget displays the FAIPCO app icon and the same four app-routed portal destinations as the launcher long-press shortcuts. The layout explicitly anchors icons to the physical right, including on English-language phones. The widget works locally without new backend endpoints or permissions. See `WIDGET-QUICK-ACCESS.md` for install and testing instructions.

## Home-screen widget display fix (1.0.5)

If Android Launcher displays `Can't load widget` on version 1.0.4, apply the XML divider fix; the widget now uses only RemoteViews-supported classes. See [WIDGET-FIX-REMOTE-VIEWS-FA.md](WIDGET-FIX-REMOTE-VIEWS-FA.md). Existing portal integration and signing key are unchanged.

## Native 2x2 widget refresh (1.0.6)

The four existing widget destinations now render in two rows of two, with touch ripple, smaller exterior padding, a larger FAIPCO icon and responsive compact/wide layouts. For supported Android 12+ launchers the widget uses size-aware RemoteViews; older Android versions receive portrait/landscape variants. The widget has no server dependencies. See `WIDGET-2X2-RTL-FA.md`.

## Production + test variants (1.0.6)

A second app `ir.faipco.portal.test` targets `portal-test.faipco.ir`; the existing `ir.faipco.portal` production ID and portal.faipco.ir remain unchanged. Actions has **Build Test APK** and **Build Production APK** workflows; both sign with the existing key. See [TEST-BUILD-FA.md](TEST-BUILD-FA.md).
