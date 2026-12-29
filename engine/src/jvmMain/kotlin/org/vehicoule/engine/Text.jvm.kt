package org.vehicoule.engine

import java.security.MessageDigest
import java.text.Normalizer

internal actual fun decompose(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKD)

internal actual fun sha256(bytes: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(bytes)
