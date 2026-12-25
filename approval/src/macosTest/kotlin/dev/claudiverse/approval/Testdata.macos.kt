@file:OptIn(ExperimentalForeignApi::class)

package dev.claudiverse.approval

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.refTo
import kotlinx.cinterop.toKString
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.getenv

internal actual fun testdata(name: String): ByteArray {
    val path = "${getenv("APPROVAL_TESTDATA")!!.toKString()}/$name"
    val file = fopen(path, "rb") ?: error("cannot open $path")
    try {
        var all = ByteArray(0)
        val part = ByteArray(1 shl 16)
        while (true) {
            val n = fread(part.refTo(0), 1u, part.size.toULong(), file).toInt()
            if (n == 0) return all
            all += part.copyOf(n)
        }
    } finally {
        fclose(file)
    }
}
