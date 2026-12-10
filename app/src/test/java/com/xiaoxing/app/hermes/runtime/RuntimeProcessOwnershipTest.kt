package com.xiaoxing.app.hermes.runtime

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RuntimeProcessOwnershipTest {
    @Test
    fun identifiesOwnedProcessByMarker() {
        val pid = 12345
        val marker = "xiaoxing-hermes-$pid"
        assertTrue(RuntimeProcessOwnership.owns(pid, marker) { _, key -> key == "XIAOXING_HERMES_GATEWAY_ID" && marker == "xiaoxing-hermes-12345" })
        assertFalse(RuntimeProcessOwnership.owns(pid, marker) { _, key -> key == "XIAOXING_HERMES_GATEWAY_ID" && marker != "xiaoxing-hermes-12345" })
    }

    @Test
    fun refusesToStopUnknownProcess() {
        val pid = 99999
        assertFalse(RuntimeProcessOwnership.stop(pid, "xiaoxing-hermes-99999") { _, _ -> false })
    }

    @Test
    fun rejectsPortInUse() {
        val port = 8642
        assertThrows(RuntimeProcessOwnership.PortInUse::class.java) {
            RuntimeProcessOwnership.checkPort(port) { true }
        }
    }
}
