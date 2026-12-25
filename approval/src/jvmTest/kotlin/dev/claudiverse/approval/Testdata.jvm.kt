package dev.claudiverse.approval

import java.io.File

internal actual fun testdata(name: String): ByteArray = File(System.getenv("APPROVAL_TESTDATA"), name).readBytes()
