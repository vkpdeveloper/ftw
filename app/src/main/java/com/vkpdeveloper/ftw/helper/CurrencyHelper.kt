package com.vkpdeveloper.ftw.helper

import android.content.Context
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.data.SearchResult
import org.json.JSONObject
import java.text.DecimalFormat

object CurrencyHelper {

    // ─── Code ↔ name dictionary ────────────────────────────────────────────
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

    /** Friendly names users actually type. Maps any of these to a code. */
    private val friendlyAliases: Map<String, String> = mapOf(
        // generic
        "dollar" to "USD", "dollars" to "USD", "buck" to "USD", "bucks" to "USD",
        "usd" to "USD", "us dollar" to "USD", "us dollars" to "USD",
        "euro" to "EUR", "euros" to "EUR",
        "pound" to "GBP", "pounds" to "GBP", "sterling" to "GBP",
        "rupee" to "INR", "rupees" to "INR", "rs" to "INR", "inr" to "INR",
        "yen" to "JPY",
        "yuan" to "CNY", "renminbi" to "CNY", "rmb" to "CNY",
        "won" to "KRW",
        "ruble" to "RUB", "rubles" to "RUB", "rouble" to "RUB", "roubles" to "RUB",
        "real" to "BRL", "reais" to "BRL",
        "peso" to "MXN", "pesos" to "MXN",
        "franc" to "CHF", "francs" to "CHF",
        "dirham" to "AED", "dirhams" to "AED",
        "riyal" to "SAR", "riyals" to "SAR",
        "lira" to "TRY",
        "rupiah" to "IDR",
        "ringgit" to "MYR",
        "baht" to "THB",
        "rand" to "ZAR",
        "krona" to "SEK", "kronor" to "SEK",
        "krone" to "NOK", "kroner" to "NOK",
        "zloty" to "PLN",
        "forint" to "HUF",
        "shekel" to "ILS", "shekels" to "ILS",
        // localised dollar synonyms
        "aud" to "AUD", "cad" to "CAD", "nzd" to "NZD", "sgd" to "SGD", "hkd" to "HKD",
    )

    private val fallbackRates = mapOf(
        "USD" to 1.0, "EUR" to 0.92, "GBP" to 0.79, "INR" to 83.12, "JPY" to 149.50,
        "CNY" to 7.24, "AUD" to 1.53, "CAD" to 1.36, "CHF" to 0.88, "SGD" to 1.34,
        "AED" to 3.67, "SAR" to 3.75, "KRW" to 1320.0, "MXN" to 17.15, "BRL" to 4.97,
        "RUB" to 89.50, "ZAR" to 18.65, "THB" to 35.50, "NZD" to 1.64, "HKD" to 7.82,
        "SEK" to 10.45, "NOK" to 10.65, "DKK" to 6.87, "PLN" to 3.98, "TRY" to 32.15,
        "IDR" to 15650.0, "MYR" to 4.72, "PHP" to 55.80, "VND" to 24350.0, "PKR" to 281.50,
        "BDT" to 109.50, "EGP" to 30.90, "NGN" to 770.0, "GHS" to 12.35, "KES" to 153.50,
        "TZS" to 2510.0, "UGX" to 3780.0, "LKR" to 325.0, "NPR" to 133.0, "MMK" to 2100.0,
        "KHR" to 4100.0, "LAK" to 20750.0, "BND" to 1.34, "FJD" to 2.23, "PGK" to 3.75,
        "SBD" to 8.40, "TOP" to 2.35, "VUV" to 119.0, "WST" to 2.73, "XPF" to 110.0,
        "IQD" to 1310.0, "IRR" to 42000.0, "SYP" to 13000.0, "YER" to 250.0, "MAD" to 10.05,
        "TND" to 3.12, "DZD" to 134.50, "CZK" to 22.75, "HUF" to 355.0, "RON" to 4.58,
        "BGN" to 1.80, "HRK" to 6.95, "RSD" to 108.0, "MKD" to 56.75, "BAM" to 1.80,
        "UAH" to 37.50, "KZT" to 450.0, "GEL" to 2.68, "AMD" to 405.0, "AZN" to 1.70,
        "BYN" to 3.27, "UZS" to 12350.0, "KGS" to 89.50, "TJS" to 10.95, "TMT" to 3.50,
        "MNT" to 3420.0, "AFN" to 73.50, "ILS" to 3.69,
    )

