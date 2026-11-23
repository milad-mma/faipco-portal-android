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

/** Validate launcher shortcuts against the production portal routes without an emulator. */
class AppShortcutsTest {
    private val androidNamespace = "http://schemas.android.com/apk/res/android"
    private val portal = "https://portal.faipco.ir"
    private val routes = linkedMapOf(
        "my_dashboard" to "/my-dashboard",
        "request_inbox" to "/requests",
        "notices" to "/notices",
        "user_profile" to "/profile",
    )

    private fun source(relative: String): File {
        val candidates = listOf(File(relative), File("app/$relative"))
        val file = candidates.firstOrNull { it.isFile }
        assertNotNull("Missing Android source file: $relative", file)
        return file!!
    }

    private fun parse(relative: String): Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        return factory.newDocumentBuilder().parse(source(relative))
    }

    private fun Element.android(name: String): String = getAttributeNS(androidNamespace, name)

    @Test
    fun launcherActivityRegistersStaticShortcuts() {
        val manifest = parse("src/main/AndroidManifest.xml")
        val activities = manifest.getElementsByTagName("activity")
        var found = false
        for (index in 0 until activities.length) {
            val activity = activities.item(index) as Element
            if (activity.android("name") != ".EntryActivity") continue
            assertEquals("true", activity.android("exported"))
            val metadata = activity.getElementsByTagName("meta-data")
            for (i in 0 until metadata.length) {
                val entry = metadata.item(i) as Element
                if (entry.android("name") == "android.app.shortcuts") {
                    assertEquals("@xml/shortcuts", entry.android("resource"))
                    found = true
                }
            }
        }
        assertTrue("Static shortcuts must be declared on EntryActivity", found)
    }

    @Test
    fun shortcutsTargetValidatedNativeEntryAndCorrectPortalRoutes() {
        val document = parse("src/main/res/xml/shortcuts.xml")
        assertEquals("shortcuts", document.documentElement.tagName)
        val nodes = document.getElementsByTagName("shortcut")
        assertEquals("Four requested shortcuts only", 4, nodes.length)
        val ids = linkedSetOf<String>()
        val allStrings = parse("src/main/res/values/strings.xml").getElementsByTagName("string")
        val labels = (0 until allStrings.length).associate { i ->
            val entry = allStrings.item(i) as Element
            entry.getAttribute("name") to entry.textContent.trim()
        }
        for (index in 0 until nodes.length) {
            val shortcut = nodes.item(index) as Element
            val id = shortcut.android("shortcutId")
            assertTrue("Unexpected shortcut ID: $id", routes.containsKey(id))
            assertTrue("Duplicate shortcut ID: $id", ids.add(id))
            assertEquals("true", shortcut.android("enabled"))
            val iconRef = shortcut.android("icon")
            assertTrue(iconRef.startsWith("@drawable/ic_shortcut_"))
            source("src/main/res/drawable/${iconRef.removePrefix("@drawable/")}.xml")
            for (attribute in listOf("shortcutShortLabel", "shortcutLongLabel")) {
                val ref = shortcut.android(attribute)
                assertTrue("Missing string resource: $ref", ref.startsWith("@string/"))
                assertTrue("Empty shortcut label: $ref", !labels[ref.removePrefix("@string/")].isNullOrBlank())
            }
            val intents = shortcut.getElementsByTagName("intent")
            assertEquals(1, intents.length)
            val intent = intents.item(0) as Element
            assertEquals("android.intent.action.VIEW", intent.android("action"))
            assertEquals("ir.faipco.portal", intent.android("targetPackage"))
            assertEquals("ir.faipco.portal.EntryActivity", intent.android("targetClass"))
            val url = portal + routes.getValue(id)
            assertEquals(url, intent.android("data"))
            assertEquals("$url?source=android-app", PortalLaunchUrl.build(url, portal, null))
            val nonce = "Generated_native_link_nonce_12345"
            assertEquals("$url?source=android-app#link=$nonce", PortalLaunchUrl.build(url, portal, nonce))
        }
        assertEquals(routes.keys, ids)
    }
}
