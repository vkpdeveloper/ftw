package com.vkpdeveloper.ftw.helper

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Calendar

class ExchangeRatesWorker(appContext: Context, workerParams: WorkerParameters) : CoroutineWorker(appContext, workerParams) {

    private val prefs = Prefs(applicationContext)

    override suspend fun doWork(): Result = coroutineScope {
        try {
            val rates = fetchExchangeRates()
            if (rates.isNotEmpty()) {
                prefs.exchangeRatesJson = rates
                prefs.exchangeRatesLastUpdated = System.currentTimeMillis()
                Result.success()
            } else {
                Result.retry()
            }
        } catch (e: Exception) {
            e.printStackTrace()
            Result.retry()
        }
    }

    private suspend fun fetchExchangeRates(): String = withContext(Dispatchers.IO) {
        try {
            if (BuildConfig.EXCHANGE_RATE_API_KEY.isBlank()) return@withContext ""
            val url = "https://v6.exchangerate-api.com/v6/${BuildConfig.EXCHANGE_RATE_API_KEY}/latest/USD"
            val response = java.net.URL(url).readText()
            val json = JSONObject(response)
            
            if (json.getString("result") == "success") {
                json.getJSONObject("conversion_rates").toString()
            } else {
                ""
            }
        } catch (e: Exception) {
            e.printStackTrace()
            ""
        }
    }

    companion object {
        fun shouldFetchRates(prefs: Prefs): Boolean {
            val lastUpdated = prefs.exchangeRatesLastUpdated
            if (lastUpdated == 0L) return true

            val now = Calendar.getInstance()
            val lastUpdate = Calendar.getInstance().apply { timeInMillis = lastUpdated }

            return now.get(Calendar.DAY_OF_YEAR) != lastUpdate.get(Calendar.DAY_OF_YEAR) ||
                   now.get(Calendar.YEAR) != lastUpdate.get(Calendar.YEAR)
        }
    }
}
