package org.vehicoule.engine.plugins

/** Ed25519, strict: refuses a malformed key or signature instead of throwing. */
internal fun interface Signatures {
    fun isValid(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean
}
