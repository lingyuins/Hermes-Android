package com.xiaoxing.app.hermes.runtime

import org.junit.Assert.*
import org.junit.Test

class RuntimeInstallerTest {
    @Test
    fun rejectsInsufficientSpace() {
        assertThrows(RuntimeInstaller.InsufficientSpace::class.java) {
            RuntimeInstaller.requireSpace(1000L, 500L)
        }
    }
}
