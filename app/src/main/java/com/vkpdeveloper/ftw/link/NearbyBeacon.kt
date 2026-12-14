package com.vkpdeveloper.ftw.link

import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The Nearby beacon's payload (docs/companion-protocol-remote.md): a token
 * that changes every [EPOCH_MS] and that only a computer holding the key can
 * tie to this phone. Computers take a period's token only until the one after
 * it ends, so a recorded beacon is no good after about two minutes. Pure, so
 * it is tested on the JVM.
 */
object NearbyBeacon {
    /**
     * One minute: short, so a recorded token soon goes stale, and no shorter,
     * because each change wakes the phone with an alarm Android allows while
     * idle, and Android 12 and later allow an app about 72 of those an hour.
     */
    const val EPOCH_MS = 60_000L
    const val TOKEN_BYTES = 12
    const val KEY_BYTES = 32
    /** Bluetooth SIG's id for tests: owned by no company. */
    const val COMPANY_ID = 0xFFFF
    /**
     * The 16-bit service UUID the beacon lists beside the token, so a
     * computer's scan can ask its Bluetooth stack for this beacon alone
     * instead of waking for every device around. Computers learn it from
     * `proximity.key`'s `service`; older ones ignore both.
     */
    const val SERVICE_ID = "ca1e"
    /** [SERVICE_ID] on the Bluetooth base UUID, as Android's advertiser takes it. */
    const val SERVICE_UUID = "0000ca1e-0000-1000-8000-00805f9b34fb"
    private val LABEL = "calmos-near".toByteArray(Charsets.US_ASCII)

    fun epochOf(unixMs: Long): Long = unixMs.coerceAtLeast(0) / EPOCH_MS

    /** HMAC-SHA256(key, "calmos-near" || u64be(epoch)), first [TOKEN_BYTES] bytes. */
    fun token(key: ByteArray, epoch: Long): ByteArray {
        require(key.size == KEY_BYTES) { "Nearby key must be $KEY_BYTES bytes" }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        mac.update(LABEL)
        mac.update(ByteBuffer.allocate(8).putLong(epoch).array())
        return mac.doFinal().copyOf(TOKEN_BYTES)
    }

    /** Milliseconds from [unixMs] until the token changes. */
    fun untilNextEpoch(unixMs: Long): Long = (epochOf(unixMs) + 1) * EPOCH_MS - unixMs
}
