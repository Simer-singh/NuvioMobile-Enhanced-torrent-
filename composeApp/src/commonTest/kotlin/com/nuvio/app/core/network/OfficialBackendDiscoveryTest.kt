package com.nuvio.app.core.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OfficialBackendDiscoveryTest {
    @Test
    fun parseOfficialMarksConfigurationAsNonCustomAndValidatesFields() {
        val sampleJson = """
            {
              "version": 1,
              "service": "nuvio",
              "self_hosted": true,
              "backend_url": "https://api.nuvio.tv/",
              "publishable_key": "public-anon-test-key",
              "capabilities": {
                "email_password_auth": true,
                "tv_login": true,
                "watch_party": true
              }
            }
        """.trimIndent()

        val config = ServerDiscoveryPolicy.parseOfficial(
            discoveryUrl = ServerDiscoveryPolicy.officialDiscoveryUrl,
            document = sampleJson,
        )

        assertFalse(config.isCustom)
        assertEquals("https://api.nuvio.tv", config.backendUrl)
        assertEquals("public-anon-test-key", config.publishableKey)
        assertTrue(config.capabilities.emailPasswordAuth)
        assertTrue(config.capabilities.tvLogin)
        assertTrue(config.capabilities.watchParty)
        assertEquals("https://api.nuvio.tv/.well-known/nuvio", config.discoveryUrl)
    }
}
