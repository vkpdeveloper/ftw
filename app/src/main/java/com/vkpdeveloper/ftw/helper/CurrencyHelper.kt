package com.vkpdeveloper.ftw.helper

import java.text.DecimalFormat

object CurrencyHelper {
    private val exchangeRates = mapOf(
        "USD" to 1.0,
        "EUR" to 0.92,
        "GBP" to 0.79,
        "INR" to 83.12,
        "JPY" to 149.50,
        "CNY" to 7.24,
        "AUD" to 1.53,
        "CAD" to 1.36,
        "CHF" to 0.88,
        "SGD" to 1.34,
        "AED" to 3.67,
        "SAR" to 3.75,
        "KRW" to 1320.0,
        "MXN" to 17.15,
        "BRL" to 4.97,
        "RUB" to 89.50,
        "ZAR" to 18.65,
        "THB" to 35.50,
        "NZD" to 1.64,
        "HKD" to 7.82,
        "SEK" to 10.45,
        "NOK" to 10.65,
        "DKK" to 6.87,
        "PLN" to 3.98,
        "TRY" to 32.15,
        "IDR" to 15650.0,
        "MYR" to 4.72,
        "PHP" to 55.80,
        "VND" to 24350.0,
        "PKR" to 281.50,
        "BDT" to 109.50,
        "EGP" to 30.90,
        "NGN" to 770.0,
        "GHS" to 12.35,
        "KES" to 153.50,
        "TZS" to 2510.0,
        "UGX" to 3780.0,
        "LKR" to 325.0,
        "NPR" to 133.0,
        "MMK" to 2100.0,
        "KHR" to 4100.0,
        "LAK" to 20750.0,
        "BND" to 1.34,
        "FJD" to 2.23,
        "PGK" to 3.75,
        "SBD" to 8.40,
        "TOP" to 2.35,
        "VUV" to 119.0,
        "WST" to 2.73,
        "XPF" to 110.0,
        "IQD" to 1310.0,
        "IRR" to 42000.0,
        "SYP" to 13000.0,
        "YER" to 250.0,
        "MAD" to 10.05,
        "TND" to 3.12,
        "DZD" to 134.50,
        "MAD" to 10.05,
        "CZK" to 22.75,
        "HUF" to 355.0,
        "RON" to 4.58,
        "BGN" to 1.80,
        "HRK" to 6.95,
        "RSD" to 108.0,
        "MKD" to 56.75,
        "BAM" to 1.80,
        "UAH" to 37.50,
        "KZT" to 450.0,
        "GEL" to 2.68,
        "AMD" to 405.0,
        "AZN" to 1.70,
        "BYN" to 3.27,
        "UZS" to 12350.0,
        "KGS" to 89.50,
        "TJS" to 10.95,
        "TMT" to 3.50,
        "MNT" to 3420.0,
        "AFN" to 73.50,
    )

    private val currencySymbols = mapOf(
        "USD" to "$", "EUR" to "€", "GBP" to "£", "INR" to "₹", "JPY" to "¥",
        "CNY" to "¥", "AUD" to "A$", "CAD" to "C$", "CHF" to "CHF", "SGD" to "S$",
        "AED" to "AED", "SAR" to "SAR", "KRW" to "₩", "MXN" to "MX$", "BRL" to "R$",
        "RUB" to "₽", "ZAR" to "R", "THB" to "฿", "NZD" to "NZ$", "HKD" to "HK$",
        "SEK" to "kr", "NOK" to "kr", "DKK" to "kr", "PLN" to "zł", "TRY" to "₺",
        "IDR" to "Rp", "MYR" to "RM", "PHP" to "₱", "VND" to "₫", "PKR" to "₨",
        "BDT" to "৳", "EGP" to "E£", "NGN" to "₦", "GHS" to "₵", "KES" to "KSh",
        "TZS" to "TSh", "UGX" to "USh", "LKR" to "Rs", "NPR" to "Rs", "MMK" to "K",
        "KHR" to "៛", "LAK" to "₭", "BND" to "B$", "FJD" to "FJ$", "PGK" to "K",
        "SBD" to "SI$", "TOP" to "T$", "VUV" to "VT", "WST" to "WS$", "XPF" to "₣"
    )

