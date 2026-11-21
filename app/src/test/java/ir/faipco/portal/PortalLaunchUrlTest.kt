package ir.faipco.portal

import org.junit.Assert.assertEquals
import org.junit.Test

class PortalLaunchUrlTest {
    private val portal = "https://portal.faipco.ir"
    private val nonce = "Generated_native_link_nonce_12345"
    private val root = "$portal/?source=android-app#link=$nonce"

    @Test
    fun disabledNativeIntegrationUsesTrustedPortalWithoutNonceOrEmptyFragment() {
        assertEquals("$portal/?source=android-app", PortalLaunchUrl.build(null, portal, null))
        assertEquals(
            "$portal/profile?tab=account&source=android-app",
            PortalLaunchUrl.build("$portal/profile?tab=account&source=external#link=old&li%6ek=other", portal, null),
        )
        assertEquals(
            "$portal/?source=android-app",
            PortalLaunchUrl.build("https://untrusted.example/path#link=caller", portal, null),
        )
    }

    @Test
    fun disabledNativeIntegrationPreservesUnrelatedFragmentWithoutPromotingQuestionMarkKey() {
        assertEquals(
            "$portal/requests?source=android-app#tab=leave&label=a%2Bb+two",
            PortalLaunchUrl.build("$portal/requests#?link=caller&tab=leave&%6cink=other&label=a%2Bb+two", portal, null),
        )
        listOf("#&?link=unrelated", "#link=caller&?link=unrelated", "#??link=unrelated").forEach {
            assertEquals(
                "$portal/?source=android-app#&?link=unrelated",
                PortalLaunchUrl.build("$portal/$it", portal, null),
            )
        }
    }

    @Test
    fun missingIncomingUrlUsesPortalRoot() {
        assertEquals(root, PortalLaunchUrl.build(null, portal, nonce))
        assertEquals(root, PortalLaunchUrl.build("", portal, nonce))
    }

    @Test
    fun normalPortalLaunchAddsAppMarkerAndNonce() {
        assertEquals(root, PortalLaunchUrl.build("$portal/", portal, nonce))
        assertEquals(root, PortalLaunchUrl.build(portal, "$portal/", nonce))
    }

    @Test
    fun trustedDeepLinkKeepsPathAndEncodedQueryValues() {
        assertEquals(
            "$portal/notices/42?name=a%2Bb+two&next=%2Fmy-dashboard&empty=&flag&source=android-app#link=$nonce",
            PortalLaunchUrl.build(
                "$portal/notices/42?name=a%2Bb+two&next=%2Fmy-dashboard&empty=&flag",
                portal,
                nonce,
            ),
        )
    }

    @Test
    fun anchorFragmentAlsoReceivesNonce() {
        assertEquals(
            "$portal/my-dashboard?source=android-app#link=$nonce&attendance",
            PortalLaunchUrl.build("$portal/my-dashboard#attendance", portal, nonce),
        )
    }

    @Test
    fun queryStyleFragmentPreservesOtherEncodedValues() {
        assertEquals(
            "$portal/requests?source=android-app#link=$nonce&tab=leave&label=a%2Bb+two",
            PortalLaunchUrl.build("$portal/requests#tab=leave&label=a%2Bb+two", portal, nonce),
        )
    }

    @Test
    fun allSuppliedSourceMarkersAreReplacedIncludingEncodedKeys() {
        assertEquals(
            "$portal/?q=source%3Dexternal&flag&source=android-app#link=$nonce",
            PortalLaunchUrl.build(
                "$portal/?source=external&sour%63e=android-app&q=source%3Dexternal&%73ource&flag",
                portal,
                nonce,
            ),
        )
    }

    @Test
    fun allSuppliedLinkNoncesAreReplacedIncludingEncodedKeys() {
        assertEquals(
            "$portal/?source=android-app#link=$nonce&section=history&label=link%3Dtext",
            PortalLaunchUrl.build(
                "$portal/#link=attacker&section=history&li%6ek=stale&%6cink&label=link%3Dtext",
                portal,
                nonce,
            ),
        )
    }

    @Test
    fun leadingQuestionMarkUsesUrlSearchParamsKeySemantics() {
        assertEquals(
            "$portal/?source=android-app#link=$nonce&tab=leave",
            PortalLaunchUrl.build("$portal/#?link=attacker_nonce_1234&tab=leave", portal, nonce),
        )
    }

    @Test
    fun leadingQuestionMarkCannotHideEncodedLinkKey() {
        assertEquals(
            "$portal/?source=android-app#link=$nonce&label=a%2Bb+two",
            PortalLaunchUrl.build("$portal/#?%6cink=attacker_nonce_1234&label=a%2Bb+two", portal, nonce),
        )
    }

    @Test
    fun onlyOneLeadingQuestionMarkIsStripped() {
        assertEquals(
            "$portal/?source=android-app#link=$nonce&?link=unrelated_value&tab=leave",
            PortalLaunchUrl.build("$portal/#??link=unrelated_value&tab=leave", portal, nonce),
        )
    }

