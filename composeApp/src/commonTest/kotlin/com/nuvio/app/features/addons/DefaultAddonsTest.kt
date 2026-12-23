package com.nuvio.app.features.addons

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DefaultAddonsTest {
    @Test
    fun starterAddonsAreUniqueHttpsManifestUrls() {
        assertTrue(DefaultStarterAddonUrls.isNotEmpty())
        assertEquals(DefaultStarterAddonUrls.size, DefaultStarterAddonUrls.distinct().size)
        DefaultStarterAddonUrls.forEach { url ->
            assertTrue(url.startsWith("https://"), "Expected https URL: $url")
            assertTrue(url.endsWith("/manifest.json"), "Expected manifest.json suffix: $url")
        }
        assertTrue(DefaultStarterAddonUrls.any { it.contains("v3-cinemeta.strem.io") })
        assertTrue(DefaultStarterAddonUrls.any { it.contains("opensubtitles-v3.strem.io") })
    }
}
