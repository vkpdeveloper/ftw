package com.vkpdeveloper.ftw.otp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Almost every message here is synthetic: common Indian bank, app and service
 * phrasings with made-up codes, amounts, cards and references. The HDFC
 * "Sent Rs." alerts follow a real near-miss shape with every personal digit
 * rewritten. The Venn login code is real and long expired, kept as sent.
 */
class OtpParserTest {

    private data class Case(val sender: String, val body: String, val code: String, val brand: String?)

    private val codes = listOf(
        // Banks
        Case("AD-HDFCBK-T", "OTP is 482913 for txn of INR 2,450.00 at AMAZON on HDFC Bank card ending 4417. Valid till 10:42. Do not share OTP for security reasons.", "482913", "Amazon"),
        Case("VM-ICICIB-S", "482913 is OTP for INR 1,299.00 at FLIPKART on your ICICI Bank Credit Card XX7781. OTPs are SECRET. DO NOT share OTP with anyone.", "482913", "Flipkart"),
        Case("JD-SBIOTP", "OTP for login to SBI YONO is 73195046. Do not share it with anyone. -SBI", "73195046", "SBI"),
        Case("AX-AXISBK-S", "Your OTP for transaction of INR 3,000.00 at Swiggy on Axis Bank Card XX2210 is 615204. Do not share this OTP with anyone.", "615204", "Swiggy"),
        Case("VK-KOTAKB-S", "482913 is the OTP for transaction of INR 500.00 on your Kotak Bank Debit Card ending 3321 at Zepto. OTP valid for 5 mins.", "482913", "Kotak"),
        Case("AD-SBIINB-S", "Dear Customer, OTP for your SBI Net Banking login is 90412736. It is valid for 5 minutes. Do not share. -SBI", "90412736", "SBI"),
        Case("VM-IDFCFB-S", "Your IDFC FIRST Bank OTP is 448210. Valid for 3 minutes. Do not share with anyone.", "448210", "IDFC"),
        Case("BP-YESBNK-S", "482913 is your OTP for YES BANK Netbanking login. Valid for 180 secs.", "482913", "Yes Bank"),
        Case("VM-INDUSB-S", "OTP for IndusInd Bank Credit Card txn of Rs 899.00 at Myntra is 551027. Do not share.", "551027", "IndusInd"),
        Case("AD-PNBSMS-S", "Your one time password for PNB ONE login is 683102. Valid for 10 min. Do not share with anyone. -PNB", "683102", "PNB"),
        Case("VM-CANBNK-S", "Canara Bank: Your OTP for fund transfer is 703115. Do not share it with anyone.", "703115", "Canara"),
        Case("JK-BOBTXN-S", "Dear BOB Customer, 482913 is the OTP for your transaction of Rs 1500 at Uber. Never share your OTP.", "482913", "BOB"),
        Case("AD-AMEXIN-S", "Your American Express One-Time Password is 4829. Never share it.", "4829", "Amex"),
        Case("VM-HDFCBK-S", "Your HDFC Bank NetBanking OTP is 482 913. Do not share it with anyone.", "482 913", "HDFC"),
        Case("AD-AXISBK-S", "OTP:661902 for Axis Mobile login. Valid for 3 minutes. -Axis Bank", "661902", "Axis"),
        Case("VM-SBIINB-S", "OTP for SBI Card txn of Rs.4,999.00 at CROMA is 48291736. Do not share.", "48291736", "SBI"),
        Case("AD-HDFCBK-S", "OTP for NetSafe card txn is 482913. Do not share.", "482913", "HDFC"),
        Case("HDFCBK", "Your OTP is 551902.", "551902", "HDFC"),
        Case("VM-FEDBNK-S", "Dear Customer, 702214 is the One Time Password (OTP) to register for FedMobile. Valid for 5 minutes.", "702214", "Federal"),
        Case("AD-RBLBNK-S", "Use 300418 as your login code for RBL MyBank. Do not share it with anyone.", "300418", "RBL"),
        // UPI and wallets
        Case("VM-PHONPE-S", "<#> 48291 is your PhonePe verification code. Do not share it with anyone. aBcD1eF2gH3", "48291", "PhonePe"),
        Case("AD-IPAYTM-S", "482913 is your Paytm verification code. Never share it with anyone, not even Paytm employees.", "482913", "Paytm"),
        Case("VM-GOOGLE-S", "G-482913 is your Google Pay verification code.", "482913", "GPay"),
        Case("AD-MOBIKW-T", "Your MobiKwik OTP is 7314. Valid for 10 minutes. Do not share it with anyone.", "7314", "MobiKwik"),
        Case("VM-CREDIN-S", "1937 is your OTP to log in to CRED. Do not share this with anyone.", "1937", "CRED"),
        Case("AD-NPCIBH-S", "Your BHIM UPI OTP is 482913. Do not share it with anyone.", "482913", "BHIM"),
        // Food and shopping
        Case("VM-SWIGGY-S", "<#> 482913 is your Swiggy OTP. Please do not share it with anyone. KjM5oN2pQr8", "482913", "Swiggy"),
        Case("JD-ZOMATO-S", "4821 is your OTP to log in to Zomato. Valid for 10 minutes. Do not share it with anyone.", "4821", "Zomato"),
        Case("AD-AMAZON-S", "482913 is your Amazon OTP. Do not share it with anyone.", "482913", "Amazon"),
        Case("VM-AMAZON-S", "Your Amazon order #407-1234567-7654321 will be delivered today. Share OTP 5812 with the delivery agent.", "5812", "Amazon"),
        Case("JD-FLPKRT-S", "Your OTP for Flipkart login is 482913 and is valid for 30 mins. Please DO NOT share this OTP with anyone.", "482913", "Flipkart"),
        Case("VM-MYNTRA-S", "<#> Use 482913 as OTP to sign in to Myntra. Do not share it with anyone. 7GhJ2kLm9Pq", "482913", "Myntra"),
        Case("AD-MEESHO-S", "482913 is your OTP for Meesho. Do not share this code with anyone.", "482913", "Meesho"),
        Case("VM-NYKAA-S", "Nykaa: Your verification code is 7720. It expires in 10 minutes.", "7720", "Nykaa"),
        Case("JD-BLNKIT-S", "4831 is your Blinkit login OTP. Do not share it with anyone.", "4831", "Blinkit"),
        Case("AD-ZEPTON-S", "Your Zepto OTP is 901274. Valid for 10 min.", "901274", "Zepto"),
        Case("VM-BIGBSK-S", "Dear Customer, 3392 is the OTP for your bigbasket login.", "3392", "BigBasket"),
        Case("VM-SWIGGY-S", "Your Swiggy order is out for delivery. Share OTP 4417 with your delivery partner to receive it.", "4417", "Swiggy"),
        Case("JD-ZEPTON-S", "Your OTP-904417 for Zepto login. Do not share.", "904417", "Zepto"),
        Case("VM-DUNZOO-S", "<#> Your Dunzo OTP is 3318 fA9+kLmQ2xR", "3318", "Dunzo"),
        // Travel
        Case("VM-IRCTC", "OTP for IRCTC login is 482913. Do not share with anyone.", "482913", "IRCTC"),
        Case("VM-IRCTC", "482913 is the OTP for booking ticket on IRCTC for PNR 4521897630. Valid for 10 minutes.", "482913", "IRCTC"),
        Case("AD-UBERIN-S", "Your Uber code is 4821. Never share this code.", "4821", "Uber"),
        Case("VM-OLACAB-S", "4821 is your OTP for Ola login. Do not share with anyone.", "4821", "Ola"),
        Case("JD-RAPIDO-S", "Your Rapido login OTP is 2290. Do not share it with anyone.", "2290", "Rapido"),
        Case("VM-MMTRIP-S", "482913 is your MakeMyTrip OTP. Please do not share it with anyone.", "482913", "MakeMyTrip"),
        Case("VM-INDIGO-S", "482913 is the OTP for your IndiGo booking. Do not share.", "482913", "IndiGo"),
        Case("AD-AIRIND-S", "Your Air India verification code is 557301. It expires in 10 minutes.", "557301", "Air India"),
        Case("VM-GOIBBO-S", "Your Goibibo OTP is 8821. Valid for 15 minutes.", "8821", "Goibibo"),
        Case("AD-AKASAA-S", "Use 619204 to verify your Akasa Air account. This code expires in 10 minutes.", "619204", "Akasa"),
        // Big tech and messaging, often from plain numbers
        Case("22000", "G-482913 is your Google verification code.", "482913", "Google"),
        Case("57575", "Your WhatsApp code: 482-913\n\nDon't share this code with others\n4sgLq1p5sV6", "482-913", "WhatsApp"),
        Case("57575", "Your WhatsApp Business code: 718-204\nDon't share this code with others", "718-204", "WhatsApp"),
        Case("59039", "Use 4829137 as Microsoft account security code", "4829137", "Microsoft"),
        Case("+18885550133", "Your Apple Account code is: 482913. Don't share it with anyone.\n\n@apple.com #482913 %apple.com", "482913", "Apple"),
        Case("32665", "694201 is your Instagram code. Don't share it.", "694201", "Instagram"),
        Case("Telegram", "Telegram code: 48291\n\nYou can also tap on this link to log in:\nhttps://t.me/login/48291", "48291", "Telegram"),
        Case("32665", "FB-482913 is your Facebook code", "482913", "Facebook"),
        Case("898287", "Your Discord verification code is: 482913", "482913", "Discord"),
        Case("VM-LNKDIN-S", "Your LinkedIn verification code is 482913.", "482913", "LinkedIn"),
        // Government, telecom, investing
        Case("VM-UIDAI-S", "Your Aadhaar OTP for authentication is 482913. Valid for 10 minutes. Do not share. -UIDAI", "482913", "Aadhaar"),
        Case("VM-DLOCKR-S", "482913 is your OTP for DigiLocker. Valid for 10 minutes.", "482913", "DigiLocker"),
        Case("AD-EPFOHO-S", "Your OTP for EPFO login is 739104. Do not share.", "739104", "EPFO"),
        Case("VM-ZERODH-S", "482913 is your Zerodha Kite login OTP. Do not share it.", "482913", "Zerodha"),
        Case("JD-GROWWI-S", "Your Groww OTP is 4821", "4821", "Groww"),
        Case("AD-AIRTEL-S", "482913 is the OTP to log in to Airtel Thanks app. Valid for 5 min.", "482913", "Airtel"),
        Case("VM-JIOINF-S", "Your security code is 482913. Do not share it with anyone.", "482913", "Jio"),
        // Hindi and Hinglish
        Case("AD-HDFCBK-S", "आपका ओटीपी 482913 है। इसे किसी के साथ साझा न करें। - HDFC Bank", "482913", "HDFC"),
        Case("VM-SWIGGY-S", "Swiggy: आपका सत्यापन कोड 4821 है। किसी से साझा न करें।", "4821", "Swiggy"),
        Case("VM-PAYTMB-S", "Aapka Paytm OTP 482913 hai. Ise kisi ke saath share na karein.", "482913", "Paytm"),
        Case("AD-ZOMATO-S", "Aapka Zomato login code 7731 hai. Kisi ko na batayein.", "7731", "Zomato"),
        Case("JD-OLACAB-S", "Ola ride ke liye aapka code 4821 hai", "4821", "Ola"),
        // Other shapes and senders
        Case("VM-KOOAPP-S", "Your verification code is K7Q2M9. It expires in 10 minutes.", "K7Q2M9", "Kooapp"),
        Case("56767", "Your verification code is 4821.", "4821", null),
        // Real, sent from a numeric route on 0.0.63: SMS Retriever form with the app hash on its own line.
        Case("56161702", "<#>Your Venn Login verification code is: 712061\nPB4eZdEbMPO", "712061", "Venn"),
        Case("+919812345678", "482913 is your OTP. Do not share it.", "482913", null),
        Case("VM-TATAPL-S", "482913 is your one time password. Do not share it.", "482913", "Tatapl"),
        Case("VM-TATAPL-S", "Your Tata Play OTP is 482913.", "482913", "Tata Play"),
        Case("VM-SOMEBK-S", "Your PIN for login is 4821. Do not share it.", "4821", "Somebk"),
        Case("VM-VAULTX-S", "Your passcode is 7302. It works once.", "7302", "Vaultx"),
        Case("VM-SECURA-S", "Your 2FA code is 482913", "482913", "Secura"),
        Case("+919812345678", "Bhai OTP bata de jaldi, 4821 aaya hoga", "4821", null),
        Case("AD-HDFCBK-S", "Dear Customer, Your OTP for HDFC Bank Credit Card ending 4417 is 482913 for INR 2,000.00 at Myntra on 06-11-26 10:42:11. Valid for 10 mins.", "482913", "HDFC"),
        Case("VM-ICICIB-S", "Do not share OTP with anyone. ICICI Bank never asks for OTP. OTP for txn of INR 1,000.00 is 551902.", "551902", "ICICI"),
        Case("VM-FOOBAR-S", "Your OTP is 1234 and your order no is 5678", "1234", "Foobar"),
        Case("AD-AXISBK-S", "AXIS BANK: OTP 482913 for e-mandate registration of Rs 999 with NETFLIX. Do not share.", "482913", "Axis"),
    )

