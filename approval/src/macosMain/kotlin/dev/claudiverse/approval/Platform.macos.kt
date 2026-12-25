@file:OptIn(ExperimentalForeignApi::class)

package dev.claudiverse.approval

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.ptr
import kotlinx.cinterop.refTo
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Security.SecKeyCreateWithData
import platform.Security.SecKeyRef
import platform.Security.SecKeyVerifySignature
import platform.Security.kSecAttrKeyClass
import platform.Security.kSecAttrKeyClassPublic
import platform.Security.kSecAttrKeyType
import platform.Security.kSecAttrKeyTypeECSECPrimeRandom
import platform.Security.kSecKeyAlgorithmECDSASignatureMessageX962SHA256

internal actual fun platformSha256(bytes: ByteArray): ByteArray {
    val out = UByteArray(CC_SHA256_DIGEST_LENGTH)
    // An empty array has no first element to point at.
    val input = if (bytes.isEmpty()) ByteArray(1) else bytes
    CC_SHA256(input.refTo(0), bytes.size.toUInt(), out.refTo(0))
    return out.asByteArray()
}

internal actual fun platformVerify(key: PublicKey, message: ByteArray, signature: ByteArray): Boolean =
    withSecKey(key) { secKey ->
        withData(message) { m ->
            withData(signature) { s ->
                // No error object: any failure, of whatever kind, is "not signed".
                SecKeyVerifySignature(secKey, kSecKeyAlgorithmECDSASignatureMessageX962SHA256, m, s, null)
            }
        }
    } ?: false

/** Apple makes no key from a point that is off the curve. */
internal actual fun isOnP256(key: PublicKey): Boolean = withSecKey(key) { true } ?: false

/** [block] with the key as Apple has it, or null when Apple makes no key of it. */
private fun <T : Any> withSecKey(key: PublicKey, block: (SecKeyRef) -> T): T? {
    val attributes = CFDictionaryCreateMutable(null, 2, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        ?: error("no memory")
    try {
        CFDictionarySetValue(attributes, kSecAttrKeyType, kSecAttrKeyTypeECSECPrimeRandom)
        CFDictionarySetValue(attributes, kSecAttrKeyClass, kSecAttrKeyClassPublic)
        val secKey = withData(key.point) { SecKeyCreateWithData(it, attributes, null) } ?: return null
        try {
            return block(secKey)
        } finally {
            CFRelease(secKey)
        }
    } finally {
        CFRelease(attributes)
    }
}

private inline fun <T> withData(bytes: ByteArray, block: (CFDataRef) -> T): T {
    val data = (if (bytes.isEmpty()) CFDataCreate(null, null, 0)
    else bytes.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), bytes.size.toLong()) }) ?: error("no memory")
    try {
        return block(data)
    } finally {
        CFRelease(data)
    }
}
