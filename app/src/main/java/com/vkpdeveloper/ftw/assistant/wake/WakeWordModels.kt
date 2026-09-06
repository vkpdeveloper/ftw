package com.vkpdeveloper.ftw.assistant.wake

import android.content.Context
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * The keyword spotting model, fetched on first enable rather than bundled. Four files totalling
 * about 6 MB would otherwise sit in every install for a feature most people leave off.
 */
object WakeWordModels {
    private const val BASE_URL =
        "https://www.modelscope.cn/models/pkufool/" +
            "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01/resolve/master"

    private data class ModelFile(val name: String, val bytes: Long, val sha256: String)

    private val files =
        listOf(
            ModelFile(
                "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                4807159,
                "1e721676515bcd42a186979733981213c66c80db680e1cc582dfedf3be76e678",
            ),
            ModelFile(
                "decoder-epoch-12-avg-2-chunk-16-left-64.onnx",
                1063189,
                "f61ebd3eed3773a44d088d53dfae92dbb6aec4839f4dcaee2d402414741663a3",
            ),
            ModelFile(
                "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                163380,
                "eae9da0c7e1e6c6a3f4cc42d167899c388f6c6701b94cb96320e4f55df79624c",
            ),
            ModelFile(
                "tokens.txt",
                5006,
                "fd2ded4050a55d2b1578870ba8697d02371980217806b7558bd0a5cc60f3ba53",
            ),
        )

    /**
     * "ACTIVATE" as the model's own BPE tokens, not as a word: this recogniser matches token
     * sequences. The leading character is U+2581, sentencepiece's word boundary marker.
     */
    private const val KEYWORD_TOKENS = "▁ ACT IV ATE"
    private const val BOOSTING_SCORE = 2.0f
    private const val TRIGGER_THRESHOLD = 0.25f

    const val DOWNLOAD_BYTES = 6038734L

    fun directory(context: Context): File = File(context.filesDir, "kws")

    fun encoder(context: Context) = File(directory(context), files[0].name)

    fun decoder(context: Context) = File(directory(context), files[1].name)

    fun joiner(context: Context) = File(directory(context), files[2].name)

    fun tokens(context: Context) = File(directory(context), files[3].name)

    fun keywords(context: Context) = File(directory(context), "keywords.txt")

    fun keywordsFileContent(): String = "$KEYWORD_TOKENS :$BOOSTING_SCORE #$TRIGGER_THRESHOLD\n"

    /** True only when every model file is present at its exact expected size. */
    fun ready(context: Context): Boolean =
        files.all { File(directory(context), it.name).length() == it.bytes } &&
            keywords(context).length() > 0

    /**
     * Downloads anything missing and writes the keywords file. Each file lands in a temp file and
     * is renamed only after its checksum matches, so a half-written model can never be loaded.
     */
    suspend fun download(context: Context, onProgress: (Int) -> Unit = {}): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val directory = directory(context)
                directory.mkdirs()
                val client = OkHttpClient()
                var downloaded = 0L
                for (file in files) {
                    val target = File(directory, file.name)
                    if (target.length() == file.bytes) {
                        downloaded += file.bytes
                        onProgress(percent(downloaded))
                        continue
                    }
                    target.delete()
                    fetch(client, file, target)
                    downloaded += file.bytes
                    onProgress(percent(downloaded))
                }
                keywords(context).writeText(keywordsFileContent())
            }
        }

    private fun percent(downloaded: Long) =
        (100 * downloaded / DOWNLOAD_BYTES).toInt().coerceIn(0, 100)

    private fun fetch(client: OkHttpClient, file: ModelFile, target: File) {
        val partial = File(target.parentFile, "${file.name}.part")
        partial.delete()
        try {
            val request = Request.Builder().url("$BASE_URL/${file.name}").build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code} for ${file.name}")
                val body = response.body ?: error("Empty response for ${file.name}")
                partial.outputStream().use { output -> body.byteStream().copyTo(output) }
            }
            if (partial.length() != file.bytes) {
                error("${file.name} was ${partial.length()} bytes, expected ${file.bytes}")
            }
            if (sha256(partial) != file.sha256) error("${file.name} failed its checksum")
            if (!partial.renameTo(target)) error("Couldn't move ${file.name} into place")
        } finally {
            partial.delete()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun delete(context: Context) {
        directory(context).deleteRecursively()
    }
}
