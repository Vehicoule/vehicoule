package org.vehicoule.engine

import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.Signature
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Ed25519Test {
    private val test1Pk = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
    private val test1Sig =
        hex(
            "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155" +
                "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
        )

    @Test
    fun `RFC 8032 section 7_1 vectors verify and tampered forms fail`() {
        val vectors =
            listOf(
                Triple(test1Pk, ByteArray(0), test1Sig),
                Triple(
                    hex("3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c"),
                    hex("72"),
                    hex(
                        "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da" +
                            "085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00",
                    ),
                ),
                Triple(
                    hex("fc51cd8e6218a1a38da47ed00230f0580816ed13ba3303ac5deb911548908025"),
                    hex("af82"),
                    hex(
                        "6291d657deec24024827e69c3abe01a30ce548a284743a445e3680d7db5ac3ac" +
                            "18ff9b538d16f290ae67f760984dc6594a7c15e9716ed28dc027beceea1ec40a",
                    ),
                ),
                Triple(
                    hex("ec172b93ad5e563bf4932c70e1245034c35467ef2efd4d64ebf819683467e2bf"),
                    hex(
                        "ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a" +
                            "2192992a274fc1a836ba3c23a3feebbd454d4423643ce80e2a9ac94fa54ca49f",
                    ),
                    hex(
                        "dc2a4459e7369633a52b1bf277839a00201009a3efbf3ecb69bea2186c26b589" +
                            "09351fc9ac90b3ecfdfbc7c66431e0303dca179c138ac17ad9bef1177331a704",
                    ),
                ),
            )
        for ((pk, msg, sig) in vectors) {
            assertTrue(Ed25519.isValid(pk, msg, sig))
            assertFalse(Ed25519.isValid(pk, msg + byteArrayOf(0), sig))
            assertFalse(
                Ed25519.isValid(
                    pk,
                    msg,
                    sig.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() },
                ),
            )
            assertFalse(
                Ed25519.isValid(
                    pk.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() },
                    msg,
                    sig,
                ),
            )
        }
    }

    @Test
    fun `refuses wrong sizes without throwing`() {
        for (size in listOf(0, 1, 31, 33, 64)) {
            assertFalse(Ed25519.isValid(ByteArray(size), ByteArray(0), test1Sig))
        }
        for (size in listOf(0, 1, 32, 63, 65, 128)) {
            assertFalse(Ed25519.isValid(test1Pk, ByteArray(0), ByteArray(size)))
        }
    }

    @Test
    fun `refuses non-canonical encodings and points not on the curve`() {
        val nonCanonical =
            listOf(
                // y = p (2^255 - 19): ed ff ... 7f
                hex("edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f"),
                // y = p + 1: ee ff ... 7f
                hex("eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f"),
                // y = 2^255 - 1 (all 0xff)
                ByteArray(32) { 0xff.toByte() },
                // x = 0 with sign bit 1 (y = 1, sign = 1)
                hex("0100000000000000000000000000000000000000000000000000000000000080"),
                // x = 0 with sign bit 1 (y = p - 1, sign = 1)
                hex("ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff"),
                // y = 2 is not a valid curve point (u/v is not a square mod p)
                hex("0200000000000000000000000000000000000000000000000000000000000000"),
            )
        for (bad in nonCanonical) {
            assertFalse(Ed25519.isValid(bad, ByteArray(0), test1Sig))
            val badR = bad + test1Sig.copyOfRange(32, 64)
            assertFalse(Ed25519.isValid(test1Pk, ByteArray(0), badR))
        }
    }

    @Test
    fun `refuses S at or above group order L`() {
        val sPlusL = Ed25519.littleEndian(test1Sig.copyOfRange(32, 64)).add(Ed25519.L)
        val malleated = test1Sig.copyOfRange(0, 32) + toLittleEndian32(sPlusL)
        assertFalse(Ed25519.isValid(test1Pk, ByteArray(0), malleated))

        val sEqualsL = test1Sig.copyOfRange(0, 32) + toLittleEndian32(Ed25519.L)
        assertFalse(Ed25519.isValid(test1Pk, ByteArray(0), sEqualsL))

        val sMax = test1Sig.copyOfRange(0, 32) + ByteArray(32) { 0xff.toByte() }
        assertFalse(Ed25519.isValid(test1Pk, ByteArray(0), sMax))
    }

    @Test
    fun `refuses small-order public keys, small-order R, and mixed-order cofactored signatures`() {
        val smallOrderPoints =
            listOf(
                // Order 1: identity (0, 1)
                hex("0100000000000000000000000000000000000000000000000000000000000000"),
                // Order 2: (0, -1)
                hex("ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f"),
                // Order 4: (+x, 0) and (-x, 0)
                hex("0000000000000000000000000000000000000000000000000000000000000000"),
                hex("0000000000000000000000000000000000000000000000000000000000000080"),
                // Order 8 (4 points)
                hex("c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac037a"),
                hex("c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac03fa"),
                hex("26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc05"),
                hex("26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc85"),
            )
        // With A = identity (0, 1), R = B (base point), S = 1 satisfies [S]B = R + [k]A for EVERY
        // message! Strict verification must refuse it.
        val basePoint = ByteArray(32) { if (it == 0) 0x58 else 0x66.toByte() }
        val forgedSig = basePoint + toLittleEndian32(BigInteger.ONE)
        for (small in smallOrderPoints) {
            assertFalse(Ed25519.isValid(small, "any".encodeToByteArray(), forgedSig))
            // Also refuse small-order R (R = identity, S = 0).
            val smallR = small + ByteArray(32)
            assertFalse(Ed25519.isValid(test1Pk, ByteArray(0), smallR))
        }

        // Mixed-order key where [k]A keeps a torsion component: cofactored verifiers accept,
        // cofactorless must reject (from V1 Ed25519.kt).
        val mixedPk = hex("c57077b154392b0b71e903bd8831bf29222550dad8280c56d2b0cc32ee16ee1f")
        val mixedSig =
            hex(
                "681fa114563495215a72898142323ca2c8694771f500883293672e2514233da3" +
                    "6115593a71bfdc4c5409c1450704c6f734c3c5f9d4baa47f20daa3375145910a",
            )
        val mixedMsg =
            ("vehicoule-catalog-index-v1\n" +
                    "{\"channel\":\"team\",\"expires\":\"2030-01-31T00:00:00Z\",\"generatedAt\":\"2030-01-01T00:10:00Z\"," +
                    "\"keysDigest\":\"df9737e8b6fee50cfd39d0d1a53ad13f84afedb298a3d4437b0e323cac441a36\",\"keysVersion\":1," +
                    "\"plugins\":[{\"allowlist\":[\"example.org\",\"*.example.net\"],\"capabilities\":[\"lyrics\"]," +
                    "\"contractVersion\":\"1.0\",\"id\":\"org.example.a\",\"minHostVersion\":\"0.1.0\",\"name\":\"Test Plugin\"," +
                    "\"requiredHostImports\":[\"extism:host/env/alloc\"],\"sha256\":\"35bc8c964bba2b4a1a894935a1192a76deb4d1c765d3e82ad552fab85f7ad765\"," +
                    "\"size\":1234,\"universes\":[\"music\"],\"url\":\"dist/org.example.a-1.0.0.wasm\",\"version\":\"1.0.0\"}]," +
                    "\"repository\":\"vehicoule-test\",\"revision\":1,\"revoked\":[],\"schemaVersion\":1,\"type\":\"index\"}")
                .encodeToByteArray()
        assertFalse(Ed25519.isValid(mixedPk, mixedMsg, mixedSig))
    }

    @Test
    fun `matches JCA Ed25519 on fresh keys and messages`() {
        val gen = KeyPairGenerator.getInstance("Ed25519")
        repeat(10) { i ->
            val kp = gen.generateKeyPair()
            val pk = kp.public.encoded.takeLast(32).toByteArray()
            val msg = "catalogue payload $i".encodeToByteArray()
            val sig =
                Signature.getInstance("Ed25519").run {
                    initSign(kp.private)
                    update(msg)
                    sign()
                }
            assertTrue(Ed25519.isValid(pk, msg, sig))
            val tampered = msg.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
            assertFalse(Ed25519.isValid(pk, tampered, sig))
            val malleated =
                sig.copyOfRange(0, 32) +
                    toLittleEndian32(Ed25519.littleEndian(sig.copyOfRange(32, 64)).add(Ed25519.L))
            assertFalse(Ed25519.isValid(pk, msg, malleated))
        }
    }

    private fun hex(s: String) =
        ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private fun toLittleEndian32(v: BigInteger): ByteArray {
        val out = ByteArray(32)
        val be = v.toByteArray()
        for (i in 0 until minOf(32, be.size)) out[i] = be[be.size - 1 - i]
        return out
    }
}
