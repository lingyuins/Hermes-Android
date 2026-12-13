package com.xiaoxing.app

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TermuxLaunchTest {
    @Test fun privateExecutableCanCheckBundledLauncherSyntax() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val launcher = context.assets.open("termux-hermes.sh").use { it.readBytes() }
        val checker = File.createTempFile("termux-check", ".sh", context.cacheDir)
        try {
            // 直接执行私有目录中的文件，使用设备 Shell 解析 APK 脚本，无需安装 ARM64 运行时。
            checker.writeText("#!/system/bin/sh\nexec /system/bin/sh -n\n")
            assertTrue(checker.setExecutable(true, true))
            val process = ProcessBuilder(checker.absolutePath).redirectErrorStream(true).start()
            process.outputStream.use { it.write(launcher) }
            val output = process.inputStream.bufferedReader().use { it.readText() }
            assertEquals(output, 0, process.waitFor())
        } finally {
            checker.delete()
        }
    }
}
