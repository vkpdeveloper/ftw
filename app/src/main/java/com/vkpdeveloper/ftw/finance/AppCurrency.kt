package com.vkpdeveloper.ftw.finance

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vkpdeveloper.ftw.data.Prefs
import java.text.DecimalFormat
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale
import kotlin.math.roundToLong

/**
 * The launcher-wide display currency. This is purely a *presentation* choice:
 * switching it only changes the symbol/grouping shown across the Finance UI,
 * glance bar, reports and notifications — it never touches stored transaction
 * amounts, so changing currency loses no data. Each stored [MoneyTransaction]
 * keeps its own captured ISO code separately.
 *
 * The selection is persisted to [Prefs.appCurrency] and mirrored to `config.json`
 * (via the appearance block) so it survives backup/restore. The default is
 * detected once from the device locale.
 */
data class AppCurrency(
    val code: String,
    val symbol: String,
    val displayName: String,
) {
    /** `symbol` + locale-grouped amount, e.g. `₹1,200` or `$1,200.50`. */
    fun format(amount: Double, decimals: Int = 0): String {
        val grouped = if (decimals <= 0) {
            NumberFormat.getNumberInstance(Locale.getDefault()).format(amount.roundToLong())
        } else {
            DecimalFormat("#,##0." + "0".repeat(decimals)).format(amount)
        }
        return "$symbol$grouped"
    }

    companion object {
        /** Comprehensive list; common currencies first. Codes mirror [com.vkpdeveloper.ftw.helper.CurrencyHelper]. */
        val ALL: List<AppCurrency> = listOf(
            AppCurrency("INR", "₹", "Indian Rupee"),
            AppCurrency("USD", "$", "US Dollar"),
            AppCurrency("EUR", "€", "Euro"),
            AppCurrency("GBP", "£", "British Pound"),
            AppCurrency("JPY", "¥", "Japanese Yen"),
            AppCurrency("CNY", "¥", "Chinese Yuan"),
            AppCurrency("AUD", "A$", "Australian Dollar"),
            AppCurrency("CAD", "C$", "Canadian Dollar"),
            AppCurrency("CHF", "Fr", "Swiss Franc"),
            AppCurrency("SGD", "S$", "Singapore Dollar"),
            AppCurrency("AED", "د.إ", "UAE Dirham"),
            AppCurrency("SAR", "﷼", "Saudi Riyal"),
            AppCurrency("KRW", "₩", "South Korean Won"),
            AppCurrency("MXN", "$", "Mexican Peso"),
            AppCurrency("BRL", "R$", "Brazilian Real"),
            AppCurrency("RUB", "₽", "Russian Ruble"),
            AppCurrency("ZAR", "R", "South African Rand"),
            AppCurrency("THB", "฿", "Thai Baht"),
            AppCurrency("NZD", "NZ$", "New Zealand Dollar"),
            AppCurrency("HKD", "HK$", "Hong Kong Dollar"),
            AppCurrency("SEK", "kr", "Swedish Krona"),
            AppCurrency("NOK", "kr", "Norwegian Krone"),
            AppCurrency("DKK", "kr", "Danish Krone"),
            AppCurrency("PLN", "zł", "Polish Zloty"),
            AppCurrency("TRY", "₺", "Turkish Lira"),
            AppCurrency("IDR", "Rp", "Indonesian Rupiah"),
            AppCurrency("MYR", "RM", "Malaysian Ringgit"),
            AppCurrency("PHP", "₱", "Philippine Peso"),
            AppCurrency("VND", "₫", "Vietnamese Dong"),
            AppCurrency("PKR", "₨", "Pakistani Rupee"),
            AppCurrency("BDT", "৳", "Bangladeshi Taka"),
            AppCurrency("EGP", "E£", "Egyptian Pound"),
            AppCurrency("NGN", "₦", "Nigerian Naira"),
            AppCurrency("GHS", "₵", "Ghanaian Cedi"),
            AppCurrency("KES", "KSh", "Kenyan Shilling"),
            AppCurrency("TZS", "TSh", "Tanzanian Shilling"),
            AppCurrency("UGX", "USh", "Ugandan Shilling"),
            AppCurrency("LKR", "₨", "Sri Lankan Rupee"),
            AppCurrency("NPR", "₨", "Nepalese Rupee"),
            AppCurrency("MMK", "K", "Myanmar Kyat"),
            AppCurrency("ILS", "₪", "Israeli Shekel"),
            AppCurrency("CZK", "Kč", "Czech Koruna"),
            AppCurrency("HUF", "Ft", "Hungarian Forint"),
            AppCurrency("RON", "lei", "Romanian Leu"),
            AppCurrency("UAH", "₴", "Ukrainian Hryvnia"),
            AppCurrency("KZT", "₸", "Kazakhstani Tenge"),
            AppCurrency("MAD", "د.م.", "Moroccan Dirham"),
            AppCurrency("IQD", "ع.د", "Iraqi Dinar"),
            AppCurrency("IRR", "﷼", "Iranian Rial"),
        )

        private val byCode: Map<String, AppCurrency> = ALL.associateBy { it.code }

        val DEFAULT: AppCurrency = byCode.getValue("INR")

        fun fromCode(code: String?): AppCurrency? =
            code?.uppercase()?.let { byCode[it] }

        /** Best-effort currency for the device locale; falls back to [DEFAULT]. */
        fun detect(context: Context): AppCurrency {
            val locale = runCatching {
                context.resources.configuration.locales[0]
            }.getOrDefault(Locale.getDefault())
            val code = runCatching { Currency.getInstance(locale).currencyCode }.getOrNull()
            return fromCode(code) ?: DEFAULT
        }
    }
}

