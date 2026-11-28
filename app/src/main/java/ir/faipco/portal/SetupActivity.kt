package ir.faipco.portal

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * بخش بومی اپ:
 * - حالت ورود (EXTRA_ONBOARDING): فقط موارد الزامی در PermissionPolicy شرط بازکردن پرتال‌اند.
 *   تنظیم هر دسترسی مستقل است؛ مجوز واقعی فقط با انتخاب کاربر و تأیید اندروید داده می‌شود.
 * - اتصال دستی گوشی به حساب (با کد یک‌بارمصرف از پرتال: faipco://pair?code=...) و راهنمای کامل
 *   دسترسی‌ها (faipco://setup). الزام سیاست و وضعیت واقعی گوشی جدا نمایش داده می‌شوند.
 * طراحی بومی صفحه از فونت، رنگ‌ها و کارت‌های داشبورد پرتال استفاده می‌کند.
 */
class SetupActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ONBOARDING = "onboarding"
        const val EXTRA_TARGET_URI = "target_uri" // آدرس لینکی که اپ با آن باز شده بود (بعد از کامل شدن دسترسی‌ها)
        const val EXTRA_AUTO_REQUEST_NOTIFICATIONS = "auto_request_notifications"
    }

    private var onboarding = false
    private var onboardingFinished = false
    /** Android 13+ first-run consent is independent of the native attendance master switch. */
    private var initialNotificationRequest = false
    private var waitingForNotificationResult = false
    private var continueBackgroundRequest = false
    private var restoredOptionalExpanded: Boolean? = null
    private enum class Step(val permission: AppPermission?) {
        ACCOUNT(null),
        BASIC_LOCATION(AppPermission.COARSE_LOCATION),
        KEEP_PERMISSIONS(AppPermission.KEEP_PERMISSIONS),
        LOCATION(AppPermission.FINE_LOCATION),
        BACKGROUND(AppPermission.BACKGROUND_LOCATION),
        GPS_ON(AppPermission.LOCATION_ENABLED),
        NOTIFICATIONS(AppPermission.NOTIFICATIONS),
        BATTERY(AppPermission.BATTERY_UNRESTRICTED),
        AUTOSTART(AppPermission.AUTOSTART),
    }

    private lateinit var screen: SetupScreen
    private var pairing = false
    private var pairError: String? = null
    private data class AccountSnapshot(val connected: Boolean, val heldEvents: Int)
    private var accountSnapshot: AccountSnapshot? = null
    private var accountRefresh: Job? = null

    private val prefs by lazy { getSharedPreferences("faipco", MODE_PRIVATE) }
    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if ((key == "permission_policy" || key == "feature_enabled") && ::screen.isInitialized) {
            // Always post: a SharedPreferences callback may run while the policy lock is held.
            screen.post {
                if (!isFinishing && !isDestroyed) {
                    refreshAccountSnapshot()
                    refresh()
                }
            }
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            if (waitingForNotificationResult) {
                waitingForNotificationResult = false
                initialNotificationRequest = false
            }
            val foregroundGranted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
            val backgroundRequested = continueBackgroundRequest || requiredForEntry(Step.BACKGROUND)
            continueBackgroundRequest = false
            if (foregroundGranted && applicable(Step.BACKGROUND) && backgroundRequested &&
                !done(Step.BACKGROUND) && (!requiredForEntry(Step.LOCATION) || done(Step.LOCATION))) {
                requestBackground()
            }
            refresh()
            if (onboarding) continueOnboarding()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onboarding = intent?.getBooleanExtra(EXTRA_ONBOARDING, false) == true
        initialNotificationRequest = savedInstanceState?.getBoolean("initial_notification_request")
            ?: (intent?.getBooleanExtra(EXTRA_AUTO_REQUEST_NOTIFICATIONS, false) == true)
        waitingForNotificationResult = savedInstanceState?.getBoolean("waiting_for_notification_result", false) == true
        restoredOptionalExpanded = savedInstanceState?.getBoolean("optional_expanded")
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        window.statusBarColor = ContextCompat.getColor(this, R.color.setup_background)
        window.navigationBarColor = ContextCompat.getColor(this, R.color.setup_surface)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
        buildUi()
        prepareBrowser()
        handleIntent(intent)
        refreshSettings()
    }

    /** Warm the same browser while the user handles permissions; never wait for it to open the portal. */
    private fun prepareBrowser() {
        lifecycleScope.launch {
            try {
                val provider = withContext(Dispatchers.IO) {
                    BrowserProvider.select(applicationContext)
                }
                if (!isFinishing && !isDestroyed) BrowserProvider.warmUp(applicationContext, provider)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Optional preparation must not prevent permissions or a normal browser launch.
            }
        }
    }

    /**
     * همان مسیر مشترک FeatureWorker: سیاست نبود ← پیش‌فرض بسته؛ خطای شبکه ← تنظیم معتبر قبلی.
     * پرتال فعلی فقط کلید اصلی را می‌دهد؛ هیچ تغییر سمت پرتال برای اجرای این نسخه لازم نیست.
     */
    private fun refreshSettings() {
        lifecycleScope.launch {
            Work.refreshFeatureSettings(this@SetupActivity) ?: return@launch
            if (onboardingFinished || isFinishing) return@launch
            refresh()
            if (onboarding) continueOnboarding()
        }
    }

    override fun onStart() {
        super.onStart()
        prefs.registerOnSharedPreferenceChangeListener(settingsListener)
    }

    override fun onStop() {
        prefs.unregisterOnSharedPreferenceChangeListener(settingsListener)
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::screen.isInitialized) outState.putBoolean("optional_expanded", screen.optionalExpanded)
        outState.putBoolean("initial_notification_request", initialNotificationRequest)
        outState.putBoolean("waiting_for_notification_result", waitingForNotificationResult)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // صفحه از قبل باز بود (singleTask) و حالا از EntryActivity در حالت الزامی آمده است
        if (intent.getBooleanExtra(EXTRA_ONBOARDING, false) && !onboarding) {
            onboarding = true
            onboardingFinished = false
            restoredOptionalExpanded = null
            buildUi()
            refreshSettings()
        }
        if (intent.getBooleanExtra(EXTRA_AUTO_REQUEST_NOTIFICATIONS, false) && !waitingForNotificationResult) {
            initialNotificationRequest = true
        }
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        UnusedPermissions.refresh(this) {
            if (!isFinishing && !isDestroyed) {
                refresh()
                if (onboarding) continueOnboarding()
            }
        }
        refreshAccountSnapshot()
        refresh()
        // هر بار برگشت به این صفحه (مثلاً از تنظیمات گوشی): ثبت محدوده‌ها و گزارش وضعیت
        lifecycleScope.launch(Dispatchers.IO) {
            if (Prefs.featureEnabled(applicationContext) && Prefs.deviceToken(applicationContext) != null) {
                Work.syncNow(applicationContext, forceRegister = false)
            }
        }
        if (initialNotificationRequest && !waitingForNotificationResult) {
            // Wait for the first frame: ask from a visible, dashboard-styled Activity.
            // Do not route to Chrome while the one-time dialog is pending.
            screen.post {
                if (!isFinishing && !isDestroyed && initialNotificationRequest && !waitingForNotificationResult) {
                    if (NotificationOnboarding.shouldPrompt(this)) {
                        waitingForNotificationResult = true
                        NotificationOnboarding.markPrompted(this)
                        permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                    } else {
                        initialNotificationRequest = false
                        if (onboarding) continueOnboarding()
                    }
                }
            }
        } else if (onboarding) continueOnboarding()
    }

    /** Protected credentials and queue scans must not block the first permission-screen frame. */
    private fun refreshAccountSnapshot() {
        accountRefresh?.cancel()
        if (!Prefs.featureEnabled(this)) {
            accountSnapshot = null
            return
        }
        accountRefresh = lifecycleScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                try {
                    if (!Prefs.featureEnabled(applicationContext)) null else {
                        val session = Prefs.session(applicationContext)
                        AccountSnapshot(session != null, Prefs.heldEventCount(applicationContext, session))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null // Unknown status must not prevent normal portal entry.
                }
            }
            if (!isFinishing && !isDestroyed && Prefs.featureEnabled(this@SetupActivity)) {
                accountSnapshot = snapshot
                refresh()
            }
        }
    }

    // ------------------------------------------------------------------ حالت شروع (اولین اجرا)

    /** پس از تکمیل موارد الزامی، پرتال باز می‌شود؛ هر درخواست تازه با انتخاب صریح کاربر است. */
    private fun continueOnboarding() {
        if (onboardingFinished || isFinishing || initialNotificationRequest || waitingForNotificationResult) return
        if (nextMissing() == null) {
            finishOnboarding()
        }
    }

    private fun finishOnboarding() {
        if (onboardingFinished || nextMissing() != null) return // فقط دسترسی‌های الزامیِ حالت فعلی شرط ورودند
        onboardingFinished = true
        Prefs.setOnboarded(this)
        val target = intent?.getStringExtra(EXTRA_TARGET_URI)
        if (!target.isNullOrBlank()) {
            startActivity(Intent(this, MainLauncherActivity::class.java).setData(Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
        } else {
            openPortal("/")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // حالت الزامی: بدون دسترسی‌ها برگشت به پرتال ممکن نیست؛ اپ بسته می‌شود
        if (onboarding) {
            finishAffinity()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    // ------------------------------------------------------------------ اتصال به حساب

    private fun handleIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.host == "pair") {
            val code = data.getQueryParameter("code")
            if (!code.isNullOrBlank()) pair(code)
        }
    }

    private fun pair(code: String) {
        pairing = true
        pairError = null
        refresh()
        lifecycleScope.launch {
            val error = withContext(Dispatchers.IO) {
                try {
                    DeviceRegistration.manual(this@SetupActivity, code)
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ApiException) {
                    e.message
                } catch (e: Exception) {
                    "ارتباط با سرور برقرار نشد؛ اینترنت را بررسی کنید و از پرتال دوباره «فعال‌سازی» را بزنید."
                }
            }
            pairing = false
            pairError = error
            refreshAccountSnapshot()
            refresh()
        }
    }

    // ------------------------------------------------------------------ وضعیت هر مرحله

    private fun requiredForEntry(step: Step): Boolean = step.permission?.let {
        PermissionPolicy.current(this).isRequired(it) && DeviceState.applicable(this, it)
    } ?: false

    private fun applicable(step: Step): Boolean = when {
        // Web push may be active even while the native attendance feature is off.
        // Allow configuring notifications on the native setup screen in either case.
        step == Step.NOTIFICATIONS -> true
        !Prefs.featureEnabled(this) -> false
        step == Step.ACCOUNT -> !onboarding
        else -> step.permission?.let { DeviceState.applicable(this, it) } == true
    }

    private fun done(step: Step): Boolean = step.permission?.let {
        DeviceState.permissionGranted(this, it)
    } ?: (accountSnapshot?.connected == true)

    private fun nextMissing(): Step? = Step.values().firstOrNull {
        applicable(it) && requiredForEntry(it) && !done(it)
    }

    private fun rowModel(step: Step): SetupRowModel {
        val required = requiredForEntry(step)
        val granted = done(step)
        val detail = when (step) {
            Step.ACCOUNT -> Triple("اتصال به حساب", "گوشی پس از ورود به پرتال، خودکار به حساب شما متصل می‌شود.", R.drawable.ic_setup_account)
            Step.BASIC_LOCATION -> Triple("دسترسی به موقعیت", "برای این دسترسی، موقعیت تقریبی کافی است.", R.drawable.ic_setup_location)
            Step.KEEP_PERMISSIONS -> Triple("حفظ مجوزها هنگام استفاده‌نکردن", "گزینهٔ حذف مجوزهای برنامهٔ استفاده‌نشده را در تنظیمات گوشی خاموش کنید.", R.drawable.ic_setup_account)
            Step.LOCATION -> Triple("موقعیت دقیق", "برای تشخیص حضور در محدودهٔ محل کار.", R.drawable.ic_setup_location)
            Step.BACKGROUND -> Triple("موقعیت در پس‌زمینه", "برای تشخیص ورود و خروج، حتی وقتی اپ بسته است.", R.drawable.ic_setup_background)
            Step.GPS_ON -> Triple("موقعیت‌یاب گوشی", "برای شناسایی محدودهٔ محل کار، موقعیت‌یاب را روشن کنید.", R.drawable.ic_setup_gps)
            Step.NOTIFICATIONS -> Triple("اعلان‌های پرتال", "برای دریافت اطلاعیه‌ها، نامه‌ها و پیام‌های پرتال.", R.drawable.ic_setup_notification)
            Step.BATTERY -> Triple("فعالیت بدون محدودیت باتری", "برای کاهش توقف کارهای پس‌زمینه توسط گوشی.", R.drawable.ic_setup_battery)
            Step.AUTOSTART -> Triple("اجرای خودکار", "تنظیم مخصوص بعضی گوشی‌ها؛ وضعیت آن با تأیید شما ثبت می‌شود.", R.drawable.ic_setup_autostart)
        }
        val description = detail.second + if (step.permission?.let { PermissionPolicy.current(this).isRequiredByDependency(it) } == true) {
            " این دسترسی پیش‌نیاز موقعیت پس‌زمینه است."
        } else ""
        val status = when {
            step == Step.KEEP_PERMISSIONS && UnusedPermissions.state == UnusedPermissions.UNSUPPORTED -> "در این گوشی کاربرد ندارد"
            step == Step.KEEP_PERMISSIONS && UnusedPermissions.state == UnusedPermissions.UNAVAILABLE -> "وضعیت از اندروید قابل دریافت نیست"
            step == Step.KEEP_PERMISSIONS && UnusedPermissions.state == UnusedPermissions.UNKNOWN -> "وضعیت گوشی هنوز مشخص نیست"
            step == Step.ACCOUNT && pairing -> "در حال اتصال…"
            step == Step.ACCOUNT && pairError != null -> pairError!!
            step == Step.ACCOUNT && granted -> "گوشی متصل است"
            step == Step.ACCOUNT && accountSnapshot == null -> "در حال بررسی اتصال…"
            step == Step.ACCOUNT -> "پس از ورود به حساب متصل می‌شود"
            step == Step.AUTOSTART && granted -> "تأییدشده توسط شما"
            granted -> "فعال است"
            required -> "نیاز به فعال‌سازی"
            else -> "فعال نشده"
        }
        return SetupRowModel(
            key = step.name,
            title = detail.first,
            description = description,
            status = status,
            tone = when {
                step == Step.ACCOUNT && pairError != null -> SetupTone.ERROR
                granted -> SetupTone.SUCCESS
                required -> SetupTone.WARNING
                else -> SetupTone.NEUTRAL
            },
            required = required,
            icon = detail.third,
            actionLabel = when (step) {
                Step.ACCOUNT -> "بررسی اتصال در پرتال"
                Step.GPS_ON -> "بازکردن تنظیمات موقعیت"
                Step.BATTERY -> "تنظیم باتری"
                Step.AUTOSTART -> "بررسی اجرای خودکار"
                else -> "فعال‌کردن"
            },
            actionable = applicable(step) && !granted && !(step == Step.ACCOUNT && pairing),
            requirementLabel = if (step == Step.ACCOUNT) "خودکار" else if (required) "الزامی" else "اختیاری",
        )
    }

    private fun refresh() {
        val enabled = Prefs.featureEnabled(this)
        val missing = nextMissing()
        val models = Step.values().filter { it != Step.ACCOUNT && (applicable(it) || (enabled && it == Step.KEEP_PERMISSIONS)) }.map(::rowModel)
        val held = accountSnapshot?.heldEvents ?: 0
        screen.render(SetupScreenState(
            summary = when {
                initialNotificationRequest -> "اجازهٔ اعلان‌های پرتال"
                !enabled -> "پرتال آمادهٔ استفاده است"
                missing != null -> "تکمیل دسترسی‌های لازم"
                else -> "دسترسی‌های لازم آماده‌اند"
            },
            explanation = when {
                initialNotificationRequest -> "برای دریافت نامه‌ها و اطلاعیه‌ها، اجازهٔ نمایش اعلان را در پنجرهٔ اندروید انتخاب کنید."
                !enabled -> "ثبت تردد اندروید فعلاً غیرفعال است؛ دریافت اعلان‌های پرتال مستقل از آن است."
                missing != null -> "موارد دارای برچسب «الزامی» را فعال کنید. دسترسی‌های اختیاری را می‌توانید بعداً تنظیم کنید."
                accountSnapshot?.connected == true -> "گوشی به حساب شما متصل است. می‌توانید به پرتال برگردید یا دسترسی‌های اختیاری را بررسی کنید."
                accountSnapshot == null -> "می‌توانید پرتال را باز کنید؛ وضعیت اتصال گوشی در پس‌زمینه بررسی می‌شود."
                else -> "پرتال را باز کنید؛ اتصال این گوشی به حساب فعال شما خودکار انجام می‌شود."
            },
            rows = models,
            account = if (applicable(Step.ACCOUNT)) rowModel(Step.ACCOUNT) else null,
            primaryLabel = when (missing) {
                Step.BASIC_LOCATION -> "فعال‌کردن موقعیت"
                Step.KEEP_PERMISSIONS -> "تنظیم حفظ مجوزها"
                Step.LOCATION -> "فعال‌کردن موقعیت دقیق"
                Step.BACKGROUND -> "فعال‌کردن موقعیت پس‌زمینه"
                Step.GPS_ON -> "روشن‌کردن موقعیت‌یاب"
                Step.NOTIFICATIONS -> "فعال‌کردن اعلان‌های پرتال"
                Step.BATTERY -> "تنظیم دسترسی باتری"
                Step.AUTOSTART -> "بررسی اجرای خودکار"
                else -> if (onboarding) "ورود به پرتال" else "بازگشت به پرتال"
            },
            footer = when {
                !enabled -> ""
                missing != null -> "برای ادامه، دسترسی مشخص‌شده را بررسی کنید."
                else -> "دسترسی‌های اختیاری مانع ورود به پرتال نیستند."
            },
            warning = if (held > 0) "$held رویداد ارسال‌نشده از اتصال قبلی در این گوشی نگهداری شده و برای حساب فعلی ارسال نمی‌شود؛ با پشتیبانی هماهنگ کنید." else null,
            locationDisclosure = enabled,
        ))
    }

    // ------------------------------------------------------------------ انجام هر مرحله

    private fun perform(step: Step) {
        when (step) {
            Step.ACCOUNT -> openPortal("/mobile-app")
            Step.BASIC_LOCATION -> {
                if (prefs.getBoolean("coarse_asked", false) &&
                    !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION)) openAppSettings()
                else {
                    prefs.edit().putBoolean("coarse_asked", true).apply()
                    permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION))
                }
            }
            Step.KEEP_PERMISSIONS -> {
                val settings = runCatching {
                    androidx.core.content.IntentCompat.createManageUnusedAppRestrictionsIntent(this, packageName)
                }.getOrNull()
                if (settings == null) openAppSettings() else startActivitySafe(settings) { openAppSettings() }
            }
            Step.LOCATION -> requestLocation()
            Step.BACKGROUND -> requestBackground()
            Step.GPS_ON -> startActivitySafe(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            Step.NOTIFICATIONS -> requestNotifications()
            Step.BATTERY -> requestBattery()
            Step.AUTOSTART -> openAutostart()
        }
    }

    /** اجازه‌ی موقعیت؛ اگر کاربر قبلاً «دیگر نپرس» زده باشد، پنجره‌ی اندروید باز نمی‌شود و تنظیمات اپ باز می‌شود. */
    private fun requestLocation() {
        val asked = prefs.getBoolean("loc_asked", false)
        if (asked && !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)) {
            openAppSettings()
            return
        }
        prefs.edit().putBoolean("loc_asked", true).apply()
        permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    private fun requestBackground() {
        if (!DeviceState.coarseLocation(this)) {
            continueBackgroundRequest = true
            perform(if (PermissionPolicy.current(this).isRequired(AppPermission.FINE_LOCATION)) Step.LOCATION else Step.BASIC_LOCATION)
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val permission = Manifest.permission.ACCESS_BACKGROUND_LOCATION
        val needsSettings = prefs.getBoolean("bg_asked", false) && !shouldShowRequestPermissionRationale(permission)
        AlertDialog.Builder(this)
            .setTitle("موقعیت «همیشه مجاز»")
            .setMessage(if (needsSettings)
                "در تنظیمات برنامه، «مجوزها» ← «موقعیت مکانی» ← «همیشه مجاز» را انتخاب کنید."
                else "در صفحهٔ بعد، گزینهٔ «همیشه مجاز» (Allow all the time) را انتخاب کنید.")
            .setPositiveButton("ادامه") { _, _ ->
                if (needsSettings) openAppSettings() else {
                    prefs.edit().putBoolean("bg_asked", true).apply()
                    permissionLauncher.launch(arrayOf(permission))
                }
            }
            .setNegativeButton("انصراف", null)
            .show()
    }

    private fun requestNotifications() {
        if (DeviceState.notifications(this)) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            (NotificationOnboarding.shouldPrompt(this) ||
                shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
            NotificationOnboarding.markPrompted(this)
            permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        } else {
            // Previously denied permanently, notifications disabled in system settings,
            // or pre-Android-13 (no POST_NOTIFICATIONS runtime permission).
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            startActivitySafe(intent) { openAppSettings() }
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestBattery() {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        startActivitySafe(intent) { startActivitySafe(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }

    private fun openAutostart() {
        val candidates = listOf(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
            ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
        )
        val opened = candidates.any { c ->
            runCatching { startActivity(Intent().setComponent(c).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
        }
        if (!opened) openAppSettings()
        AlertDialog.Builder(this)
            .setTitle("اجرای خودکار")
            .setMessage("در صفحه‌ای که باز شد، اجرای خودکار (Autostart) را برای FAIPCO روشن کنید. انجام دادید؟")
            .setPositiveButton("بله، روشن کردم") { _, _ ->
                Prefs.setAutostartConfirmed(this, true)
                refresh()
            }
            .setNegativeButton("هنوز نه", null)
            .show()
    }

    private fun openAppSettings() {
        startActivitySafe(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    private fun startActivitySafe(intent: Intent, fallback: (() -> Unit)? = null) {
        try {
            startActivity(intent)
        } catch (e: Exception) {
            fallback?.invoke()
        }
    }

    private fun openPortal(path: String) {
        val uri = Uri.parse(BuildConfig.PORTAL_URL + path).buildUpon().appendQueryParameter("source", "android-app").build()
        startActivity(Intent(this, MainLauncherActivity::class.java).setData(uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    // ------------------------------------------------------------------ رابط کاربری

    private fun buildUi() {
        screen = SetupScreen(
            context = this,
            onAction = { key -> Step.values().firstOrNull { it.name == key }?.let { step ->
                if (applicable(step)) perform(step)
            } },
            onContinue = {
                refresh()
                val missing = nextMissing()
                when {
                    missing != null -> perform(missing)
                    onboarding -> finishOnboarding()
                    else -> openPortal("/")
                }
            },
            initiallyExpanded = restoredOptionalExpanded ?: !onboarding,
        )
        setContentView(screen)
        refresh()
    }
}
