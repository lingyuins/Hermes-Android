package com.xiaoxing.app.hermes.runtime

import java.io.File
import java.io.InputStream

/** Extract and validate a release-built guest rootfs before it can become active. */
object RuntimeRootfsInstaller {
    fun extract(input: InputStream, destination: File) {
        check(destination.mkdirs() || destination.isDirectory) { "cannot create rootfs staging directory" }
        ArchiveSupport.untar(input, destination, ArchiveSupport.Wrapper.GZIP)
        validate(destination)
    }

    fun validate(rootfs: File) {
        require(rootfs.isDirectory) { "prebuilt rootfs is missing" }
        require(File(rootfs, "bin/bash").isFile) { "prebuilt rootfs has no guest shell" }
        require(File(rootfs, "opt/tools/bin/uv").canExecute()) { "prebuilt rootfs has no executable uv" }
        require(File(rootfs, "opt/hermes/pyproject.toml").isFile) { "prebuilt rootfs has no pinned Hermes source" }
        require(File(rootfs, "opt/hermes/.venv/bin/hermes").canExecute()) {
            "prebuilt rootfs has no installed Hermes command"
        }
    }
}
