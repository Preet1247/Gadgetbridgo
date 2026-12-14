package dev.wearbridge.device.zeppos.crypto

import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import java.security.SecureRandom

/**
 * Elliptic-curve Diffie-Hellman on NIST B-163 (SEC 2 `sect163r2`), the key exchange of the Huami
 * 2021 / Zepp OS authentication.
 *
 * Evidence for the curve:
 *  - CONFIRMED-SOURCE: GB's helper (util/ECDH_B163.java:54-58) holds the B-163 reduction polynomial,
 *    `b`, base point and order, and GB calls it from InitOperation2021.java:79-80, 110 and 154.
 *  - CONFIRMED-TEST: OpenSSL accepts the device public key that GB keeps in its test routine
 *    (InitOperation2021.java:77) as a `sect163r2` point, in the byte layout below
 *    (docs/research/vectors/zeppos_gen.py).
 *
 * The constants are taken from the published standard (FIPS 186-4 §D.1.3.2.2, SEC 2 §3.2.2), and the
 * arithmetic is WearBridge's own: a López–Dahab x-only Montgomery ladder with y recovery. The JVM
 * gives no constant-time guarantee, but the code has no branches or table lookups that depend on
 * secret bits.
 *
 * Byte layout (CONFIRMED-SOURCE, ECDH_B163.java:40-47 and :405-422): a field element or scalar is 24
 * bytes, little-endian (six little-endian 32-bit words); a public key is x || y, 48 bytes. The shared
 * secret is the whole point k·Q in the same layout, as GB uses it (InitOperation2021.java:154-160).
 */
object B163 {
    const val ELEMENT_BYTES = 24
    const val PUBLIC_KEY_BYTES = 2 * ELEMENT_BYTES
    const val PRIVATE_KEY_BYTES = ELEMENT_BYTES

    /** A key pair. The private key never leaves the phone; [destroy] it once the session is set up. */
    class KeyPair internal constructor(private val privateKey: ByteArray, val publicKey: ByteArray) {
        fun sharedSecret(peerPublicKey: ByteArray): ByteArray = B163.sharedSecret(privateKey, peerPublicKey)
        fun destroy() = privateKey.fill(0)
        override fun toString() = "B163.KeyPair(public=${publicKey.size} bytes)"
    }

    /** A fresh key pair with a scalar of up to 162 random bits (below the group order). */
    fun generateKeyPair(random: SecureRandom = SecureRandom()): KeyPair {
        while (true) {
            val k = ByteArray(PRIVATE_KEY_BYTES)
            random.nextBytes(k)
            k[20] = (k[20].toInt() and 0x03).toByte() // keep bits 0..161
            k.fill(0, 21, 24)
            if (k.all { it == 0.toByte() }) continue
            return KeyPair(k, publicKey(k))
        }
    }

    /** k·G for a private key in the protocol's 24-byte layout. */
    fun publicKey(privateKey: ByteArray): ByteArray {
        val k = scalar(privateKey)
        return encodePoint(multiply(k, Curve.GX, Curve.GY))
    }

    /**
     * k·Q (48 bytes). Throws [ProtocolFormatException] when [peerPublicKey] is not a point of the
     * prime-order subgroup: wrong size, coordinates of 163 bits or more, not on the curve, or of small
     * order.
     */
    fun sharedSecret(privateKey: ByteArray, peerPublicKey: ByteArray): ByteArray {
        val (x, y) = decodePublicKey(peerPublicKey)
        return encodePoint(multiply(scalar(privateKey), x, y))
    }

    fun isValidPublicKey(publicKey: ByteArray): Boolean = try {
        decodePublicKey(publicKey)
        true
    } catch (e: ProtocolFormatException) {
        false
    }

    // ---------------------------------------------------------------------------------------------

    private fun scalar(privateKey: ByteArray): LongArray {
        require(privateKey.size == PRIVATE_KEY_BYTES) { "private key must be $PRIVATE_KEY_BYTES bytes" }
        val k = Gf163.decode(privateKey) ?: throw IllegalArgumentException("private key has 163 bits or more")
        require(!Gf163.isZero(k) && Gf163.lessThan(k, Curve.ORDER)) { "private key out of range" }
        return k
    }