    private val notCodes = listOf(
        // Real near-miss shape (HDFC UPI alerts), every personal digit rewritten
        "AD-HDFCBK-T" to "Sent Rs.240.00\nFrom HDFC Bank A/C *5521\nTo RAHUL STORES\nOn 02/10/26\nRef 512036914477\nNot You?\nCall 18002586161/SMS BLOCK UPI to 7308080808",
        "AD-HDFCBK-T" to "Sent Rs.1,180.00\nFrom HDFC Bank A/C *5521\nTo Swiggy\nOn 07/10/26\nRef 512947205531\nNot You?\nCall 18002586161/SMS BLOCK UPI to 7308080808",
        "AD-HDFCBK-T" to "Sent Rs.65.00\nFrom HDFC Bank A/C *5521\nTo AMIT KUMAR\nOn 08/10/26\nRef 513388210064\nNot You?\nCall 18002586161/SMS BLOCK UPI to 7308080808",
        "AD-HDFCBK-T" to "Sent Rs.4,999.00\nFrom HDFC Bank A/C *5521\nTo Amazon Pay\nOn 21/10/26\nRef 514771039826\nNot You?\nCall 18002586161/SMS BLOCK UPI to 7308080808",
        // Other alerts
        "AD-HDFCBK-S" to "Rs.1,240.00 debited from A/c XX5521 on 06-11-26 to VPA swiggy@icici (UPI Ref No 512345678901). Not you? Call 18002586161",
        "VM-ICICIB-S" to "Rs.25,000.00 credited to A/c XX5521 on 06-11-26 by NEFT. Avl Bal Rs.48,210.55",
        "AD-HDFCBK-S" to "Avl Bal in A/c XX5521 is Rs 48,210.55 on 06-NOV-26 10:42. Never share your OTP, PIN or CVV with anyone. -HDFC Bank",
        "VM-SBIINB-S" to "Your OTP is valid for 10 minutes. Do not share it with anyone.",
        "AD-HDFCBK-S" to "Never share your OTP. HDFC Bank never asks for OTP. Call 1800 202 6161 to report fraud.",
        "VM-AXISBK-S" to "OTP request for card ending 4417 was blocked. Call 18001234567 if this was not you.",
        "VM-AXISBK-S" to "SMS BLOCK 4417 to 7308080808 to block your card. Never share OTP.",
        "AD-KOTAKB-S" to "OTP not to be shared. Your a/c no. XXXXXX5521 debited Rs 500.",
        "VM-SBIINB-S" to "Your UPI PIN was changed successfully on 06-11-26. If not done by you call 18002586161.",
        "AD-ICICIB-S" to "OTP for Rs 4821 payment will be sent shortly.",
        "VM-HDFCBK-S" to "Your OTP request on 06 Nov 2026 failed. Try again.",
        "AD-HDFCBK-S" to "Login OTP sent at 10:42. Didn't request it? Call 1800 419 5555.",
        "VM-HDFCBK-S" to "Do not share OTP. For help call 9876543210 or 1800-209-4324.",
        "VM-PAYTMB-S" to "Your OTP has expired. Request a new one.",
        "VM-ICICIB-S" to "INR 12,500.00 spent on ICICI Bank Card XX4417 on 06-Nov-26 at AMAZON. Avl Lmt: INR 1,20,000.00. Not you? Call 18001080 or SMS BLOCK 4417 to 9215676766",
        "VM-HDFCBK-S" to "Your NetBanking login was successful on 06/11/26 at 10:42. Not you? Call 18002586161. Never share OTP.",
        "VM-PAYTMB-S" to "Rs 2000 received in your Paytm wallet from 9812345678. Balance Rs 12450",
        // Orders and tracking
        "VM-AMAZON-S" to "Your order 40512345 has been shipped via Delhivery. Track with AWB 1234567890.",
        "VM-SWIGGY-S" to "Your order #40512 is out for delivery. OTP will be shared by the agent.",
        "VM-SWIGGY-S" to "Your Swiggy order 48291 is on the way",
        "VM-AMAZON-S" to "Your Amazon order 405-1234567-7654321 has been delivered. Rate your experience.",
        "VM-IRCTC" to "Your PNR 4521897630 is confirmed. Train 12951 dep 16:25.",
        "VM-IRCTC" to "Your ticket for train 12951 on 06-Nov is confirmed. Coach B2 seat 34.",
        // Promos and other codes
        "VM-SWIGGY-S" to "Flat 50% OFF on Swiggy! Use code SWIGGY50. No OTP needed for UPI payments under Rs 500.",
        "VM-PHONPE-S" to "Use promo code 2024 to get Rs 100 cashback",
        "VM-CREDIN-S" to "Your referral code is VAIBH42. Share it to earn rewards.",
        "VM-ZOMATO-S" to "Coupon code 4821 applied! You saved Rs 120.",
        "VM-MYNTRA-S" to "Use code FLAT150 on your next order. Offer valid till Sunday.",
        "AD-HDFCBK-S" to "Branch IFSC code HDFC0001234",
        "VM-DLHVRY-S" to "Delivery to PIN code 560102 scheduled for today.",
        // Bills, rides, recharges
        "VM-UBERIN-S" to "Your Uber trip receipt: Rs 245.00 for a 12 km ride on 06 Nov 2026.",
        "AD-JIOINF-S" to "Recharge of Rs 299 successful for 9876543210. Validity 28 days. Txn ID 2611061234",
        "VM-BESCOM-S" to "Bill of Rs 1,820 for consumer no 40123456 due on 15-11-2026.",
        "VM-DLOCKR-S" to "Your verification is pending. Upload documents by 15-11-2026.",
    )

    @Test
    fun `finds the code and brand in common one-time code messages`() {
        val misses = codes.mapNotNull { case ->
            val got = OtpParser.parse(case.sender, case.body)
            val want = Otp(case.code, case.brand)
            if (got == want) null else "${case.sender}: wanted $want, got $got\n  ${case.body}"
        }
        assertTrue("${misses.size} of ${codes.size} wrong:\n" + misses.joinToString("\n"), misses.isEmpty())
    }

    @Test
    fun `ignores alerts, references, orders and promos`() {
        val misses = notCodes.mapNotNull { (sender, body) ->
            OtpParser.parse(sender, body)?.let { "$sender: wanted nothing, got $it\n  $body" }
        }
        assertTrue("${misses.size} of ${notCodes.size} wrong:\n" + misses.joinToString("\n"), misses.isEmpty())
    }

    @Test
    fun `copies digits only from a code sent with a separator`() {
        assertEquals("482913", Otp("482-913", "WhatsApp").copyText)
        assertEquals("482913", Otp("482 913", "HDFC").copyText)
        assertEquals("482913", Otp("482913", "HDFC").copyText)
        assertEquals("K7Q2M9", Otp("K7Q2M9", null).copyText)
    }
}
