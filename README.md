# FAIPCO Portal Android — Production

Private source repository: `milad-mma/faipco-portal-android` (create it first). This is a clean import of the existing Android source, not a fork with old Git history. The app connects to `https://portal.faipco.ir`.

## Important: fresh signing key and installation

- This project deliberately uses a **NEW signing key**. Previous APKs signed with another key **cannot be updated** by this one.
- `applicationId` is still `ir.faipco.portal` for compatibility with portal links/APIs. Therefore uninstall the previously installed application with the same ID before installing the new APK. Uninstalling removes its local app data and any unsent local attendance events; **sync/verify all pending attendance events first**.
- To allow old and new apps to coexist, a different `applicationId` is required, plus changes to Android intent handlers, portal pairing and Digital Asset Links. This package does **not** make that change.
- Never commit the private key, password, base64 key, or secrets to Git.

## Step 1 — Create the private GitHub repository

Create an **empty, Private** repository called `faipco-portal-android` under `milad-mma`. Do not add a GitHub README or .gitignore. Extract this archive and upload its contents as repository root, including hidden `.github/`. Or run:

```bash
git init -b main
git add .
git commit -m "Initialize FAIPCO production Android app"
git remote add origin git@github.com:milad-mma/faipco-portal-android.git
git push -u origin main
```

## Step 2 — Generate a NEW signing key LOCALLY

Requires Java JDK (`keytool`) and a shell with `base64`. On Linux / WSL / Git Bash:

```bash
bash tools/create-signing-key.sh
```

The script writes `signing-local/faipco-release.jks` and `signing-local/KEYSTORE_BASE64.txt`, both ignored by Git. It displays the SHA-256 **certificate fingerprint**. Store the `.jks` file and its password in **separate secure backup locations**. Never send those values into a chat or issue tracker.

In GitHub repository **Settings > Secrets and variables > Actions**, create these repository secrets:

| Secret | Value |
| --- | --- |
| `KEYSTORE_BASE64` | Entire contents of `signing-local/KEYSTORE_BASE64.txt` |
| `KEYSTORE_PASSWORD` | Password entered when generating keystore |
| `KEY_ALIAS` | `faipco` |
| `KEY_PASSWORD` | Same password as keystore |

> The project intentionally does **not** generate a signing key in GitHub Actions because storing a private key and its passwords together as a downloadable workflow artifact increases exposure.

## Step 3 — Trust the production domain

For Android TWA, add the SHA-256 **signing certificate** fingerprint to the portal's Android app settings and ensure `https://portal.faipco.ir/.well-known/assetlinks.json` includes:

```json
[{"relation":["delegate_permission/common.handle_all_urls"],"target":{"namespace":"android_app","package_name":"ir.faipco.portal","sha256_cert_fingerprints":["REPLACE_WITH_NEW_CERT_SHA256"]}}]
```

If existing trusted apps or fingerprints are in the file, retain their entries unless intentionally revoking them. Verify the JSON is served publicly over HTTPS without redirect at this exact well-known path. A mismatch makes the TWA open with browser UI rather than trusted fullscreen behavior.

## Step 4 — Build the first APK

GitHub > Actions > **Build Production APK** > Run workflow, with `version_code = 10001` and `version_name = 1.0.1`. The output is an artifact containing the signed APK and SHA256SUMS.txt. Each subsequent *published* APK must have a strictly higher `version_code` (e.g. 10002). `versionName` is display-only.

The build no longer runs on every push to prevent accidental production APK builds. The GitHub Actions workflow requires secrets and explicitly supplied version metadata.

## Step 5 — Before deploying to users

1. Confirm the production server matches this source's `/api/v1/mobile/...` API contracts and that mobile integration is enabled.
2. Verify `assetlinks.json` and the actual production signing SHA-256 fingerprint.
3. Test APK install, pairing, Chrome/TWA display, geofencing, offline event synchronization, notifications, and reboot recovery on test devices.
4. Back up and reconcile pending local attendance data on any device running the old APK **before uninstalling**.
5. Publish the signed APK through the portal's Android app versions panel only after acceptance tests.

## Source behavior

Existing native code remains unchanged here: TWA, pairing, background geofences, offline event queues, connection reporting and error reporting. The security/reliability changes discussed separately (encrypted-storage failover, persistent event queue, battery behavior) are **not** implemented in this bootstrap package; do not mistake repo bootstrap for a production hardening pass.
