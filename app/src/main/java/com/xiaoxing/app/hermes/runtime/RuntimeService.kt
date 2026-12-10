package com.xiaoxing.app.hermes.runtime

import java.io.File

class RuntimeService(private val baseDir: File) {
    var running = false
        private set
    var port = 8642
        private set
    var host = "127.0.0.1"
        private set

    fun start(portCheck: (Int) -> Boolean = { false }) {
        RuntimeProcessOwnership.checkPort(port, portCheck)
        running = true
    }

    fun stop() {
        running = false
    }
}