    private fun decodePublicKey(publicKey: ByteArray): Pair<LongArray, LongArray> {
        if (publicKey.size != PUBLIC_KEY_BYTES) throw ProtocolFormatException("public key must be $PUBLIC_KEY_BYTES bytes, got ${publicKey.size}")
        val x = Gf163.decode(publicKey.copyOfRange(0, ELEMENT_BYTES)) ?: throw ProtocolFormatException("public key x out of range")
        val y = Gf163.decode(publicKey.copyOfRange(ELEMENT_BYTES, PUBLIC_KEY_BYTES)) ?: throw ProtocolFormatException("public key y out of range")
        if (!Curve.isOnCurve(x, y)) throw ProtocolFormatException("public key is not on the curve")
        // x = 0 is the point of order 2; n·Q must be the point at infinity (cofactor 2).
        if (Gf163.isZero(x)) throw ProtocolFormatException("public key has small order")
        if (!Gf163.isZero(ladder(Curve.ORDER, x)[1])) throw ProtocolFormatException("public key is not in the prime-order subgroup")
        return x to y
    }

    private fun encodePoint(p: Pair<LongArray, LongArray>): ByteArray = Gf163.encode(p.first) + Gf163.encode(p.second)

    /**
     * Montgomery ladder over all 163 bit positions in projective López–Dahab x-only coordinates.
     * Returns (X1, Z1, X2, Z2) with X1/Z1 = x(k·P) and X2/Z2 = x((k+1)·P); Z1 = 0 means infinity.
     */
    private fun ladder(k: LongArray, x: LongArray): Array<LongArray> {
        var x1 = Gf163.one()
        var z1 = Gf163.zero()
        var x2 = x.copyOf()
        var z2 = Gf163.one()
        for (i in Gf163.DEGREE - 1 downTo 0) {
            val bit = ((k[i ushr 6] ushr (i and 63)) and 1L)
            Gf163.condSwap(x1, x2, bit)
            Gf163.condSwap(z1, z2, bit)
            // (R0, R1) <- (2·R0, R0 + R1); R1 - R0 = P throughout.
            val t1 = Gf163.mul(x1, z2)
            val t2 = Gf163.mul(x2, z1)
            val zSum = Gf163.square(Gf163.add(t1, t2))
            val xSum = Gf163.add(Gf163.mul(x, zSum), Gf163.mul(t1, t2))
            val xx = Gf163.square(x1)
            val zz = Gf163.square(z1)
            x1 = Gf163.add(Gf163.square(xx), Gf163.mul(Curve.B, Gf163.square(zz)))
            z1 = Gf163.mul(xx, zz)
            x2 = xSum
            z2 = zSum
            Gf163.condSwap(x1, x2, bit)
            Gf163.condSwap(z1, z2, bit)
        }
        return arrayOf(x1, z1, x2, z2)
    }

    /** k·P in affine coordinates, P = (x, y) a valid point and 0 < k < n. */
    private fun multiply(k: LongArray, x: LongArray, y: LongArray): Pair<LongArray, LongArray> {
        val (x1, z1, x2, z2) = ladder(k, x)
        if (Gf163.isZero(z1)) throw IllegalStateException("k·P is the point at infinity")
        // López & Dahab (1999), y recovery:
        // x3 = X1/Z1; y3 = (x + x3)·[(X1 + x·Z1)(X2 + x·Z2) + (x² + y)·Z1·Z2] / (x·Z1·Z2) + y.
        // Z2 = 0 cannot happen: (k+1)·P = O would need k = n - 1, and then k·P = -P = (x, x + y).
        if (Gf163.isZero(z2)) return x.copyOf() to Gf163.add(x, y)
        val z1z2 = Gf163.mul(z1, z2)
        val x3 = Gf163.mul(x1, Gf163.invert(z1))
        val a = Gf163.mul(Gf163.add(x1, Gf163.mul(x, z1)), Gf163.add(x2, Gf163.mul(x, z2)))
        val b = Gf163.mul(Gf163.add(Gf163.square(x), y), z1z2)
        val y3 = Gf163.add(
            Gf163.mul(Gf163.mul(Gf163.add(x, x3), Gf163.add(a, b)), Gf163.invert(Gf163.mul(x, z1z2))),
            y,
        )
        return x3 to y3
    }

    /** NIST B-163: y² + xy = x³ + x² + b over GF(2^163), cofactor 2 (FIPS 186-4 §D.1.3.2.2). */
    internal object Curve {
        val B = Gf163.fromHex("20a601907b8c953ca1481eb10512f78744a3205fd")
        val GX = Gf163.fromHex("3f0eba16286a2d57ea0991168d4994637e8343e36")
        val GY = Gf163.fromHex("0d51fbc6c71a0094fa2cdd545b11c5c0c797324f1")
        val ORDER = Gf163.fromHex("40000000000000000000292fe77e70c12a4234c33")

