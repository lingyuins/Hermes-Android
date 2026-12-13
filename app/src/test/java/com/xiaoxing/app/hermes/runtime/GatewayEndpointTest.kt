package com.xiaoxing.app.hermes.runtime

import org.junit.Assert.*
import org.junit.Test

class GatewayEndpointTest {
    @Test
    fun envCarriesMarkerAndTokenNotInArgv() {
        val env = GatewayEndpoint.env("tok1234567890123", "marker-x")
        assertFalse(env.containsKey("HERMES_ALLOW_ROOT_GATEWAY"))
        assertEquals("marker-x", env[GatewayEndpoint.MARKER_ENV])
        assertEquals("tok1234567890123", env["API_SERVER_KEY"])
    }

    @Test
    fun ownsProcessMatchesExactMarkerEntry() {
        val sep = '\u0000'
        val environ = "A=1${sep}${GatewayEndpoint.MARKER_ENV}=marker-x${sep}B=2".toByteArray()
        assertTrue(GatewayEndpoint.ownsProcess(1, "marker-x") { environ })
        assertFalse(GatewayEndpoint.ownsProcess(1, "other") { environ })
        assertFalse(GatewayEndpoint.ownsProcess(1, "marker-x") { null })
    }

    @Test
    fun healthyRequires200() {
        assertTrue(GatewayEndpoint.healthy { 200 })
        assertFalse(GatewayEndpoint.healthy { 401 })
        assertFalse(GatewayEndpoint.healthy { throw java.io.IOException() })
    }
}