    private val currencySymbols = mapOf(
        "$" to "USD", "€" to "EUR", "£" to "GBP", "¥" to "JPY", "₹" to "INR",
        "₩" to "KRW", "₽" to "RUB", "฿" to "THB", "₺" to "TRY", "₦" to "NGN",
        "₨" to "PKR", "₫" to "VND", "৳" to "BDT", "₪" to "ILS",
    )

    private var cachedRates: Map<String, Double>? = null

    // Built once: this runs on every search keystroke.
    private val conversionPatterns = listOf(
        // amount fromCurr (to|in|=>|->) toCurr
        Regex("^(.+?)\\s+([\\p{L}]+)\\s+(?:to|in|->|=>)\\s+([\\p{L}]+)$"),
        // convert amount fromCurr (to|in) toCurr
        Regex("^convert\\s+(.+?)\\s+([\\p{L}]+)\\s+(?:to|in)\\s+([\\p{L}]+)$"),
        // amount fromCurr toCurr
        Regex("^(.+?)\\s+([\\p{L}]+)\\s+([\\p{L}]+)$"),
    )
    private val suffixRegex = Regex("^(.+?)([kmb])$", RegexOption.IGNORE_CASE)
    private val arithmeticRegex = Regex("^[\\d\\s\\+\\-\\*/().%^]+$")
    private val thousandsCommaRegex = Regex("(\\d),(?=\\d{3}(?:\\D|$))")
    private val symbolPatterns: List<Triple<Regex, Regex, String>> = currencySymbols.map { (symbol, code) ->
        val escaped = Regex.escape(symbol)
        Triple(
            Regex("$escaped(\\d+(?:\\.\\d+)?[kmbKMB]?)"),
            Regex("(\\d+(?:\\.\\d+)?[kmbKMB]?)$escaped"),
            code,
        )
    }

    /** Stored rates JSON and its parsed form; re-parsed only when the JSON changes. */
    @Volatile private var parsedStoredRates: Pair<String, Map<String, Double>>? = null

    // ─── Public API ────────────────────────────────────────────────────────

    fun parseAndConvert(query: String, context: Context? = null): SearchResult.Currency? {
        if (query.isBlank()) return null

        // 1. Strip thousand-separators ("1,000 USD" → "1000 USD") but only when
        //    they sit inside a number. Don't kill commas in free text.
        val deCommad = stripCommasInsideNumbers(query.trim())

        // 2. Replace ¤symbols with codes ($100 → 100 USD).
        val symbolised = preprocessSymbols(deCommad).lowercase()

        // 3. Try the structured patterns.
        for (pattern in conversionPatterns) {
            val match = pattern.find(symbolised) ?: continue
            val amountToken = match.groupValues[1].trim()
            val fromToken = match.groupValues[2].trim()
            val toToken = match.groupValues[3].trim()

            val amount = parseAmount(amountToken) ?: continue
            val fromCode = resolveCode(fromToken) ?: continue
            val toCode = resolveCode(toToken) ?: continue
            if (fromCode == toCode) continue

            val result = convert(amount, fromCode, toCode, context) ?: continue
            return SearchResult.Currency(
                fromAmount = amount,
                fromCurrency = fromCode,
                toCurrency = toCode,
                result = formatResult(result)
            )
        }
        return null
    }

    fun setExchangeRates(ratesJson: String) {
        if (ratesJson.isEmpty()) {
            cachedRates = null
            return
        }
        try {
            val json = JSONObject(ratesJson)
            val rates = mutableMapOf<String, Double>()
            json.keys().forEach { key -> json.getDouble(key).let { rates[key] = it } }
            cachedRates = rates
        } catch (e: Exception) {
            e.printStackTrace()
            cachedRates = null
        }
    }

    // ─── Amount parsing ────────────────────────────────────────────────────

    /**
     * Parses an amount expression. Supports:
     *  - plain numbers: "100", "1.5"
     *  - k/m/b suffixes: "5k", "1.2m", "0.5b"
     *  - simple arithmetic: "10+5", "100*1.05", "(20-5)/2"
     */
    private fun parseAmount(token: String): Double? {
        if (token.isBlank()) return null

        // Handle k/m/b suffix
        val (numericPart, multiplier) = suffixRegex.matchEntire(token)?.let {
            it.groupValues[1] to when (it.groupValues[2].lowercase()) {
                "k" -> 1_000.0
                "m" -> 1_000_000.0
                "b" -> 1_000_000_000.0
                else -> 1.0
            }
        } ?: (token to 1.0)

        // First try a plain number.
        numericPart.trim().toDoubleOrNull()?.let { return it * multiplier }

        // Then fall back to an arithmetic expression.
        if (!numericPart.matches(arithmeticRegex)) return null
        return runCatching { Calculator.evaluateMath(numericPart) }
            .getOrNull()
            ?.takeIf { it.isFinite() }
            ?.times(multiplier)
    }

