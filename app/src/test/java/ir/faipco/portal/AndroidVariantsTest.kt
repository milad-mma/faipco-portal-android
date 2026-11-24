package ir.faipco.portal

import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** Checks that release and test apps can coexist and never deep-link into each other's origin. */
class AndroidVariantsTest {
    private val ns = "http://schemas.android.com/apk/res/android"
    private fun source(path: String): File = listOf(File(path), File("app/$path")).first { it.isFile }
    private fun Element.attr(name: String) = getAttributeNS(ns, name)
    private val routes = listOf("/my-dashboard", "/requests", "/notices", "/profile")

    @Test fun stagingShortcutsAlwaysTargetTestPackageAndHost() {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val doc = factory.newDocumentBuilder().parse(source("src/staging/res/xml/shortcuts.xml"))
        val nodes = doc.getElementsByTagName("intent")
        assertEquals(4, nodes.length)
        for (i in 0 until nodes.length) {
            val intent = nodes.item(i) as Element
            assertEquals("ir.faipco.portal.test", intent.attr("targetPackage"))
            assertEquals("ir.faipco.portal.EntryActivity", intent.attr("targetClass"))
            assertEquals("https://portal-test.faipco.ir" + routes[i], intent.attr("data"))
        }
    }

    @Test fun gradleDeclaresBothPackageIdsAndUnmixedHosts() {
        val gradle = source("build.gradle.kts").readText()
        assertTrue(gradle.contains("applicationId = \"ir.faipco.portal\""))
        assertTrue(gradle.contains("applicationIdSuffix = \".test\""))
        assertTrue(gradle.contains("val host = \"portal.faipco.ir\""))
        assertTrue(gradle.contains("val host = \"portal-test.faipco.ir\""))
        val manifest = source("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("\${applicationId}.fileprovider"))
        assertTrue(manifest.contains("\${setupScheme}"))
    }

    @Test fun currentBuildConfigOriginIsUsedInPortalNavigation() {
        val expectedHost = if (BuildConfig.APPLICATION_ID.endsWith(".test")) "portal-test.faipco.ir" else "portal.faipco.ir"
        assertEquals("https://$expectedHost", BuildConfig.PORTAL_URL)
        for (route in routes) {
            assertEquals("${BuildConfig.PORTAL_URL}$route?source=android-app",
                PortalLaunchUrl.build(BuildConfig.PORTAL_URL + route, BuildConfig.PORTAL_URL, null))
        }
    }
}
