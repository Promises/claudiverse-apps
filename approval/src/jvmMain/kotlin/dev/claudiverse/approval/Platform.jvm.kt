package dev.claudiverse.approval

import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

internal actual fun platformSha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

internal actual fun platformVerify(key: PublicKey, message: ByteArray, signature: ByteArray): Boolean = try {
    val public = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(key.encoded))
    Signature.getInstance("SHA256withECDSA").run {
        initVerify(public)
        update(message)
        verify(signature)
    }
} catch (_: GeneralSecurityException) {
    // Some providers throw for a signature that cannot be one, instead of saying no.
    false
}

/** y² = x³ − 3x + b, with both coordinates below p. Not every Java provider checks it. */
internal actual fun isOnP256(key: PublicKey): Boolean {
    val point = key.point
    val x = BigInteger(1, point.copyOfRange(1, 33))
    val y = BigInteger(1, point.copyOfRange(33, 65))
    if (x >= P || y >= P) return false
    return y.multiply(y).mod(P) == x.pow(3).subtract(x.multiply(BigInteger.valueOf(3))).add(B).mod(P)
}

private val P = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)
private val B = BigInteger("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b", 16)