    private val currencyNames = mapOf(
        "USD" to "US Dollar", "EUR" to "Euro", "GBP" to "British Pound", "INR" to "Indian Rupee",
        "JPY" to "Japanese Yen", "CNY" to "Chinese Yuan", "AUD" to "Australian Dollar",
        "CAD" to "Canadian Dollar", "CHF" to "Swiss Franc", "SGD" to "Singapore Dollar",
        "AED" to "UAE Dirham", "SAR" to "Saudi Riyal", "KRW" to "South Korean Won",
        "MXN" to "Mexican Peso", "BRL" to "Brazilian Real", "RUB" to "Russian Ruble",
        "ZAR" to "South African Rand", "THB" to "Thai Baht", "NZD" to "New Zealand Dollar",
        "HKD" to "Hong Kong Dollar", "SEK" to "Swedish Krona", "NOK" to "Norwegian Krone",
        "DKK" to "Danish Krone", "PLN" to "Polish Zloty", "TRY" to "Turkish Lira",
        "IDR" to "Indonesian Rupiah", "MYR" to "Malaysian Ringgit", "PHP" to "Philippine Peso",
        "VND" to "Vietnamese Dong", "PKR" to "Pakistani Rupee", "BDT" to "Bangladeshi Taka",
        "EGP" to "Egyptian Pound", "NGN" to "Nigerian Naira", "GHS" to "Ghanaian Cedi",
        "KES" to "Kenyan Shilling", "TZS" to "Tanzanian Shilling", "UGX" to "Ugandan Shilling",
        "LKR" to "Sri Lankan Rupee", "NPR" to "Nepalese Rupee", "MMK" to "Myanmar Kyat",
        "KHR" to "Cambodian Riel", "LAK" to "Lao Kip", "BND" to "Brunei Dollar",
        "FJD" to "Fijian Dollar", "PGK" to "Papua New Guinean Kina", "SBD" to "Solomon Islands Dollar",
        "TOP" to "Tongan Paanga", "VUV" to "Vanuatu Vatu", "WST" to "Samoan Tala",
        "XPF" to "CFP Franc", "IQD" to "Iraqi Dinar", "IRR" to "Iranian Rial",
        "SYP" to "Syrian Pound", "YER" to "Yemeni Rial", "MAD" to "Moroccan Dirham",
        "TND" to "Tunisian Dinar", "DZD" to "Algerian Dinar", "CZK" to "Czech Koruna",
        "HUF" to "Hungarian Forint", "RON" to "Romanian Leu", "BGN" to "Bulgarian Lev",
        "HRK" to "Croatian Kuna", "RSD" to "Serbian Dinar", "MKD" to "Macedonian Denar",
        "BAM" to "Bosnia Mark", "UAH" to "Ukrainian Hryvnia", "KZT" to "Kazakhstani Tenge",
        "GEL" to "Georgian Lari", "AMD" to "Armenian Dram", "AZN" to "Azerbaijani Manat",
        "BYN" to "Belarusian Ruble", "UZS" to "Uzbek Som", "KGS" to "Kyrgystani Som",
        "TJS" to "Tajik Somoni", "TMT" to "Turkmenistani Manat", "MNT" to "Mongolian Tugrik",
        "AFN" to "Afghan Afghani"
    )

    fun parseAndConvert(query: String): com.vkpdeveloper.ftw.data.SearchResult.Currency? {
        val normalized = query.trim().lowercase()
        
        val patterns = listOf(
            Regex("^(\\d+(?:\\.\\d+)?)\\s*([a-z]+)\\s+(?:to|in)\\s+([a-z]+)$"),
            Regex("^(\\d+(?:\\.\\d+)?)\\s*([a-z]+)\\s+([a-z]+)$"),
            Regex("^convert\\s+(\\d+(?:\\.\\d+)?)\\s*([a-z]+)\\s+(?:to|in)\\s+([a-z]+)$")
        )

        for (pattern in patterns) {
            val match = pattern.find(normalized) ?: continue
            
            val amountStr = match.groupValues[1]
            val fromCurr = match.groupValues[2].uppercase()
            val toCurr = match.groupValues[3].uppercase()

            val amount = amountStr.toDoubleOrNull() ?: continue
            val fromCode = findCurrencyCode(fromCurr) ?: continue
            val toCode = findCurrencyCode(toCurr) ?: continue

            val result = convert(amount, fromCode, toCode) ?: continue

            return com.vkpdeveloper.ftw.data.SearchResult.Currency(
                fromAmount = amount,
                fromCurrency = fromCode,
                toCurrency = toCode,
                result = formatResult(result)
            )
        }
        
        return null
    }

    private fun findCurrencyCode(input: String): String? {
        val upperInput = input.uppercase()
        
        if (exchangeRates.containsKey(upperInput)) {
            return upperInput
        }
        
        for ((code, name) in currencyNames) {
            if (name.lowercase().contains(input.lowercase()) || code.lowercase() == input.lowercase()) {
                return code
            }
        }
        
        for (code in exchangeRates.keys) {
            if (code.lowercase().startsWith(input.lowercase())) {
                return code
            }
        }
        
        return null
    }

    private fun convert(amount: Double, from: String, to: String): Double? {
        val fromRate = exchangeRates[from] ?: return null
        val toRate = exchangeRates[to] ?: return null
        
        val usdAmount = amount / fromRate
        return usdAmount * toRate
    }

    private fun formatResult(value: Double): String {
        val df = DecimalFormat("#,##0.00")
        return df.format(value)
    }

    fun getSymbol(currencyCode: String): String {
        return currencySymbols[currencyCode.uppercase()] ?: currencyCode
    }
}
