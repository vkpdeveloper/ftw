package com.vkpdeveloper.ftw.backup.drive

import android.util.Log
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.backup.archive.BackupArchiver
import com.vkpdeveloper.ftw.backup.auth.DriveAuthException
import com.vkpdeveloper.ftw.backup.auth.DriveAuthorizer
import com.vkpdeveloper.ftw.chatgpt.network.await
import com.vkpdeveloper.ftw.chatgpt.network.requireBodyText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Drive REST v3, hand-rolled over OkHttp — matching how the AI integration
 * talks to its backend, and avoiding a GMS dependency plus the ProGuard keep
 * rules a reflective JSON mapper would need under `minifyEnabled true`.
 *
 * Everything lives in the hidden `appDataFolder` space: invisible in the Drive
 * web UI, wiped if the user disconnects the app from their Google account, and
 * reachable with the non-sensitive `drive.appdata` scope (so no Google app
 * review).
 *
 * One sharp edge worth knowing: `appDataFolder` is scoped per *Cloud project*,
 * not per OAuth client, so debug and release builds share one folder. Every
 * upload is tagged with `appProperties.applicationId` and [listBackups] filters
 * on it, otherwise a debug build's prune would delete real backups.
 */
class DriveApi(
    private val client: OkHttpClient,
    private val authorizer: DriveAuthorizer,
) {

    suspend fun account(): DriveAccount = withContext(Dispatchers.IO) {
        // `fields` is mandatory on about.get. drive.appdata authorizes it, so
        // this needs no extra scope — and it is the only way to learn the email,
        // since we never request `openid`.
        val request = Request.Builder()
            .url("$DRIVE_V3/about?fields=${enc("user(emailAddress,displayName)")}")
            .get()
        execute(request).use { response ->
            val user = JSONObject(response.requireBodyText()).getJSONObject("user")
            DriveAccount(
                emailAddress = user.optString("emailAddress"),
                displayName = user.optString("displayName").takeIf(String::isNotBlank),
            )
        }
    }

    suspend fun listBackups(pageSize: Int = 30): List<DriveFile> = withContext(Dispatchers.IO) {
        val query = listQuery()
        val fields = "files(id,name,size,createdTime,appProperties),nextPageToken"
        val request = Request.Builder()
            .url(
                "$DRIVE_V3/files?spaces=appDataFolder" +
                    "&q=${enc(query)}" +
                    "&orderBy=${enc("createdTime desc")}" +
                    "&pageSize=$pageSize" +
                    "&fields=${enc(fields)}",
            )
            .get()
        execute(request).use { response ->
            val files = JSONObject(response.requireBodyText()).optJSONArray("files") ?: JSONArray()
            (0 until files.length())
                .map { files.getJSONObject(it) }
                .map(::parseFile)
                .filter { BackupArchiver.isBackupName(it.name) }
                // Keep debug builds from listing (and pruning) release backups.
                .filter { it.applicationId == null || it.applicationId == BuildConfig.APPLICATION_ID }
        }
    }

    /**
     * Resumable upload. Chosen over multipart because it is restartable at a
     * byte offset — with chat history and quick-logs in the payload an archive
     * can reach several MB, and a dropped mobile connection shouldn't cost the
     * whole transfer. The confirmed offset also drives the progress UI.
     */
    suspend fun upload(
        archive: File,
        name: String,
        onProgress: (percent: Int) -> Unit = {},
    ): DriveFile = withContext(Dispatchers.IO) {
        val total = archive.length()
        val sessionUri = beginResumableSession(name, total)

        var offset = 0L
        var offsetQueries = 0
        var stalledRounds = 0
        var rounds = 0
        var uploaded: DriveFile? = null

        while (uploaded == null) {
            // Every round must either move the offset or be a recovery attempt.
            // Without this a server answering 308 with a non-advancing Range
            // would spin forever — and callTimeout is disabled, so nothing else
            // would ever stop it.
            if (rounds++ > MAX_ROUNDS) {
                throw DriveException("Upload made no progress", statusCode = 0)
            }

            // Drive already has every byte: the final response was lost in
            // transit rather than the upload failing. Ask for the file instead
            // of PUTting a zero-length chunk, whose Content-Range would be
            // inverted and rejected.
            if (offset >= total && total > 0L) {
                uploaded = fetchMetadata(sessionUri, total)
                    ?: throw DriveException("Upload finished but Drive returned no file", statusCode = 0)
                break
            }

            val chunk = minOf(total - offset, CHUNK_BYTES)
            val request = Request.Builder()
                .url(sessionUri)
                .put(FileChunkBody(archive, offset, chunk))
                .header("Content-Range", contentRange(offset, chunk, total))
                .build()

            val response = try {
                client.newCall(request).await()
            } catch (error: IOException) {
                // Network dropped mid-chunk: ask Drive how much it actually kept
                // and resume from there rather than restarting the transfer.
                if (offsetQueries++ >= MAX_OFFSET_QUERIES) throw error
                offset = queryOffset(sessionUri, total) ?: throw error
                null
            }

            response?.use {
                when {
                    it.isSuccessful -> uploaded = parseFile(JSONObject(it.requireBodyText()))
                    // 308 Resume Incomplete: Range holds the confirmed bytes.
                    it.code == 308 -> {
                        // No Range header means Drive stored *nothing* of that
                        // chunk. Assuming otherwise would skip real bytes and
                        // upload a truncated archive that still looks valid.
                        val confirmed = it.header("Range")
                            ?.substringAfter('-', "")
                            ?.toLongOrNull()
                            ?.plus(1)
                        if (confirmed == null || confirmed <= offset) {
                            if (stalledRounds++ >= MAX_STALLED_ROUNDS) {
                                throw DriveException("Drive stopped accepting the upload", statusCode = 308)
                            }
                        } else {
                            stalledRounds = 0
                            offset = confirmed
                            onProgress(((offset * 100) / total.coerceAtLeast(1)).toInt().coerceIn(0, 99))
                        }
                    }
                    else -> throw DriveException.from(it.code, it.requireBodyText())
                }
            }
        }

        onProgress(100)
        // The loop only exits with a file assigned; the compiler can't see that
        // across the break.
        requireNotNull(uploaded) { "Upload loop exited without a Drive file" }
    }

    /**
     * A zero-byte archive can't be chunked; `bytes 0--1/0` is malformed. Send
     * the empty-body form Drive documents for it instead.
     */
    private fun contentRange(offset: Long, chunk: Long, total: Long): String =
        if (total == 0L) "bytes */0" else "bytes $offset-${offset + chunk - 1}/$total"

    /** Re-ask the session for the finished file after a lost final response. */
    private suspend fun fetchMetadata(sessionUri: String, total: Long): DriveFile? {
        val request = Request.Builder()
            .url(sessionUri)
            .put(ByteArray(0).toRequestBody(null))
            .header("Content-Range", "bytes */$total")
            .build()
        return runCatching {
            client.newCall(request).await().use { response ->
                if (response.isSuccessful) parseFile(JSONObject(response.requireBodyText())) else null
            }
        }.getOrNull()
    }

    suspend fun download(fileId: String, destination: File): File = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$DRIVE_V3/files/$fileId?alt=media")
            .get()
        execute(request).use { response ->
            // Stream to disk: an archive can be multiple MB and must never be
            // materialised as a ByteArray on a low-memory device.
            val source = response.body?.byteStream() ?: throw DriveException(
                "Drive returned an empty body for $fileId",
                statusCode = response.code,
            )
            destination.outputStream().use { output -> source.use { it.copyTo(output) } }
        }
        destination
    }

    suspend fun delete(fileId: String) = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("$DRIVE_V3/files/$fileId").delete()
        execute(request).close()
    }

    /**
     * Keep the newest [keep] archives. Failures are logged and swallowed by the
     * caller: cleanup trouble must never fail an otherwise-good backup.
     */
    suspend fun prune(keep: Int = KEEP_BACKUPS) = withContext(Dispatchers.IO) {
        val stale = listBackups().drop(keep)
        stale.forEach { file ->
            runCatching { delete(file.id) }
                .onFailure { Log.w(TAG, "Could not prune ${file.name}", it) }
        }
    }

    // ── internals ────────────────────────────────────────────────────────────

    private suspend fun beginResumableSession(name: String, total: Long): String {
        val metadata = JSONObject()
            .put("name", name)
            .put("parents", JSONArray().put("appDataFolder"))
            .put("mimeType", ZIP_MIME)
            .put(
                "appProperties",
                JSONObject()
                    .put("schema", "1")
                    .put("appVersionCode", BuildConfig.VERSION_CODE.toString())
                    .put("appVersionName", BuildConfig.VERSION_NAME)
                    .put("applicationId", BuildConfig.APPLICATION_ID),
            )
        val request = Request.Builder()
            .url("$UPLOAD_V3/files?uploadType=resumable&fields=${enc("id,name,size,createdTime,appProperties")}")
            .post(metadata.toString().toRequestBody(JSON))
            .header("X-Upload-Content-Type", ZIP_MIME)
            .header("X-Upload-Content-Length", total.toString())
        return execute(request).use { response ->
            response.header("Location") ?: throw DriveException(
                "Drive did not return an upload session",
                statusCode = response.code,
            )
        }
    }

    // A Content-Range of "bytes <star>/<total>" asks Drive how many bytes it
    // actually has, so an interrupted upload resumes instead of restarting.
    private suspend fun queryOffset(sessionUri: String, total: Long): Long? {
        val request = Request.Builder()
            .url(sessionUri)
            .put(ByteArray(0).toRequestBody(null))
            .header("Content-Range", "bytes */$total")
            .build()
        return runCatching {
            client.newCall(request).await().use { response ->
                when {
                    response.isSuccessful -> total
                    response.code == 308 -> response.header("Range")
                        ?.substringAfter('-', "")
                        ?.toLongOrNull()
                        ?.plus(1)
                        ?: 0L
                    else -> null
                }
            }
        }.getOrNull()
    }

    /**
     * Attach a bearer token and run the call, retrying once on 401.
     *
     * Play Services caches access tokens, so a 401 usually means the cached one
     * went stale rather than that the grant is gone. Dropping it from the cache
     * and asking again mints a fresh token with no user interaction.
     */
    private suspend fun execute(builder: Request.Builder): Response {
        val token = authorizer.accessToken()
            ?: throw DriveAuthException("Not signed in to Google Drive")
        val first = client.newCall(
            builder.header("Authorization", "Bearer $token").build(),
        ).await()
        if (first.code != 401) return first.orThrow()
        first.close()

        authorizer.invalidate(token)
        val refreshed = authorizer.accessToken()
            ?: throw DriveAuthException("Google Drive access expired. Connect again.")
        return client.newCall(
            builder.header("Authorization", "Bearer $refreshed").build(),
        ).await().orThrow()
    }

    private fun Response.orThrow(): Response {
        if (isSuccessful) return this
        val body = requireBodyText()
        close()
        throw DriveException.from(code, body)
    }

    private fun parseFile(json: JSONObject): DriveFile {
        val properties = json.optJSONObject("appProperties")
        return DriveFile(
            id = json.getString("id"),
            name = json.optString("name"),
            sizeBytes = json.optString("size").toLongOrNull() ?: 0L,
            createdTimeMs = parseRfc3339(json.optString("createdTime")),
            appVersionName = properties?.optString("appVersionName")?.takeIf(String::isNotBlank),
            applicationId = properties?.optString("applicationId")?.takeIf(String::isNotBlank),
        )
    }

    private fun parseRfc3339(value: String): Long = runCatching {
        SimpleDateFormat(RFC_3339, Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .parse(value)
            ?.time
            ?: 0L
    }.getOrDefault(0L)

    private fun enc(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())

    /** Streams a window of a file so a chunk is never held in memory. */
    private class FileChunkBody(
        private val file: File,
        private val offset: Long,
        private val length: Long,
    ) : RequestBody() {
        override fun contentType() = ZIP_MIME.toMediaType()

        override fun contentLength(): Long = length

        override fun writeTo(sink: okio.BufferedSink) {
            file.inputStream().use { input ->
                input.channel.position(offset)
                val buffer = ByteArray(64 * 1024)
                var written = 0L
                while (written < length) {
                    val want = minOf(buffer.size.toLong(), length - written).toInt()
                    val read = input.read(buffer, 0, want)
                    if (read == -1) break
                    sink.write(buffer, 0, read)
                    written += read
                }
            }
        }
    }

    companion object {
        const val KEEP_BACKUPS = 5

        /** Finds backups under the current name and the one FTW used, so old ones still restore. */
        internal fun listQuery(): String =
            BackupArchiver.NAME_PREFIXES.joinToString(" or ", prefix = "(", postfix = ")") { "name contains '$it'" } +
                " and trashed = false"

        private const val TAG = "DriveApi"
        private const val DRIVE_V3 = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD_V3 = "https://www.googleapis.com/upload/drive/v3"
        private const val ZIP_MIME = "application/zip"
        private const val RFC_3339 = "yyyy-MM-dd'T'HH:mm:ss.SSSXXX"

        /** Must be a multiple of 256 KiB for every chunk but the last. */
        private const val CHUNK_BYTES = 4L * 1024 * 1024
        private const val MAX_OFFSET_QUERIES = 3

        /** Consecutive 308s that confirmed no new bytes before giving up. */
        private const val MAX_STALLED_ROUNDS = 3

        /** Hard backstop on the upload loop. Generous: ~256 MiB at 4 MiB chunks. */
        private const val MAX_ROUNDS = 64

        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
