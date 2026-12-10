package com.xiaoxing.app.hermes.runtime

object RuntimeProcessOwnership {
    class PortInUse(val port: Int) : IllegalStateException("port $port is in use")

    fun owns(pid: Int, marker: String, readEnv: (Int, String) -> Boolean): Boolean {
        return readEnv(pid, "XIAOXING_HERMES_GATEWAY_ID")
    }

    fun stop(pid: Int, marker: String, readEnv: (Int, String) -> Boolean): Boolean {
        return owns(pid, marker, readEnv)
    }

    fun checkPort(port: Int, isListening: (Int) -> Boolean) {
        if (isListening(port)) throw PortInUse(port)
    }
}
