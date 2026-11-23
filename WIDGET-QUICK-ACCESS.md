> **Latest widget (1.0.6):** Four links are now a responsive 2×2 RTL grid with press ripple, a larger app icon and a wide-short landscape mode. Use versionCode **10006** (or higher than the installed release). Full instructions: [WIDGET-2X2-RTL-FA.md](WIDGET-2X2-RTL-FA.md). Earlier 1.0.4/1.0.5 notes remain below as history.

# FAIPCO native home-screen quick access widget (test release)

This release adds a static **Android home-screen widget** for the same four working long-press shortcuts. No portal source files or APIs are changed.

## Routes (all go through native EntryActivity -> TWA)

- **داشبورد من**: `https://portal.faipco.ir/my-dashboard`
- **کارتابل درخواست**: `https://portal.faipco.ir/requests`
- **اطلاعیه‌ها**: `https://portal.faipco.ir/notices`
- **پنل کاربری**: `https://portal.faipco.ir/profile`

## Behavior

- The widget uses the app icon from the existing APK (not a remote logo).
- The icon stays on the **physical right** of every label, including if the phone is set to English. Each row is a separate click target.
- Selecting a row opens the app's normal EntryActivity, preserving notification onboarding, the validated portal URL and Chrome/TWA session behavior.
- The widget is entirely local. It does not query the server or display attendance/unread notices yet.
- Android 6+ supports this legacy RemoteViews widget; launcher-specific widget positioning/sizing may vary.
- Light/dark colors follow the OS theme. Horizontal and vertical resizing are available, with a 4 x 4-cell suggested default size.
- No new permission, signing key or SHA-256 fingerprint is required.

## Install / test

1. Merge the changed files into your existing private `faipco-portal-android` repository.
2. In GitHub Actions -> Build Production APK, build `version_code=10004`, `version_name=1.0.4` (or increase the code further if you already published it).
3. Update the existing APK using the **same signing key**.
4. Long-press the phone's home screen -> Widgets -> FAIPCO -> **Quick access** and place the widget.
5. Test all four rows on a phone with English language and on a phone with Persian language, plus light/dark mode. Test with an active Chrome session and after a legitimate session expiry.

## Future widget data

Attendance and unread-notice counts require an authenticated data source accessible to native Android. TWA browser cookies cannot be read directly by this widget. For now this release includes **only the four navigation actions**.

## Validation scope

The XML, manifest links and path parity with the original shortcuts can be validated statically. The new unit test verifies these constraints. A device/launcher test and GitHub CI build are required before calling it production-tested.

## Fix for Launcher `Can't load widget` (1.0.5)

Version 1.0.4 used a plain `<View>` divider, which Android RemoteViews cannot inflate. The 1.0.5 patch uses an allowed `TextView` divider and adds a whitelist regression test. See [WIDGET-FIX-REMOTE-VIEWS-FA.md](WIDGET-FIX-REMOTE-VIEWS-FA.md).