    private fun stripCommasInsideNumbers(input: String): String {
        // 1,234.56 → 1234.56 ; leaves "hello, world" alone
        return thousandsCommaRegex.replace(input, "$1")
    }

    private fun preprocessSymbols(query: String): String {
        if (currencySymbols.keys.none { it in query }) return query
        var result = query
        for ((before, after, code) in symbolPatterns) {
            result = before.replace(result) { mr -> "${mr.groupValues[1]} $code" }
            result = after.replace(result) { mr -> "${mr.groupValues[1]} $code" }
        }
        return result
    }

    // ─── Currency code resolution ──────────────────────────────────────────

    private fun resolveCode(input: String): String? {
        if (input.isBlank()) return null
        val upper = input.uppercase()
        val lower = input.lowercase()

        // Direct hit on rates map (case-insensitive code).
        if (getExchangeRates().containsKey(upper)) return upper
        if (fallbackRates.containsKey(upper)) return upper

        // Friendly alias.
        friendlyAliases[lower]?.let { return it }

        // Substring match against full names.
        for ((code, name) in currencyNames) {
            if (name.lowercase() == lower || name.lowercase().contains(lower) && lower.length >= 4) {
                return code
            }
        }

        // 3-letter prefix match in the rates map.
        if (input.length in 2..3) {
            for (code in (getExchangeRates().keys + fallbackRates.keys)) {
                if (code.lowercase().startsWith(lower)) return code
            }
        }

        return null
    }

    // ─── Conversion ────────────────────────────────────────────────────────

    private fun getExchangeRates(): Map<String, Double> = cachedRates ?: emptyMap()

    private fun convert(amount: Double, from: String, to: String, context: Context?): Double? {
        if (context == null) {
            val rates = cachedRates ?: fallbackRates
            return convertWithRates(amount, from, to, rates)
        }

        val ratesJson = Prefs(context).exchangeRatesJson
        if (ratesJson.isEmpty()) {
            triggerExchangeRateFetch(context)
            // Use fallback rates so we always show *something* until network
            // returns. The result is still useful as a first approximation.
            return convertWithRates(amount, from, to, fallbackRates)
        }

        return try {
            val rates = parsedStoredRates?.takeIf { it.first == ratesJson }?.second
                ?: parseRates(ratesJson).also { parsedStoredRates = ratesJson to it }
            convertWithRates(amount, from, to, rates)
                ?: convertWithRates(amount, from, to, fallbackRates)
        } catch (e: Exception) {
            e.printStackTrace()
            convertWithRates(amount, from, to, fallbackRates)
        }
    }

    private fun parseRates(ratesJson: String): Map<String, Double> {
        val json = JSONObject(ratesJson)
        val rates = mutableMapOf<String, Double>()
        json.keys().forEach { key -> json.getDouble(key).let { rates[key] = it } }
        return rates
    }

    private fun convertWithRates(
        amount: Double,
        from: String,
        to: String,
        rates: Map<String, Double>,
    ): Double? {
        val fromRate = rates[from] ?: return null
        val toRate = rates[to] ?: return null
        if (fromRate == 0.0) return null
        val usdAmount = amount / fromRate
        return usdAmount * toRate
    }

    private fun triggerExchangeRateFetch(context: Context) {
        try {
            val workManager = androidx.work.WorkManager.getInstance(context)
            val constraints = androidx.work.Constraints.Builder()
                .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                .build()
            val request = androidx.work.OneTimeWorkRequestBuilder<ExchangeRatesWorker>()
                .setConstraints(constraints)
                .build()
            // Unique: a currency query re-runs on every keystroke and used to queue a fetch each time.
            workManager.enqueueUniqueWork(
                RATES_FETCH_ONCE_WORK,
                androidx.work.ExistingWorkPolicy.KEEP,
                request,
            )
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private const val RATES_FETCH_ONCE_WORK = "exchange_rates_fetch_once"

    private fun formatResult(value: Double): String {
        val df = if (value >= 100) DecimalFormat("#,##0.00") else DecimalFormat("#,##0.0000")
        return df.format(value)
    }
}
