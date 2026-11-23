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
        assertEquals("@layout/faipco_quick_access_widget", info.a("initialLayout"))
        assertEquals("@drawable/widget_quick_access_preview", info.a("previewImage"))
        assertEquals("0", info.a("updatePeriodMillis"))
        assertEquals("home_screen", info.a("widgetCategory"))
        assertTrue(info.a("resizeMode").contains("horizontal"))
        assertTrue(info.a("resizeMode").contains("vertical"))
        source("src/main/res/drawable-nodpi/widget_quick_access_preview.png")
    }

    @Test fun iconsArePhysicallyRightAndPersianTextRightAlignedEvenOnEnglishPhones() {
        val layout = xml("src/main/res/layout/faipco_quick_access_widget.xml")
        assertEquals("rtl", layout.documentElement.a("layoutDirection"))
        for (name in listOf("dashboard", "requests", "notices", "profile")) {
            val rowId = "@+id/widget_${name}_row"
            val row = layout.getElementsByTagName("RelativeLayout")
            val relative = (0 until row.length).map { row.item(it) as Element }
                .single { it.a("id") == rowId }
            assertEquals("rtl", relative.a("layoutDirection"))
            val icon = relative.getElementsByTagName("ImageView").item(0) as Element
            val label = relative.getElementsByTagName("TextView").item(0) as Element
            assertEquals("true", icon.a("layout_alignParentRight"))
            assertEquals("@id/widget_${name}_icon", label.a("layout_toLeftOf"))
            assertEquals("rtl", label.a("textDirection"))
            assertTrue(label.a("gravity").contains("right"))
            assertEquals("@string/shortcut_${name}_long", label.a("text"))
        }
        val headerIcon = layout.getElementsByTagName("ImageView").item(0) as Element
        assertEquals("@mipmap/ic_launcher", headerIcon.a("src"))
        assertEquals("true", headerIcon.a("layout_alignParentRight"))
    }


    @Test fun widgetLayoutOnlyUsesRemoteViewsSupportedClasses() {
        // A normal Android layout accepts <View>, but a launcher inflates widgets
        // through RemoteViews, which explicitly rejects android.view.View.
        // This regression check prevents a widget that compiles but says
        // "Can't load widget" when installed on the home screen.
        val supported = setOf(
            "LinearLayout", "RelativeLayout", "FrameLayout", "GridLayout",
            "TextView", "ImageView", "Button", "ImageButton", "ProgressBar",
            "TextClock", "Chronometer", "AnalogClock", "ViewFlipper",
            "ListView", "GridView", "StackView", "AdapterViewFlipper",
        )
        val layout = xml("src/main/res/layout/faipco_quick_access_widget.xml")
        val elements = layout.getElementsByTagName("*")
        for (i in 0 until elements.length) {
            val element = elements.item(i) as Element
            assertTrue(
                "Unsupported RemoteViews tag <${element.tagName}> in widget layout",
                element.tagName in supported,
            )
        }
        assertEquals(1, layout.getElementsByTagName("TextView").let { nodes ->
            (0 until nodes.length).count {
                (nodes.item(it) as Element).a("id") == "@+id/widget_divider"
            }
        })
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