        fun isOnCurve(x: LongArray, y: LongArray): Boolean {
            val x2 = Gf163.square(x)
            val lhs = Gf163.add(Gf163.square(y), Gf163.mul(x, y))
            val rhs = Gf163.add(Gf163.add(Gf163.mul(x2, x), x2), B)
            return lhs.contentEquals(rhs)
        }
    }
}

/**
 * GF(2^163) with the B-163 reduction polynomial f(x) = x^163 + x^7 + x^6 + x^3 + 1. An element is
 * a LongArray(3), bit i of the polynomial at word i/64, bit i%64.
 */
internal object Gf163 {
    const val DEGREE = 163
    private const val WORDS = 3

    fun zero() = LongArray(WORDS)
    fun one() = LongArray(WORDS).also { it[0] = 1 }
    fun isZero(a: LongArray) = (a[0] or a[1] or a[2]) == 0L
    fun add(a: LongArray, b: LongArray) = LongArray(WORDS) { a[it] xor b[it] }

    /** Swaps [a] and [b] in place when [bit] is 1, without branching on it. */
    fun condSwap(a: LongArray, b: LongArray, bit: Long) {
        val mask = -bit
        for (i in 0 until WORDS) {
            val t = (a[i] xor b[i]) and mask
            a[i] = a[i] xor t
            b[i] = b[i] xor t
        }
    }

    /** Carry-less product reduced modulo f. */
    fun mul(a: LongArray, b: LongArray): LongArray {
        val product = LongArray(6)
        val shifted = LongArray(6).also { a.copyInto(it) }
        for (i in 0 until DEGREE) {
            val mask = -((b[i ushr 6] ushr (i and 63)) and 1L)
            for (w in 0 until 6) product[w] = product[w] xor (shifted[w] and mask)
            for (w in 5 downTo 1) shifted[w] = (shifted[w] shl 1) or (shifted[w - 1] ushr 63)
            shifted[0] = shifted[0] shl 1
        }
        return reduce(product)
    }

    fun square(a: LongArray) = mul(a, a)

    /** a^(2^163 - 2) = a^-1 (Fermat); the inverse of 0 is 0. */
    fun invert(a: LongArray): LongArray {
        var r = a.copyOf()
        repeat(DEGREE - 2) { r = mul(square(r), a) } // a^(2^162 - 1)
        return square(r)
    }

    private fun reduce(c: LongArray): LongArray {
        // x^163 = x^7 + x^6 + x^3 + 1: fold every bit from 324 down to 163.
        for (i in 2 * DEGREE - 2 downTo DEGREE) {
            val mask = -((c[i ushr 6] ushr (i and 63)) and 1L)
            flip(c, i, mask)
            val j = i - DEGREE
            flip(c, j + 7, mask)
            flip(c, j + 6, mask)
            flip(c, j + 3, mask)
            flip(c, j, mask)
        }
        return longArrayOf(c[0], c[1], c[2])
    }

    private fun flip(c: LongArray, bit: Int, mask: Long) {
        c[bit ushr 6] = c[bit ushr 6] xor (mask and (1L shl (bit and 63)))
    }

    /** Big-endian unsigned comparison of two reduced elements read as integers. */
    fun lessThan(a: LongArray, b: LongArray): Boolean {
        for (i in WORDS - 1 downTo 0) {
            val c = java.lang.Long.compareUnsigned(a[i], b[i])
            if (c != 0) return c < 0
        }
        return false
    }

    /** 24 little-endian bytes to an element; null when the value has 163 bits or more. */
    fun decode(bytes: ByteArray): LongArray? {
        require(bytes.size == B163.ELEMENT_BYTES)
        val r = LongArray(WORDS)
        for (i in 0 until B163.ELEMENT_BYTES) r[i / 8] = r[i / 8] or ((bytes[i].toLong() and 0xFF) shl (8 * (i % 8)))
        return if ((r[2] ushr (DEGREE - 128)) != 0L) null else r
    }

    fun encode(a: LongArray): ByteArray = ByteArray(B163.ELEMENT_BYTES) { i -> (a[i / 8] ushr (8 * (i % 8))).toByte() }

    fun fromHex(hex: String): LongArray {
        val v = java.math.BigInteger(hex, 16)
        require(v.bitLength() <= DEGREE)
        return LongArray(WORDS) { v.shiftRight(64 * it).toLong() }
    }
}
