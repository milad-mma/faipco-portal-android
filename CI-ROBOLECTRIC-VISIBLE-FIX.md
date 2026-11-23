# Fix for GitHub Actions Android unit-test failures (report 5)

## Source of the failure

The latest test report contains 139 tests: 137 succeeded and 2 failed. Both failures
occur in `NotificationOnboardingActivityTest` when its assertion attempts to read
`shadowOf(activity).lastRequestedPermission`.

The real `SetupActivity` intentionally calls `screen.post { ... }` to request
Android 13+ notification permission after its screen becomes visible. Robolectric's
`ActivityController.create().start().resume()` invokes the activity lifecycle, but
does not attach the activity's view hierarchy to a visible window. Therefore,
`screen.post` remains pending and no runtime permission request is observed.

## Change

In `NotificationOnboardingActivityTest.start()` use:

```kotlin
Robolectric.buildActivity(SetupActivity::class.java, intent)
    .create().start().resume().visible()
```

The production Android code, notification functionality, API, signing and build
settings are unchanged. The two existing tests still verify that a permission
request is made and that the app continues after both accept and decline.

## Apply

Replace `app/src/test/java/ir/faipco/portal/NotificationOnboardingActivityTest.kt`
in the repository with the version from this patch and commit the change.
Then rerun **Actions > Build Production APK > Run workflow**.

## Validation note

The test report and source code were inspected, and the patch was verified as a
single focused change. The Android SDK / Gradle test environment is unavailable
in this workspace, so full test execution must be confirmed by GitHub Actions.
Do not bypass, skip, or delete tests.
