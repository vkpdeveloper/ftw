package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.CompanionConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NearbyBeaconTest {
    private val key = ByteArray(32) { it.toByte() }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun `tokens match the protocol's test vector`() {
        // docs/companion-protocol-remote.md, and apps/desktop/test/proximity.test.ts.
        assertEquals("cd0b4706aae58489955b1cd4", hex(NearbyBeacon.token(key, 2_900_000)))
        assertEquals("8409ad034d7c8da9f2c6dcb4", hex(NearbyBeacon.token(key, 2_900_001)))
        assertEquals("140afde7934658e44f53d3be", hex(NearbyBeacon.token(key, 0)))
    }

    @Test
    fun `a token is twelve bytes and changes every minute`() {
        assertEquals(60_000L, NearbyBeacon.EPOCH_MS)
        val start = 2_900_000L * NearbyBeacon.EPOCH_MS
        assertEquals(12, NearbyBeacon.token(key, NearbyBeacon.epochOf(start)).size)
        assertEquals(2_900_000L, NearbyBeacon.epochOf(start))
        assertEquals(2_900_000L, NearbyBeacon.epochOf(start + NearbyBeacon.EPOCH_MS - 1))
        assertEquals(2_900_001L, NearbyBeacon.epochOf(start + NearbyBeacon.EPOCH_MS))
        assertEquals(NearbyBeacon.EPOCH_MS, NearbyBeacon.untilNextEpoch(start))
        assertEquals(1L, NearbyBeacon.untilNextEpoch(start + NearbyBeacon.EPOCH_MS - 1))
    }

    @Test
    fun `the service uuid is a 16-bit one on the Bluetooth base uuid`() {
        // apps/desktop/src/main/proximity.ts BEACON_SERVICE: the computer filters its scan on it.
        assertEquals("ca1e", NearbyBeacon.SERVICE_ID)
        val uuid = java.util.UUID.fromString(NearbyBeacon.SERVICE_UUID)
        assertEquals(0x0000CA1E_00001000L, uuid.mostSignificantBits)
        assertEquals(java.util.UUID.fromString("00000000-0000-1000-8000-00805f9b34fb").leastSignificantBits, uuid.leastSignificantBits)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a short key is refused`() {
        NearbyBeacon.token(ByteArray(16), 1)
    }

    @Test
    fun `the Nearby switch survives config serialization and starts off`() {
        for (on in listOf(false, true)) {
            val original = AppConfig(companion = CompanionConfig(enabled = true, nearby = on))
            val restored = AppConfig.fromJson(JSONObject(original.toJson().toString()))
            assertEquals(on, restored.companion?.nearby)
        }
        assertFalse(CompanionConfig.fromJson(JSONObject("{\"enabled\":true}")).nearby)
        assertFalse(CompanionConfig().nearby)
    }
}
