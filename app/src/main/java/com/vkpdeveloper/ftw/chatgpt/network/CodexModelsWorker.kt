package com.vkpdeveloper.ftw.chatgpt.network

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.vkpdeveloper.ftw.chatgpt.auth.CodexAuthRepository
import com.vkpdeveloper.ftw.chatgpt.auth.CodexCredentialStore
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

internal fun codexMetadataHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .callTimeout(30, TimeUnit.SECONDS)
    .readTimeout(20, TimeUnit.SECONDS)
    .build()

class CodexModelsWorker internal constructor(
    context: Context,
    parameters: WorkerParameters,
    private val client: OkHttpClient,
) : CoroutineWorker(context, parameters) {
    constructor(context: Context, parameters: WorkerParameters) : this(context, parameters, codexMetadataHttpClient())

    override suspend fun doWork(): Result {
        if (!Prefs(applicationContext).chatGptEnabled) return Result.success()
        val auth = CodexAuthRepository(CodexCredentialStore(applicationContext), client)
        return try {
            if (auth.currentAccount() == null) return Result.success()
            CodexModelsRepository(
                applicationContext,
                CodexAuthenticatedClient(client, auth),
                CodexModelsRepository.CLIENT_VERSION,
            ).refresh(forceRefresh = true)
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        internal const val WORK_NAME = "chatgpt-models-refresh"

        fun sync(context: Context) {
            val manager = WorkManager.getInstance(context)
            if (!Prefs(context).chatGptEnabled) {
                manager.cancelUniqueWork(WORK_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<CodexModelsWorker>(1, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            manager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
