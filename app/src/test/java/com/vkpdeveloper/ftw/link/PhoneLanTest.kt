package com.vkpdeveloper.ftw.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneLanTest {
    @Test
    fun `only private IPv4 addresses are kept, each once, four at most`() {
        val picked = PhoneLan.pick(
            listOf("192.168.1.23", "100.101.102.103", "fe80::1", "10.0.0.5", "192.168.1.23", "172.20.1.2", "172.32.1.2", "8.8.8.8", "10.1.1.1", "10.2.2.2"),
        )
        assertEquals(listOf("192.168.1.23", "10.0.0.5", "172.20.1.2", "10.1.1.1"), picked)
    }

    @Test
    fun `private ranges`() {
        assertTrue(PhoneLan.isPrivateV4("10.255.0.1"))
        assertTrue(PhoneLan.isPrivateV4("172.16.0.1"))
        assertTrue(PhoneLan.isPrivateV4("172.31.255.255"))
        assertTrue(PhoneLan.isPrivateV4("192.168.0.1"))
        assertFalse(PhoneLan.isPrivateV4("172.15.0.1"))
        assertFalse(PhoneLan.isPrivateV4("100.64.0.1"))
        assertFalse(PhoneLan.isPrivateV4("192.168.1"))
        assertFalse(PhoneLan.isPrivateV4("192.168.1.256"))
        assertFalse(PhoneLan.isPrivateV4("a.b.c.d"))
    }

    @Test
    fun `Wi-Fi wins over mobile data`() {
        assertEquals(PhoneLan.WIFI, PhoneLan.networkOf(wifi = true, mobile = true))
        assertEquals(PhoneLan.MOBILE, PhoneLan.networkOf(wifi = false, mobile = true))
        assertEquals(PhoneLan.OTHER, PhoneLan.networkOf(wifi = false, mobile = false))
    }
}
