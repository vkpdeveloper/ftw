package com.vkpdeveloper.ftw.link.adb

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * SPAKE2 over Ed25519, as BoringSSL does it (crypto/curve25519/spake25519.cc),
 * which is what Android's Wireless debugging uses to pair with a code. CalmOS
 * pairs as the client ("alice"). Plain BigInteger arithmetic: it runs once per
 * pairing, so speed doesn't matter and nothing here needs a native library.
 */
class Spake2(
    private val alice: Boolean,
    private val myName: ByteArray,
    private val theirName: ByteArray,
    random: SecureRandom = SecureRandom(),
    privateSeed: ByteArray? = null,
) {
    private val privateKey: BigInteger
    private var passwordHash = ByteArray(0)
    private var passwordScalar = BigInteger.ZERO
    private var myMsg = ByteArray(0)

    init {
        val seed = privateSeed ?: ByteArray(64).also { random.nextBytes(it) }
        // Reduced, then times eight (the cofactor), as BoringSSL does.
        privateKey = leInt(seed).mod(L).shiftLeft(3)
    }

    /** Our 32-byte message for [password]. */
    fun generateMessage(password: ByteArray): ByteArray {
        passwordHash = MessageDigest.getInstance("SHA-512").digest(password)
        var scalar = leInt(passwordHash).mod(L)
        // BoringSSL's "password scalar hack": makes the scalar a multiple of eight.
        if (scalar.testBit(0)) scalar += L
        if (scalar.testBit(1)) scalar += L.shiftLeft(1)
        if (scalar.testBit(2)) scalar += L.shiftLeft(2)
        passwordScalar = scalar
        val p = mul(BASE, privateKey)
        val mask = mul(if (alice) M else N, passwordScalar)
        myMsg = encode(add(p, mask))
        return myMsg.copyOf()
    }

    /** The 64-byte shared key from their message; throws if their message is not a point on the curve. */
    fun processMessage(theirMsg: ByteArray): ByteArray {
        require(theirMsg.size == 32) { "Bad SPAKE2 message" }
        val qStar = decode(theirMsg) ?: throw IllegalArgumentException("Their SPAKE2 message is not on the curve")
        val peersMask = mul(if (alice) N else M, passwordScalar)
        val q = add(qStar, negate(peersMask))
        val dh = encode(mul(q, privateKey))
        val sha = MessageDigest.getInstance("SHA-512")
        if (alice) {
            prefixed(sha, myName); prefixed(sha, theirName); prefixed(sha, myMsg); prefixed(sha, theirMsg)
        } else {
            prefixed(sha, theirName); prefixed(sha, myName); prefixed(sha, theirMsg); prefixed(sha, myMsg)
        }
        prefixed(sha, dh)
        prefixed(sha, passwordHash)
        return sha.digest()
    }

    /** A point in affine coordinates. */
    data class Point(val x: BigInteger, val y: BigInteger)

    companion object {
        private val TWO: BigInteger = BigInteger.valueOf(2)
        val P: BigInteger = TWO.pow(255) - BigInteger.valueOf(19)
        val L: BigInteger = TWO.pow(252) + BigInteger("27742317777372353535851937790883648493")
        private val D: BigInteger = BigInteger.valueOf(-121665).mod(P) * BigInteger.valueOf(121666).modInverse(P) % P
        private val SQRT_M1: BigInteger = TWO.modPow((P - BigInteger.ONE).shiftRight(2), P)
        val IDENTITY = Point(BigInteger.ZERO, BigInteger.ONE)
        val BASE: Point = run {
            val y = BigInteger.valueOf(4) * BigInteger.valueOf(5).modInverse(P) % P
            decode(encodeY(y, false))!!
        }
        /** BoringSSL's M and N points (spake25519.cc). */
        val M: Point = decode(hex("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e"))!!
        val N: Point = decode(hex("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778"))!!

        fun add(a: Point, b: Point): Point {
            val xx = a.x * b.y + a.y * b.x
            val yy = a.y * b.y + a.x * b.x
            val dxy = D * a.x % P * b.x % P * a.y % P * b.y % P
            val x = xx * (BigInteger.ONE + dxy).modInverse(P) % P
            val y = yy * (BigInteger.ONE - dxy).mod(P).modInverse(P) % P
            return Point(x.mod(P), y.mod(P))
        }

        fun negate(a: Point) = Point((P - a.x).mod(P), a.y)

        fun mul(point: Point, scalar: BigInteger): Point {
            var result = IDENTITY
            var addend = point
            for (i in 0 until scalar.bitLength()) {
                if (scalar.testBit(i)) result = add(result, addend)
                addend = add(addend, addend)
            }
            return result
        }

        fun encode(point: Point): ByteArray = encodeY(point.y, point.x.testBit(0))

        private fun encodeY(y: BigInteger, odd: Boolean): ByteArray {
            val out = leBytes(y, 32)
            if (odd) out[31] = (out[31].toInt() or 0x80).toByte()
            return out
        }

        /** The point [bytes] encode, or null when they are not one. */
        fun decode(bytes: ByteArray): Point? {
            if (bytes.size != 32) return null
            val copy = bytes.copyOf()
            val odd = copy[31].toInt() and 0x80 != 0
            copy[31] = (copy[31].toInt() and 0x7f).toByte()
            val y = leInt(copy)
            if (y >= P) return null
            val y2 = y * y % P
            val u = (y2 - BigInteger.ONE).mod(P)
            val v = (D * y2 + BigInteger.ONE) % P
            // x = sqrt(u / v), per RFC 8032.
            var x = u * v.pow(3) % P * (u * v.pow(7) % P).modPow((P - BigInteger.valueOf(5)).shiftRight(3), P) % P
            val check = v * x % P * x % P
            when {
                check == u -> Unit
                check == (P - u).mod(P) -> x = x * SQRT_M1 % P
                else -> return null
            }
            if (x.signum() == 0 && odd) return null
            if (x.testBit(0) != odd) x = P - x
            return Point(x.mod(P), y)
        }

        fun leInt(bytes: ByteArray): BigInteger = BigInteger(1, bytes.reversedArray())

        fun leBytes(value: BigInteger, size: Int): ByteArray {
            val be = value.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
            require(be.size <= size)
            return be.reversedArray() + ByteArray(size - be.size)
        }

        private fun prefixed(sha: MessageDigest, data: ByteArray) {
            val n = data.size.toLong()
            val len = ByteArray(8) { (n ushr (8 * it) and 0xff).toByte() }
            sha.update(len)
            sha.update(data)
        }

        fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
