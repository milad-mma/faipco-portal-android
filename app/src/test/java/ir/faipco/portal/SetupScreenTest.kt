package ir.faipco.portal

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.appcompat.widget.AppCompatButton
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/** Real native views/fonts/RTL layout, without an Activity, workers, or portal requests. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [34])
class SetupScreenTest {
    private data class Surface(
        val screen: SetupScreen,
        val width: Int,
        val height: Int,
        val actions: MutableList<String>,
        val continuations: AtomicInteger,
    )

    @After
    fun resetFontScale() {
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun permissions(notificationGranted: Boolean = false): List<SetupRowModel> = listOf(
        SetupRowModel(
            "notifications", "اعلان‌های پرتال", "برای دریافت اطلاعیه‌ها و پیام‌های پرتال با نام اپ.",
            if (notificationGranted) "فعال" else "نیاز به فعال‌سازی",
            if (notificationGranted) SetupTone.SUCCESS else SetupTone.WARNING,
            true, R.drawable.ic_setup_notification, "فعال‌کردن اعلان", !notificationGranted,
        ),
        SetupRowModel(
            "fine_location", "موقعیت دقیق", "برای تشخیص محدودهٔ کارخانه و ثبت خودکار ورود و خروج.",
            "اجازه داده نشده", SetupTone.NEUTRAL, false, R.drawable.ic_setup_location, "فعال‌کردن موقعیت", true,
        ),
        SetupRowModel(
            "background_location", "موقعیت در پس‌زمینه", "برای تشخیص ورود و خروج حتی زمانی که اپ بسته است.",
            "هنوز فعال نشده", SetupTone.NEUTRAL, false, R.drawable.ic_setup_background, "تنظیم دسترسی پس‌زمینه", true,
        ),
        SetupRowModel(
            "location_services", "موقعیت‌یاب گوشی", "برای تشخیص محدوده، موقعیت‌یاب (GPS) گوشی را روشن کنید.",
            "خاموش", SetupTone.NEUTRAL, false, R.drawable.ic_setup_gps, "تنظیمات موقعیت‌یاب", true,
        ),
        SetupRowModel(
            "battery_unrestricted", "محدودیت باتری", "برای ادامهٔ کار اپ در پس‌زمینه، محدودیت باتری را بررسی کنید.",
            "نیاز به بررسی", SetupTone.NEUTRAL, false, R.drawable.ic_setup_battery,
            "تنظیمات باتری", true, requirementLabel = "توصیه‌شده",
        ),
        SetupRowModel(
            "autostart", "اجرای خودکار", "در گوشی‌های شیائومی، هواوی و مشابه، تنظیم اجرای خودکار را بررسی کنید.",
            "هنوز بررسی نشده", SetupTone.NEUTRAL, false, R.drawable.ic_setup_autostart,
            "بررسی تنظیمات گوشی", true, requirementLabel = "توصیه‌شده",
        ),
    )

    private fun onboarding() = SetupScreenState(
        summary = "تکمیل دسترسی‌های لازم",
        explanation = "موارد دارای برچسب «الزامی» را فعال کنید. دسترسی‌های اختیاری را می‌توانید بعداً تنظیم کنید.",
        rows = permissions().map {
            if (it.key == "notifications") it.copy(
                description = "برای دریافت اطلاعیه‌ها، نامه‌ها و پیام‌های پرتال.",
                actionLabel = "فعال‌کردن",
            ) else it
        },
        primaryLabel = "فعال‌کردن اعلان‌های پرتال",
        footer = "برای ادامه، دسترسی مشخص‌شده را بررسی کنید.",
    )

    private fun manual() = SetupScreenState(
        summary = "وضعیت اتصال و دسترسی‌های گوشی",
        explanation = "اعلان‌ها فعال‌اند. امکانات مبتنی بر موقعیت را در صورت نیاز از بخش دسترسی‌های اختیاری فعال کنید.",
        rows = permissions(notificationGranted = true),
        primaryLabel = "بازگشت به پرتال",
        footer = "دسترسی‌های اختیاری مانع ورود به پرتال نیستند.",
        account = SetupRowModel(
            "account", "اتصال به حساب پرتال", "پس از ورود، این گوشی به حساب پرتال شما متصل می‌شود.",
            "در انتظار اتصال", SetupTone.NEUTRAL, false, R.drawable.ic_setup_account,
            "بررسی اتصال در پرتال", true, requirementLabel = "اتصال خودکار",
        ),
        warning = "۲ رویداد از اتصال قبلی در گوشی نگهداری شده و برای حساب فعلی ارسال نمی‌شود.",
    )

    private fun surface(
        state: SetupScreenState,
        widthDp: Int = 360,
        heightDp: Int = 800,
        dark: Boolean = false,
        fontScale: Float = 1f,
        expanded: Boolean = false,
    ): Surface {
        val mode = if (dark) "night" else "notnight"
        RuntimeEnvironment.setQualifiers("fa-rIR-ldrtl-w${widthDp}dp-h${heightDp}dp-port-$mode-mdpi")
        RuntimeEnvironment.setFontScale(fontScale)
        val app: Application = RuntimeEnvironment.getApplication()
        val context = ContextThemeWrapper(app, R.style.Theme_Faipco_Setup)
        val actions = mutableListOf<String>()
        val continuations = AtomicInteger()
        val screen = SetupScreen(context, { actions += it }, { continuations.incrementAndGet() }, expanded)
        screen.render(state)
        val density = context.resources.displayMetrics.density
        return Surface(screen, (widthDp * density).roundToInt(), (heightDp * density).roundToInt(), actions, continuations)
            .also { layout(it) }
    }

    private fun layout(surface: Surface) {
        surface.screen.measure(
            View.MeasureSpec.makeMeasureSpec(surface.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(surface.height, View.MeasureSpec.EXACTLY),
        )
        surface.screen.layout(0, 0, surface.width, surface.height)
    }

    private fun views(root: View, includeHidden: Boolean = false): Sequence<View> = sequence {
        if (!includeHidden && root.visibility != View.VISIBLE) return@sequence
        yield(root)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) yieldAll(views(root.getChildAt(i), includeHidden))
        }
    }

    private fun visibleText(screen: SetupScreen): List<String> =
        views(screen).filterIsInstance<TextView>().map { it.text.toString() }.toList()

    private fun row(screen: SetupScreen, key: String): ViewGroup =
        checkNotNull(screen.findViewWithTag<ViewGroup>("permission-row:$key")) { "Missing permission row: $key" }

    private fun rowAction(screen: SetupScreen, key: String): AppCompatButton =
        views(row(screen, key), includeHidden = true).filterIsInstance<AppCompatButton>().single()

    private fun assertReadableLayout(surface: Surface) {
        val screen = surface.screen
        assertEquals(View.LAYOUT_DIRECTION_RTL, screen.layoutDirection)
        val targetSize = (48 * screen.resources.displayMetrics.density).roundToInt()
        var textCount = 0
        for (view in views(screen)) {
            val name = if (view is TextView) "${view.javaClass.simpleName}: ${view.text.toString().take(70)}" else view.javaClass.simpleName
            val parent = view.parent as? View
            if (parent != null) {
                assertTrue("Horizontal overflow at start: $name", view.left >= -1)
                assertTrue("Horizontal overflow at end: $name (${view.right} > ${parent.width})", view.right <= parent.width + 1)
            }
            if (view is TextView && view.text.isNotEmpty()) {
                textCount++
                val textLayout = checkNotNull(view.layout) { "No text layout: $name" }
                val usableWidth = view.width - view.compoundPaddingLeft - view.compoundPaddingRight
                val usableHeight = view.height - view.compoundPaddingTop - view.compoundPaddingBottom
                assertTrue("No width for text: $name", usableWidth > 0)
                assertTrue("Cropped text height: $name (${textLayout.height} > $usableHeight)", textLayout.height <= usableHeight + 1)
                for (line in 0 until textLayout.lineCount) {
                    assertEquals("Ellipsized text: $name", 0, textLayout.getEllipsisCount(line))
                    assertTrue("Cropped text width: $name", textLayout.getLineMax(line) <= usableWidth + 1f)
                }
            }
            if (view is AppCompatButton) {
                assertTrue("Touch target too short: $name", view.height >= targetSize)
                assertTrue("Touch target too narrow: $name", view.width >= targetSize)
            }
        }
        assertTrue("Expected real Persian content to have been laid out", textCount >= 8)
        val primary = screen.findViewById<AppCompatButton>(R.id.setup_primary_action)
        assertTrue("The primary action must remain outside the scrolling content", primary.height >= targetSize)
        assertFalse(views(screen.findViewById<ScrollView>(R.id.setup_scroll)).any { it === primary })
    }

    private fun savePng(surface: Surface, name: String) {
        val bitmap = Bitmap.createBitmap(surface.width, surface.height, Bitmap.Config.ARGB_8888)
        try {
            surface.screen.draw(Canvas(bitmap))
            val output = File("build/reports/setup-screen/$name.png")
            assertTrue("Cannot create native-render output directory", output.parentFile!!.isDirectory || output.parentFile!!.mkdirs())
            output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            assertTrue("Native screenshot should contain the rendered screen", output.length() > 4_000)
        } finally {
            bitmap.recycle()
        }
    }

    private fun renderManualViews(name: String, width: Int, dark: Boolean = false, fontScale: Float = 1f) {
        val surface = surface(manual(), widthDp = width, dark = dark, fontScale = fontScale, expanded = true)
        savePng(surface, "$name-initial")
        assertReadableLayout(surface)
        val scroll = surface.screen.findViewById<ScrollView>(R.id.setup_scroll)
        val bottom = scroll.getChildAt(0).height - scroll.height
        assertTrue("Expanded manual setup must expose content through scrolling", bottom > 0)
        scroll.scrollTo(0, bottom)
        assertEquals(bottom, scroll.scrollY)
        savePng(surface, "$name-scrolled")
        assertReadableLayout(surface)
    }

    @Test
    fun onboarding360HasReadableRequiredStepAndCollapsedOptionalControls() {
        val surface = surface(onboarding())
        savePng(surface, "onboarding-light-360")
        assertReadableLayout(surface)
        val text = visibleText(surface.screen)
        assertTrue(text.contains("دسترسی‌های لازم"))
        assertTrue(text.contains("اعلان‌های پرتال"))
        assertTrue(text.contains("الزامی"))
        assertFalse(text.contains("موقعیت دقیق"))
        assertEquals(View.GONE, surface.screen.findViewById<View>(R.id.setup_status_message).visibility)

        val darkSurface = this.surface(onboarding(), dark = true)
        savePng(darkSurface, "onboarding-dark-360")
        assertReadableLayout(darkSurface)
        assertEquals(text, visibleText(darkSurface.screen))
    }

    @Test
    fun expandedManual360RendersInitialAndScrolledViews() = renderManualViews("manual-light-360", 360)

    @Test
    fun expandedManualDark360RendersInitialAndScrolledViews() = renderManualViews("manual-dark-360", 360, dark = true)

    @Test
    fun compact320AtLargeFontDoesNotCropContentOrTouchTargets() = renderManualViews("manual-light-320-font150", 320, fontScale = 1.5f)

    @Test
    fun compact320AtDoubleFontDoesNotCropContentOrTouchTargets() = renderManualViews("manual-light-320-font200", 320, fontScale = 2f)

    @Test
    fun tablet600KeepsContentAndActionsWithinScreen() = renderManualViews("manual-light-600", 600)

    @Test
    fun expandingOptionalGroupDoesNotGrantAnythingAndActionsReportTheRightKeys() {
        val surface = surface(onboarding())
        val toggle = surface.screen.findViewById<AppCompatButton>(R.id.setup_optional_toggle)
        assertTrue(toggle.performClick())
        layout(surface)
        assertReadableLayout(surface)
        assertTrue(visibleText(surface.screen).contains("موقعیت دقیق"))
        assertNotSame(row(surface.screen, "notifications").parent, row(surface.screen, "fine_location").parent)
        assertTrue(surface.actions.isEmpty())

        assertTrue(rowAction(surface.screen, "fine_location").performClick())
        assertTrue(rowAction(surface.screen, "notifications").performClick())
        assertEquals(listOf("fine_location", "notifications"), surface.actions)
        assertEquals(0, surface.continuations.get())
        assertTrue(surface.screen.findViewById<AppCompatButton>(R.id.setup_primary_action).performClick())
        assertEquals(1, surface.continuations.get())
        assertEquals(listOf("fine_location", "notifications"), surface.actions)

        assertTrue(toggle.performClick())
        layout(surface)
        assertFalse(visibleText(surface.screen).contains("موقعیت دقیق"))
    }

    @Test
    fun requirementChangeMovesRowsOutOfOptionalGroupWithoutLosingTheirActions() {
        val initial = onboarding()
        val surface = surface(initial, expanded = true)
        val allRequired = initial.copy(rows = initial.rows.map { it.copy(required = true, requirementLabel = "الزامی") })
        surface.screen.render(allRequired)
        layout(surface)
        assertReadableLayout(surface)
        val requiredParent = row(surface.screen, "notifications").parent
        allRequired.rows.forEach { assertSame(requiredParent, row(surface.screen, it.key).parent) }
        assertFalse(visibleText(surface.screen).contains("اختیاری"))
        assertFalse(views(surface.screen).any { it.id == R.id.setup_optional_toggle })
        assertTrue(rowAction(surface.screen, "background_location").performClick())
        assertEquals(listOf("background_location"), surface.actions)
    }

    @Test
    fun grantRefreshUpdatesExistingRowsWithoutResettingScrollPosition() {
        val initial = manual()
        val surface = surface(initial, expanded = true)
        val scroll = surface.screen.findViewById<ScrollView>(R.id.setup_scroll)
        val oldRow = row(surface.screen, "fine_location")
        val scrollPosition = minOf(240, (scroll.getChildAt(0).height - scroll.height) / 2)
        assertTrue(scrollPosition > 0)
        scroll.scrollTo(0, scrollPosition)

        val updated = initial.copy(rows = initial.rows.map {
            if (it.key == "fine_location") it.copy(status = "فعال", tone = SetupTone.SUCCESS, actionable = false) else it
        })
        surface.screen.render(updated)
        layout(surface)

        assertSame(oldRow, row(surface.screen, "fine_location"))
        assertEquals(scrollPosition, scroll.scrollY)
        assertEquals(View.GONE, rowAction(surface.screen, "fine_location").visibility)
        assertTrue(views(oldRow).filterIsInstance<TextView>().any { it.text.toString() == "فعال" })
        assertReadableLayout(surface)
        assertTrue(surface.actions.isEmpty())
        assertEquals(0, surface.continuations.get())
    }
}
