package org.vehicoule.engine

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.refTo
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.Foundation.NSString
import platform.Foundation.decomposedStringWithCompatibilityMapping

@Suppress("CAST_NEVER_SUCCEEDS")
internal actual fun decompose(text: String): String =
    (text as NSString).decomposedStringWithCompatibilityMapping

@OptIn(ExperimentalForeignApi::class)
internal actual fun sha256(bytes: ByteArray): ByteArray {
    val digest = UByteArray(CC_SHA256_DIGEST_LENGTH)
    // An empty array has no first element to point at.
    CC_SHA256(if (bytes.isEmpty()) null else bytes.refTo(0), bytes.size.toUInt(), digest.refTo(0))
    return digest.toByteArray()
}
