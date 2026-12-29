package org.vehicoule.engine

import java.math.BigInteger
import java.security.MessageDigest
import org.vehicoule.engine.plugins.Signatures

/**
 * Strict cofactorless Ed25519 verifier over [BigInteger], identical on desktop, GraalVM native
 * image, and Android 9–17. One implementation is used everywhere because JCA lacks Ed25519 before
 * Android 13 and does not reject small-order keys on its own, while signatures are checked rarely.
 */
internal object Ed25519 : Signatures {
    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val D: BigInteger =
        BigInteger.valueOf(-121665).multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P)
    private val D2: BigInteger = D.shiftLeft(1).mod(P)
    private val SQRT_M1: BigInteger =
        BigInteger.valueOf(2).modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)
    internal val L: BigInteger =
        BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))
    private val TWO: BigInteger = BigInteger.valueOf(2)
    private val EXP: BigInteger = P.subtract(BigInteger.valueOf(5)).shiftRight(3)

    private class Point(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger)

    private val IDENTITY = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
    private val BASE: Point = decode(ByteArray(32) { if (it == 0) 0x58 else 0x66.toByte() })!!

    override fun isValid(
        publicKey: ByteArray,
        message: ByteArray,
        signature: ByteArray,
    ): Boolean {
        if (publicKey.size != 32 || signature.size != 64) return false
        val rBytes = signature.copyOfRange(0, 32)
        val s = littleEndian(signature.copyOfRange(32, 64))
        if (s >= L) return false
        val a = decode(publicKey) ?: return false
        val r = decode(rBytes) ?: return false
        if (isSmallOrder(a) || isSmallOrder(r)) return false
        val h =
            MessageDigest.getInstance("SHA-512").run {
                update(rBytes)
                update(publicKey)
                update(message)
                digest()
            }
        val k = littleEndian(h).mod(L)
        val expected = add(mul(BASE, s), negate(mul(a, k)))
        return encode(expected).contentEquals(rBytes)
    }

    internal fun littleEndian(bytes: ByteArray): BigInteger = BigInteger(1, bytes.reversedArray())

    private fun decode(enc: ByteArray): Point? {
        if (enc.size != 32) return null
        val sign = (enc[31].toInt() ushr 7) and 1
        val y = littleEndian(enc.copyOf().also { it[31] = (it[31].toInt() and 0x7f).toByte() })
        if (y >= P) return null
        val x = recoverX(y, sign) ?: return null
        return Point(x, y, BigInteger.ONE, x.multiply(y).mod(P))
    }

    private fun recoverX(y: BigInteger, sign: Int): BigInteger? {
        val y2 = y.multiply(y).mod(P)
        val u = y2.subtract(BigInteger.ONE).mod(P)
        val v = D.multiply(y2).add(BigInteger.ONE).mod(P)
        val v3 = v.pow(3).mod(P)
        var x =
            u.multiply(v3)
                .multiply(u.multiply(v3).multiply(v3).multiply(v).mod(P).modPow(EXP, P))
                .mod(P)
        val vx2 = v.multiply(x).multiply(x).mod(P)
        x =
            when {
                vx2 == u -> x
                vx2 == P.subtract(u).mod(P) -> x.multiply(SQRT_M1).mod(P)
                else -> return null
            }
        if (x.signum() == 0 && sign == 1) return null
        if (x.testBit(0) != (sign == 1)) x = P.subtract(x)
        return x
    }

    private fun encode(p: Point): ByteArray {
        val zi = p.z.modInverse(P)
        val x = p.x.multiply(zi).mod(P)
        val y = p.y.multiply(zi).mod(P)
        val out = ByteArray(32)
        val be = y.toByteArray()
        for (i in 0 until minOf(32, be.size)) out[i] = be[be.size - 1 - i]
        if (x.testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
        return out
    }

    /** Complete addition for a = -1 (add-2008-hwcd-3); works for doubling too. */
    private fun add(p: Point, q: Point): Point {
        val a = p.y.subtract(p.x).multiply(q.y.subtract(q.x)).mod(P)
        val b = p.y.add(p.x).multiply(q.y.add(q.x)).mod(P)
        val c = p.t.multiply(D2).multiply(q.t).mod(P)
        val d = p.z.multiply(TWO).multiply(q.z).mod(P)
        val e = b.subtract(a)
        val f = d.subtract(c)
        val g = d.add(c)
        val h = b.add(a)
        return Point(
            e.multiply(f).mod(P),
            g.multiply(h).mod(P),
            f.multiply(g).mod(P),
            e.multiply(h).mod(P),
        )
    }

    private fun negate(p: Point) = Point(P.subtract(p.x).mod(P), p.y, p.z, P.subtract(p.t).mod(P))

    private fun mul(p: Point, k: BigInteger): Point {
        var r = IDENTITY
        for (i in k.bitLength() - 1 downTo 0) {
            r = add(r, r)
            if (k.testBit(i)) r = add(r, p)
        }
        return r
    }

    private fun isSmallOrder(p: Point): Boolean {
        val p2 = add(p, p)
        val p4 = add(p2, p2)
        val p8 = add(p4, p4)
        return p8.x.signum() == 0 && p8.y == p8.z
    }
}