    @Test
    fun filteringCannotPromoteQuestionMarkKeyToNativeLink() {
        listOf(
            "$portal/#&?link=unrelated_value",
            "$portal/#link=attacker_nonce_1234&?link=unrelated_value",
            "$portal/#?link=attacker_nonce_1234&?link=unrelated_value",
        ).forEach { incoming ->
            assertEquals(
                incoming,
                "$portal/?source=android-app#link=$nonce&?link=unrelated_value",
                PortalLaunchUrl.build(incoming, portal, nonce),
            )
        }
    }

    @Test
    fun queryStyleFragmentWithLeadingQuestionMarkPreservesOtherFields() {
        assertEquals(
            "$portal/requests?source=android-app#link=$nonce&tab=leave&label=a%2Bb+two",
            PortalLaunchUrl.build(
                "$portal/requests#?tab=leave&label=a%2Bb+two&li%6ek=stale",
                portal,
                nonce,
            ),
        )
    }

    @Test
    fun defaultHttpsPortAndHostCasingAreSameOrigin() {
        assertEquals(
            "$portal/profile?source=android-app#link=$nonce",
            PortalLaunchUrl.build("HTTPS://PORTAL.FAIPCO.IR:443/profile", portal, nonce),
        )
        assertEquals(root, PortalLaunchUrl.build(portal, "$portal:443", nonce))
    }

    @Test
    fun externalOrConfusableHostFallsBackWithoutForwardingNonce() {
        listOf(
            "https://example.com/path?q=secret#link=attacker",
            "https://portal.faipco.ir.example.com/path",
            "https://www.portal.faipco.ir/path",
            "https://portal.faipco.ir./path",
            "https://portal%2efaipco.ir/path",
            "https://pоrtal.faipco.ir/path", // Cyrillic o, not the configured ASCII host.
        ).forEach { incoming ->
            assertEquals(incoming, root, PortalLaunchUrl.build(incoming, portal, nonce))
        }
    }

    @Test
    fun credentialsAreRejectedEvenWhenHostMatches() {
        listOf(
            "https://username:password@portal.faipco.ir/path",
            "https://example.com@portal.faipco.ir/path",
            "https://portal.faipco.ir@example.com/path",
            "https://@portal.faipco.ir/path",
        ).forEach { incoming ->
            assertEquals(incoming, root, PortalLaunchUrl.build(incoming, portal, nonce))
        }
    }

    @Test
    fun unexpectedPortIsRejected() {
        listOf("$portal:8443/path", "$portal:80/path", "$portal:0/path", "$portal:65536/path").forEach { incoming ->
            assertEquals(incoming, root, PortalLaunchUrl.build(incoming, portal, nonce))
        }
    }

    @Test
    fun nonDefaultConfiguredPortRequiresAnExactMatch() {
        val configured = "$portal:8443"
        assertEquals(
            "$configured/path?source=android-app#link=$nonce",
            PortalLaunchUrl.build("$configured/path", configured, nonce),
        )
        assertEquals(
            "$configured/?source=android-app#link=$nonce",
            PortalLaunchUrl.build("$portal/path", configured, nonce),
        )
    }

    @Test
    fun nonHttpsRelativeAndOpaqueUrlsAreRejected() {
        listOf(
            "http://portal.faipco.ir/path",
            "javascript:alert(1)",
            "data:text/html,hello",
            "file:///etc/passwd",
            "//portal.faipco.ir/path",
            "/profile",
            "https:portal.faipco.ir/path",
        ).forEach { incoming ->
            assertEquals(incoming, root, PortalLaunchUrl.build(incoming, portal, nonce))
        }
    }

    @Test
    fun malformedUrlsFallBackToPortalRoot() {
        listOf(
            "$portal/bad path",
            "$portal/path?source=%ZZ",
            "$portal/path#bad%",
            "https://[broken/path",
            "https://portal.faipco.ir\\@example.com/path",
            " $portal/path",
            "$portal/path\n",
        ).forEach { incoming ->
            assertEquals(incoming, root, PortalLaunchUrl.build(incoming, portal, nonce))
        }
    }

    @Test
    fun nestedUrlValueCannotChangeDestinationOrigin() {
        assertEquals(
            "$portal/redirect?next=https%3A%2F%2Fexample.com%2F&source=android-app#link=$nonce",
            PortalLaunchUrl.build("$portal/redirect?next=https%3A%2F%2Fexample.com%2F", portal, nonce),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidNativeNonceIsRejected() {
        PortalLaunchUrl.build(portal, portal, "native-nonce&link=attacker")
    }

    @Test(expected = IllegalArgumentException::class)
    fun insecurePortalConfigurationIsRejected() {
        PortalLaunchUrl.build(null, "http://portal.faipco.ir", nonce)
    }
}
