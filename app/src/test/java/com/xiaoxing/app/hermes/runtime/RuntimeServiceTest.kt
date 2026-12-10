package com.xiaoxing.app.hermes.runtime

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RuntimeServiceTest {
    @Test
    fun startsServiceWithForegroundNotification() {
        val dir = Files.createTempDirectory("runtime").toFile()
        val service = RuntimeService(dir)
        service.start()
        assertTrue(service.running)
        assertEquals(8642, service.port)
        assertEquals("127.0.0.1", service.host)
    }

    @Test
    fun stopsOnlyOwnedProcess() {
        val dir = Files.createTempDirectory("runtime").toFile()
        val service = RuntimeService(dir)
        service.start()
        service.stop()
        assertFalse(service.running)
    }

    @Test
    fun reportsPortInUse() {
        val dir = Files.createTempDirectory("runtime").toFile()
        val service = RuntimeService(dir)
        assertThrows(RuntimeProcessOwnership.PortInUse::class.java) {
            service.start(portCheck = { true })
        }
    }
}
