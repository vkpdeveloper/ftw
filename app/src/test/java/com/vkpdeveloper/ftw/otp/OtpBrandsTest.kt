package com.vkpdeveloper.ftw.otp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OtpBrandsTest {
    @Test
    fun `known DLT headers map to the brand people know`() {
        val headers = mapOf(
            "AD-HDFCBK-T" to "HDFC",
            "VM-ICICIB-S" to "ICICI",
            "JD-SBIOTP" to "SBI",
            "AX-AXISBK-S" to "Axis",
            "VK-KOTAKB" to "Kotak",
            "VM-SWIGGY-S" to "Swiggy",
            "JD-ZOMATO-P" to "Zomato",
            "JD-AMAZON" to "Amazon",
            "AD-FLPKRT-S" to "Flipkart",
            "BZ-iPaytm" to "Paytm",
            "VM-PHONPE-T" to "PhonePe",
            "AD-GPAY-S" to "GPay",
            "VM-UBERIN-S" to "Uber",
            "VM-IRCTC" to "IRCTC",
            "HDFCBK" to "HDFC",
        )
        headers.forEach { (sender, brand) -> assertEquals(sender, brand, OtpBrands.fromSender(sender)) }
    }

    @Test
    fun `unknown headers show their code in title case, kept short`() {
        assertEquals("Tatapl", OtpBrands.fromSender("VM-TATAPL-S"))
        assertEquals("Abcdefghijkl", OtpBrands.fromSender("VM-ABCDEFGHIJKLMNOP"))
    }

    @Test
    fun `phone numbers and short codes have no brand`() {
        assertNull(OtpBrands.fromSender("+919812345678"))
        assertNull(OtpBrands.fromSender("57575"))
        assertNull(OtpBrands.fromSender("AX-123456"))
    }

    @Test
    fun `names in message text tidy to their usual form`() {
        assertEquals("HDFC", OtpBrands.tidy("HDFC Bank"))
        assertEquals("GPay", OtpBrands.tidy("Google Pay"))
        assertEquals("Flipkart", OtpBrands.tidy("FLIPKART"))
        assertEquals("Delhivery", OtpBrands.tidy("DELHIVERY"))
        assertEquals("BHIM", OtpBrands.tidy("BHIM"))
    }
}