/**
 * Live display-currency selection as Compose snapshot state — mirrors the
 * [com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController] pattern, so calling
 * [select] recomposes everything that reads [selected] in real time.
 *
 * Compose code should read [selected]/[format]. Background code (receivers,
 * report generators, the glance bar) should call [resolve]/[symbol]/[format]
 * with a [Prefs] so it works even before the activity has run [init].
 */
object CurrencyController {
    var selected by mutableStateOf(AppCurrency.DEFAULT)
        private set

    /** Seed from prefs; detect + persist a default the first time. */
    fun init(context: Context, prefs: Prefs) {
        val saved = prefs.appCurrency
        selected = if (saved.isBlank()) {
            AppCurrency.detect(context).also { prefs.appCurrency = it.code }
        } else {
            AppCurrency.fromCode(saved) ?: AppCurrency.DEFAULT
        }
    }

    fun select(prefs: Prefs, currency: AppCurrency) {
        prefs.appCurrencySettled = true
        if (selected.code == currency.code) return
        prefs.appCurrency = currency.code
        selected = currency
    }

    /**
     * The phone's language guesses the currency, so an English (US) phone in
     * India shows dollars. Until the user picks one, the first bank text's
     * currency wins.
     */
    fun adoptFromBank(prefs: Prefs, code: String) {
        if (prefs.appCurrencySettled) return
        val currency = AppCurrency.fromCode(code) ?: return
        prefs.appCurrencySettled = true
        prefs.appCurrency = currency.code
        selected = currency
    }

    /** Compose: realtime symbol/format. */
    val symbol: String get() = selected.symbol
    fun format(amount: Double, decimals: Int = 0): String = selected.format(amount, decimals)

    /** Background: read straight from prefs (no activity/init needed). */
    fun resolve(prefs: Prefs): AppCurrency =
        AppCurrency.fromCode(prefs.appCurrency) ?: AppCurrency.DEFAULT

    fun symbolFor(prefs: Prefs): String = resolve(prefs).symbol
    fun format(prefs: Prefs, amount: Double, decimals: Int = 0): String =
        resolve(prefs).format(amount, decimals)
}
