package com.vkpdeveloper.ftw.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScamCheckTest {
    @Test
    fun theUsualIndianScamsAreFlagged() {
        assertEquals(
            "asks you to call an unknown number",
            ScamCheck.reason("VM-PWRSUP", "Dear customer, your electricity will be cut tonight at 9:30 pm. Call 98450 21776 now to update your bill."),
        )
        assertEquals("has a shortened link", ScamCheck.reason("+91 70123 45678", "Your parcel is on hold. Pay Rs 25 at bit.ly/3xYz to release it"))
        assertEquals(
            "the link is not the real site",
            ScamCheck.reason("JD-ALERTS", "Your KYC has expired, account will be blocked. Update at www.kyc-verify.top/now"),
        )
        assertEquals(
            "pushes you to act through a link or number",
            ScamCheck.reason("JD-ALERTS", "Your KYC has expired and your account will be blocked today. Update now 9845021776"),
        )
    }

    @Test
    fun realBankTextsAndPeopleAreLeftAlone() {
        assertNull(ScamCheck.reason("AX-HDFCBK", "Rs 450 spent on card XX4821 at Zepto on 07-11."))
        assertNull(ScamCheck.reason("AD-HDFCBK-S", "Your OTP is valid for 10 minutes. Do not share it with anyone. -HDFC Bank"))
        // A saved contact asking for a call is just a friend.
        assertNull(ScamCheck.reason("Amma", "Call me on 98450 21776 when free"))
    }
}
