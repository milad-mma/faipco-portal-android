package ir.faipco.portal

import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element

/** CI-safe tests: route/RTL checks without new Robolectric runtime downloads. */
class QuickAccessWidgetTest {
    private val ns = "http://schemas.android.com/apk/res/android"

    private fun source(path: String): File {
        val file = listOf(File(path), File("app/$path")).firstOrNull { it.isFile }
        assertNotNull("Missing file: $path", file)
        return file!!
    }

    private fun xml(path: String): Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        return factory.newDocumentBuilder().parse(source(path))
    }

    private fun Element.a(name: String): String = getAttributeNS(ns, name)

    @Test fun widgetReceiverDeclaredWithoutNewPermissions() {
        val manifest = xml("src/main/AndroidManifest.xml")
        val receivers = manifest.getElementsByTagName("receiver")
        val provider = (0 until receivers.length).map { receivers.item(it) as Element }
            .single { it.a("name") == ".QuickAccessWidget" }
        assertEquals("false", provider.a("exported"))
        assertTrue(provider.getElementsByTagName("action").let { items ->
            (0 until items.length).any { (items.item(it) as Element).a("name") == "android.appwidget.action.APPWIDGET_UPDATE" }
        })
        assertTrue(provider.getElementsByTagName("meta-data").let { items ->
            (0 until items.length).any {
                val e = items.item(it) as Element
                e.a("name") == "android.appwidget.provider" &&
                    e.a("resource") == "@xml/faipco_quick_access_widget_info"
            }
        })
    }

    @Test fun widgetMetadataUsesRealLayoutWithoutBackgroundPolling() {
        val info = xml("src/main/res/xml/faipco_quick_access_widget_info.xml").documentElement
        assertEquals("appwidget-provider", info.tagName)
        assertEquals("@layout/faipco_quick_access_widget_compact", info.a("initialLayout"))
        assertEquals("@drawable/widget_quick_access_preview", info.a("previewImage"))
        assertEquals("0", info.a("updatePeriodMillis"))
        assertEquals("home_screen", info.a("widgetCategory"))
        assertTrue(info.a("resizeMode").contains("horizontal"))
        assertTrue(info.a("resizeMode").contains("vertical"))
        source("src/main/res/drawable-nodpi/widget_quick_access_preview.png")
    }

    private val layouts = listOf(
        "src/main/res/layout/faipco_quick_access_widget.xml",
        "src/main/res/layout/faipco_quick_access_widget_compact.xml",
        "src/main/res/layout/faipco_quick_access_widget_wide.xml",
    )

    @Test fun everySizeHasExactlyTwoRowsOfTwoShortcuts() {
        for (path in layouts) {
            val layout = xml(path)
            assertEquals("rtl", layout.documentElement.a("layoutDirection"))
            for (rowId in listOf("top", "bottom")) {
                val rows = layout.getElementsByTagName("LinearLayout")
                val row = (0 until rows.length).map { rows.item(it) as Element }
                    .single { it.a("id") == "@+id/widget_grid_row_$rowId" }
                assertEquals("horizontal", row.a("orientation"))
                val tiles = (0 until row.childNodes.length).mapNotNull { row.childNodes.item(it) as? Element }
                    .filter { it.tagName == "RelativeLayout" }
                assertEquals("Two tiles in grid row $rowId ($path)", 2, tiles.size)
            }
        }
    }

    @Test fun everySizeKeepsTheFourButtonsAndRightAlignedPersianIcons() {
        for (path in layouts) {
            val layout = xml(path)
            for (name in listOf("dashboard", "requests", "notices", "profile")) {
                val row = layout.getElementsByTagName("RelativeLayout")
                val relative = (0 until row.length).map { row.item(it) as Element }
                    .single { it.a("id") == "@+id/widget_${name}_row" }
                assertEquals("rtl", relative.a("layoutDirection"))
                assertEquals("@drawable/widget_quick_link_background", relative.a("background"))
                assertEquals("true", relative.a("clickable"))
                val icon = relative.getElementsByTagName("ImageView").item(0) as Element
                val label = relative.getElementsByTagName("TextView").item(0) as Element
                assertEquals("true", icon.a("layout_alignParentRight"))
                assertEquals("@id/widget_${name}_icon", label.a("layout_toLeftOf"))
                assertEquals("rtl", label.a("textDirection"))
                assertEquals("@string/shortcut_${name}_long", label.a("text"))
            }
            val allIcons = layout.getElementsByTagName("ImageView")
            assertTrue((0 until allIcons.length).any {
                (allIcons.item(it) as Element).a("src") == "@mipmap/ic_launcher"
            })
        }
    }

    @Test fun widgetLayoutsOnlyUseRemoteViewsSupportedClasses() {
        val supported = setOf(
            "LinearLayout", "RelativeLayout", "FrameLayout", "GridLayout",
            "TextView", "ImageView", "Button", "ImageButton", "ProgressBar",
            "TextClock", "Chronometer", "AnalogClock", "ViewFlipper",
            "ListView", "GridView", "StackView", "AdapterViewFlipper",
        )
        for (path in layouts) {
            val elements = xml(path).getElementsByTagName("*")
            for (i in 0 until elements.length) {
                val element = elements.item(i) as Element
                assertTrue("Unsupported RemoteViews tag <${element.tagName}> in $path", element.tagName in supported)
            }
        }
    }

    @Test fun buttonHasNativeRippleFeedbackAndLongPersianBrandName() {
        assertEquals("ripple", xml("src/main/res/drawable/widget_quick_link_background.xml").documentElement.tagName)
        assertEquals("shape", xml("src/main/res/drawable/widget_quick_link_base.xml").documentElement.tagName)
        val names = xml("src/main/res/values/strings.xml")
        val strings = names.getElementsByTagName("string")
        val title = (0 until strings.length).map { strings.item(it) as Element }
            .single { it.getAttribute("name") == "widget_header_title" }
        assertEquals("سامانه مدیریت پرسنل فایپکو", title.textContent)
    }

    @Test fun responsiveLayoutsSelectWideWhenLandscapeIsShort() {
        assertEquals(R.layout.faipco_quick_access_widget_wide, WidgetSizePolicy.layout(465f, 120f))
        assertEquals(R.layout.faipco_quick_access_widget_compact, WidgetSizePolicy.layout(250f, 140f))
        assertEquals(R.layout.faipco_quick_access_widget, WidgetSizePolicy.layout(320f, 220f))
    }

    @Test fun widgetUsesExactSameFourPortalRoutesAsExistingLongPressShortcuts() {
        val expected = listOf("/my-dashboard", "/requests", "/notices", "/profile")
        val links = WidgetDestinations.links
        assertEquals(expected, links.map { it.path })
        assertEquals(4, links.map { it.rowId }.toSet().size)
        assertEquals(4, links.map { it.requestCode }.toSet().size)
        val shortcuts = xml("src/main/res/xml/shortcuts.xml")
        val intents = shortcuts.getElementsByTagName("intent")
        val shortcutUrls = (0 until intents.length).map { (intents.item(it) as Element).a("data") }
        assertEquals(expected.map { "https://portal.faipco.ir$it" }, shortcutUrls)
        // Existing TWA links are not bypassed or routed to external Chrome intents.
        val code = source("src/main/java/ir/faipco/portal/QuickAccessWidget.kt").readText()
        assertTrue(code.contains("Intent(context, EntryActivity::class.java)"))
        assertTrue(code.contains("PendingIntent.FLAG_IMMUTABLE"))
        assertTrue(code.contains("setOnClickPendingIntent(link.rowId"))
    }
}
