package com.hazukieq.hkrime.data

import java.io.File
import java.io.IOException

/** Upgrade an unmodified bundled manifest, never overwrite a local fork or downgrade it. */
internal object MigrationManifest {
    @Synchronized
    fun install(target: File, bundled: ByteArray) {
        val directory = requireNotNull(target.parentFile)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create $directory")
        if (target.exists()) {
            if (target.length() >= bundled.size) return
            val previous = target.readBytes()
            // A prefix alone may be a local edit or a truncated file. Only
            // accept a complete previous release ending at a version boundary.
            val next = "  - version: ".toByteArray()
            if (previous.isNotEmpty() &&
                (previous.size + next.size > bundled.size ||
                    previous.last() != '\n'.code.toByte() ||
                    !bundled.copyOfRange(0, previous.size).contentEquals(previous) ||
                    !bundled.copyOfRange(previous.size, previous.size + next.size).contentEquals(next))
            ) return
        }
        val temp = File.createTempFile("migration-", ".tmp", directory)
        try {
            temp.outputStream().use {
                it.write(bundled)
                it.fd.sync()
            }
            if (!temp.renameTo(target)) throw IOException("Cannot replace $target")
        } finally {
            if (temp.exists()) temp.delete()
        }
    }
}
