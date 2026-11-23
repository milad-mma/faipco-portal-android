# FAIPCO Android: quick shortcuts for testing

The production APK now declares **four static Android App Shortcuts**. Long-press the
**FAIPCO** launcher icon on Android 7.1 (API 25) or later; the launcher should show:

| Shortcut (Persian label) | Portal URL |
| --- | --- |
| Dashboard (`shortcut_dashboard_long`) | `https://portal.faipco.ir/my-dashboard` |
| Request inbox (`shortcut_requests_long`) | `https://portal.faipco.ir/requests` |
| Notices (`shortcut_notices_long`) | `https://portal.faipco.ir/notices` |
| User profile (`shortcut_profile_long`) | `https://portal.faipco.ir/profile` |

The full Persian labels are in `app/src/main/res/values/strings.xml`.
Some launchers show a shorter label for the request inbox when space is tight.

## How it works

- `app/src/main/res/xml/shortcuts.xml` declares the four shortcuts and their icons.
- `AndroidManifest.xml` registers the XML resource on the actual LAUNCHER activity,
  `EntryActivity`, not on a separate browser or exported shortcut-only component.
- Every shortcut has an explicit Android VIEW intent to `EntryActivity` carrying
  a **fixed trusted HTTPS URL**, rather than opening Chrome independently.
- `EntryActivity` retains the URL while the existing notification permission/setup
  flow runs, and forwards it to `MainLauncherActivity`.
- The existing `PortalLaunchUrl` function validates the trusted origin and adds
  `source=android-app`; when native mobile integration is enabled, it adds the
  existing device-link nonce. No login cookies, tokens, or credentials are in the shortcut.
- The existing portal's ProtectedRoute remains responsible for authentication.
  A valid browser session should be reused. If a user is not signed in, they must
  sign in normally; returning to the original page after login depends on portal behavior.
- No backend or frontend changes are required. No change to the signing certificate.

## Test on a physical phone

1. Update the existing APK using the **same release signing key** and a **higher**
   `version_code` than the installed build. For the currently provided 1.0.2/code10002,
   use 1.0.3/code10003 if no higher build was already installed.
2. Long-press the FAIPCO icon on the home screen or app drawer.
3. Verify four entries exist; select each and check the final portal route.
4. With an active Chrome session, verify there is no unnecessary re-login.
5. With no active session, verify the portal requires normal authentication.
6. If permission setup is pending, verify the selected destination is still opened
   after onboarding completes.
7. Open each while FAIPCO is already running. Also test after the app is fully closed.
8. Try a Samsung, Xiaomi, and Pixel launcher if available. Stock Android 6 does not
   support this long-press shortcut feature.

**Important:** static shortcuts target the production portal domain literally.
If `portalHost` ever changes, update the four URLs in `shortcuts.xml` too.
The ability to pin these shortcuts to the home screen and their display order
are launcher-specific. They do not add separate app installations.

## CI

The project includes `AppShortcutsTest` to validate all four resource entries,
labels, icons, the manifest registration, explicit entry activity, exact production
routes, and the existing URL security/linking behavior. The GitHub build workflow
runs these unit tests before signing the production APK.
