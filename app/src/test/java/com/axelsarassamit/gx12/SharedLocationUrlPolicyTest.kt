package com.axelsarassamit.gx12

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SharedLocationUrlPolicyTest {
    @Test fun acceptsOnlyExpectedGoogleMapsHostsAndPaths() {
        assertNotNull(SharedLocationUrlPolicy.parseAllowedUrl("https://maps.app.goo.gl/abc"))
        assertNotNull(SharedLocationUrlPolicy.parseAllowedUrl("https://maps.google.com/maps?q=Bangkok"))
        assertNotNull(SharedLocationUrlPolicy.parseAllowedUrl("https://www.google.com/maps/place/Bangkok"))
        assertNotNull(SharedLocationUrlPolicy.parseAllowedUrl("https://goo.gl/maps/abc"))
    }

    @Test fun rejectsParserDifferentialsAndLookalikeMapPaths() {
        listOf(
            "https://evil\\@maps.google.com/maps",
            "https://user@maps.google.com/maps",
            "https://maps.google.com/maps-evil",
            "https://maps.google.com:444/maps",
            "http://maps.google.com/maps",
            "https://maps.google.com.evil.example/maps",
        ).forEach { assertNull(it, SharedLocationUrlPolicy.parseAllowedUrl(it)) }
    }
}
