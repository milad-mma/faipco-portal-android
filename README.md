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

## Step 3 — Trust the production domain

For Android TWA, add the SHA-256 **signing certificate** fingerprint to the portal's Android app settings and ensure `https://portal.faipco.ir/.well-known/assetlinks.json` includes:

```json
[{"relation":["delegate_permission/common.handle_all_urls"],"target":{"namespace":"android_app","package_name":"ir.faipco.portal","sha256_cert_fingerprints":["REPLACE_WITH_NEW_CERT_SHA256"]}}]
```

If existing trusted apps or fingerprints are in the file, retain their entries unless intentionally revoking them. Verify the JSON is served publicly over HTTPS without redirect at this exact well-known path. A mismatch makes the TWA open with browser UI rather than trusted fullscreen behavior.

## Step 4 — Build the first APK using GitHub Actions

GitHub > Actions > **Build Production APK** > Run workflow, with `version_code = 10001` and `version_name = 1.0.1`. The output is an artifact containing the signed APK and SHA256SUMS.txt. Each subsequent *published* APK must have a strictly higher `version_code` (e.g. 10002). `versionName` is display-only.

The build no longer runs on every push to prevent accidental production APK builds. The GitHub Actions workflow requires secrets and explicitly supplied version metadata.

### Action runtime update

Both workflows now use Node.js 24-compatible actions: `actions/setup-java@v5`, `actions/upload-artifact@v6`, and, in the build workflow, `actions/checkout@v5` and `gradle/actions/setup-gradle@v5`. The Android build still uses Java 17 and Gradle 8.7.

The Node.js 20 / setup-java v4 warnings from an older successful run do not require replacing its signing key. That run's historical annotations remain visible; the updated actions take effect on future runs. Continue with the four existing repository secrets and run **Build Production APK**. Do not rerun **Create signing key** to clear old warnings.

## Step 5 — Before deploying to users

1. Confirm the production server matches this source's `/api/v1/mobile/...` API contracts and that mobile integration is enabled.
2. Verify `assetlinks.json` and the actual production signing SHA-256 fingerprint.
3. Test APK install, pairing, Chrome/TWA display, geofencing, offline event synchronization, notifications, and reboot recovery on test devices.
4. Back up and reconcile pending local attendance data on any device running the old APK **before uninstalling**.
5. Publish the signed APK through the portal's Android app versions panel only after acceptance tests.

## Source behavior

Existing native code remains unchanged here: TWA, pairing, background geofences, offline event queues, connection reporting and error reporting. The security/reliability changes discussed separately (encrypted-storage failover, persistent event queue, battery behavior) are **not** implemented in this bootstrap package; do not mistake repo bootstrap for a production hardening pass.
