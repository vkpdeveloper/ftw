package com.vkpdeveloper.ftw.update

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.Link
import com.vkpdeveloper.ftw.link.ScreenMirror
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Updates the full build from GitHub releases. The repo is private, so the
 * site reads the latest release for us ([UpdateManifest.ENDPOINT]) and
 * redirects to the APK.
 *
 * Checks run on app start (at most every few hours) and from [UpdateWorker]
 * twice a day; those download only on an unmetered network. A downloaded APK
 * is checked (SHA-256, package, signing certificate, newer version) before
 * Android's installer sees it. Nothing installs on its own: the person taps
 * Install, here or on the "ready" notification, and Android asks them to
 * confirm. No notification while the phone is sharing its screen, on a call
 * or moving a file to or from a computer.
 */
object AppUpdater {
    private const val TAG = "AppUpdater"
    private const val DIR = "updates"
    private const val MAX_APK_BYTES = 300L * 1024 * 1024
    private const val SPACE_MARGIN = 20L * 1024 * 1024

    sealed interface State {
        data object Idle : State
        /** A manual check on a debug or branch build, which never updates itself. */
        data object NotSelfUpdating : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val manifest: UpdateManifest) : State
        data class Downloading(val manifest: UpdateManifest, val percent: Int) : State
        data class Ready(val manifest: UpdateManifest) : State
        data class Installing(val manifest: UpdateManifest) : State
        /** [ready]: the checked APK is still there, so trying again installs rather than downloads. */
        data class Failed(val problem: UpdateProblem, val manifest: UpdateManifest?, val ready: Boolean = false) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val checkLock = Mutex()
    private val downloadLock = Mutex()
    @Volatile private var restored = false

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    val selfUpdating: Boolean get() = UpdatePolicy.selfUpdating(BuildConfig.VERSION_NAME, BuildConfig.DEBUG)

    /** The site's last answer, if there was one. */
    fun latest(context: Context): UpdateManifest? = UpdateManifest.parse(Prefs(context).updateLatestJson)

    /** Picks up where a previous process left off: a known newer version, maybe already downloaded. */
    fun restore(context: Context) {
        if (restored) return
        restored = true
        if (!selfUpdating) return
        val manifest = latest(context)
        _state.value = when {
            manifest == null -> State.Idle
            !UpdateVersion.isNewer(manifest.version, BuildConfig.VERSION_NAME) -> {
                // Installed (or older): its download has done its job.
                clearDownloads(context)
                State.UpToDate
            }
            readyFile(context, manifest) != null -> State.Ready(manifest)
            else -> State.Available(manifest)
        }
    }

    fun onAppStart(context: Context) {
        val app = context.applicationContext
        restore(app)
        if (!selfUpdating) {
            UpdateWorker.cancel(app)
            return
        }
        val prefs = Prefs(app)
        if (!prefs.updateAutoCheck) {
            UpdateWorker.cancel(app)
            return
        }
        UpdateWorker.schedule(app)
        scope.launch {
            if (UpdatePolicy.startCheckDue(prefs.updateCheckedAt, System.currentTimeMillis())) automatic(app)
            else notifyIfReady(app)
        }
    }

    fun setAutomatic(context: Context, on: Boolean) {
        val app = context.applicationContext
        Prefs(app).updateAutoCheck = on
        if (on && selfUpdating) UpdateWorker.schedule(app) else UpdateWorker.cancel(app)
    }

    /** Settings > Updates > Check for updates. */
    fun checkNow(context: Context) {
        val app = context.applicationContext
        scope.launch {
            if (check(app, manual = true) is State.Available) download(app, manual = true)
        }
    }

    /** Download, or Try again after a download went wrong. Any network: the person asked. */
    fun downloadNow(context: Context) {
        val app = context.applicationContext
        scope.launch { download(app, manual = true) }
    }

    /** App start and [UpdateWorker]: check, download on an unmetered network, then say it's ready. */
    suspend fun automatic(context: Context) {
        if (!selfUpdating || !Prefs(context).updateAutoCheck) return
        if (check(context, manual = false) is State.Available && UpdatePolicy.mayDownload(manual = false, metered = metered(context))) {
            download(context, manual = false)
        }
        notifyIfReady(context)
    }

    suspend fun check(context: Context, manual: Boolean): State = checkLock.withLock {
        restore(context)
        if (!selfUpdating) {
            if (manual) _state.value = State.NotSelfUpdating
            return@withLock _state.value
        }
        val before = _state.value
        if (before is State.Downloading || before is State.Installing) return@withLock before
        if (manual) _state.value = State.Checking
        val manifest = try {
            fetchManifest()
        } catch (e: IOException) {
            Log.w(TAG, "Check failed: ${e.javaClass.simpleName}")
            // An automatic check that fails says nothing; the next one tries again.
            _state.value = if (manual) State.Failed(UpdateProblem.NETWORK, null) else before
            return@withLock _state.value
        } catch (e: ServerAnswer) {
            Log.w(TAG, "Check failed: ${e.message}")
            _state.value = if (manual) State.Failed(UpdateProblem.SERVER, null) else before
            return@withLock _state.value
        }
        val prefs = Prefs(context)
        prefs.updateCheckedAt = System.currentTimeMillis()
        prefs.updateLatestJson = manifest.toJson().toString()
        val next = when {
            !UpdateVersion.isNewer(manifest.version, BuildConfig.VERSION_NAME) -> {
                clearDownloads(context)
                State.UpToDate
            }
            readyFile(context, manifest) != null -> State.Ready(manifest)
            else -> State.Available(manifest)
        }
        _state.value = next
        next
    }

    private class ServerAnswer(message: String) : Exception(message)

    private fun fetchManifest(): UpdateManifest {
        val request = Request.Builder().url(UpdateManifest.ENDPOINT).header("Accept", "application/json").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw ServerAnswer("HTTP ${response.code}")
            val text = response.body?.string() ?: throw ServerAnswer("Empty answer")
            return UpdateManifest.parse(text) ?: throw ServerAnswer("Unreadable answer")
        }
    }

    suspend fun download(context: Context, manual: Boolean): State {
        if (!downloadLock.tryLock()) return _state.value
        try {
            val manifest = when (val now = _state.value) {
                is State.Available -> now.manifest
                is State.Failed -> now.manifest?.takeIf { !now.ready }
                else -> null
            } ?: return _state.value
            if (!UpdatePolicy.mayDownload(manual, metered(context))) return _state.value
            _state.value = State.Downloading(manifest, 0)
            val problem = fetchApk(context, manifest) ?: verify(context, File(updatesDir(context), manifest.apkName), manifest)
            _state.value = if (problem != null) {
                clearDownloads(context)
                State.Failed(problem, manifest)
            } else {
                Prefs(context).updateReadyVersion = manifest.version
                State.Ready(manifest)
            }
            return _state.value
        } finally {
            downloadLock.unlock()
        }
    }

    /** Streams the APK into the app's own storage, hashing as it goes. Null when it arrived intact. */
    private fun fetchApk(context: Context, manifest: UpdateManifest): UpdateProblem? {
        val dir = updatesDir(context)
        clearDownloads(context)
        if (!dir.isDirectory && !dir.mkdirs()) return UpdateProblem.STORAGE
        if (dir.usableSpace < manifest.apkSize + SPACE_MARGIN) return UpdateProblem.STORAGE
        val part = File(dir, "${manifest.apkName}.part")
        val target = File(dir, manifest.apkName)
        try {
            client.newCall(Request.Builder().url(manifest.apkUrl).build()).execute().use { response ->
                if (!response.isSuccessful) return UpdateProblem.SERVER
                val body = response.body ?: return UpdateProblem.SERVER
                val total = body.contentLength().takeIf { it > 0 } ?: manifest.apkSize
                if (total > MAX_APK_BYTES) return UpdateProblem.SERVER
                val digest = MessageDigest.getInstance("SHA-256")
                var done = 0L
                var shown = -1
                part.outputStream().use { output ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            done += read
                            if (done > MAX_APK_BYTES) return UpdateProblem.SERVER
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            val percent = (done * 100 / total).toInt().coerceIn(0, 99)
                            if (percent != shown) {
                                shown = percent
                                _state.value = State.Downloading(manifest, percent)
                            }
                        }
                    }
                }
                if (hex(digest.digest()) != manifest.sha256) return UpdateProblem.CHECKSUM
                if (!part.renameTo(target)) return UpdateProblem.STORAGE
                return null
            }
        } catch (e: IOException) {
            Log.w(TAG, "Download failed: ${e.javaClass.simpleName}")
            return if (dir.usableSpace < SPACE_MARGIN) UpdateProblem.STORAGE else UpdateProblem.NETWORK
        } finally {
            part.delete()
        }
    }

    /** Everything [ApkCheck] needs, read from the file and from what is installed. */
    private fun verify(context: Context, file: File, manifest: UpdateManifest): UpdateProblem? {
        if (!file.isFile) return UpdateProblem.UNREADABLE
        val sha = runCatching { sha256(file) }.getOrNull() ?: return UpdateProblem.UNREADABLE
        val pm = context.packageManager
        val archive = runCatching { archiveInfo(pm, file.path) }.getOrNull()
        val apk = archive?.let {
            val (signers, history) = signers(it)
            ApkFacts(sha, it.packageName, it.versionName, signers, history)
        }
        val own = runCatching { ownInfo(pm, context.packageName) }.getOrNull() ?: return UpdateProblem.UNREADABLE
        val installed = InstalledApp(context.packageName, BuildConfig.VERSION_NAME, signers(own).first)
        return ApkCheck.problem(manifest.sha256, apk, installed)
    }

    /** Android 8+: the "Install unknown apps" switch for CalmOS. Older versions ask in the installer. */
    fun canInstallPackages(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.packageManager.canRequestPackageInstalls() else true

    /** Android's "Install unknown apps" page for CalmOS. */
    fun unknownAppsSettings(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS)
        }

    /** A screen share or phone control, a call, or a file moving to or from a computer. */
    fun busy(context: Context): Boolean {
        if (ScreenMirror.running != null || Link.streaming) return true
        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        return audio.mode == AudioManager.MODE_IN_CALL ||
            audio.mode == AudioManager.MODE_IN_COMMUNICATION ||
            audio.mode == AudioManager.MODE_RINGTONE
    }

    /**
     * The person tapped Install. Checks the file again, then hands it to
     * Android's installer, which asks them to confirm. Call only once
     * [canInstallPackages] is true.
     */
    fun install(context: Context) {
        val app = context.applicationContext
        val manifest = when (val now = _state.value) {
            is State.Ready -> now.manifest
            is State.Failed -> now.manifest?.takeIf { now.ready }
            else -> null
        } ?: return
        if (busy(app)) {
            _state.value = State.Failed(UpdateProblem.BUSY, manifest, ready = true)
            return
        }
        _state.value = State.Installing(manifest)
        UpdateNotifier.clear(app)
        scope.launch {
            val file = readyFile(app, manifest)
            if (file == null) {
                _state.value = State.Available(manifest)
                return@launch
            }
            val problem = verify(app, file, manifest)
            if (problem != null) {
                clearDownloads(app)
                _state.value = State.Failed(problem, manifest)
                return@launch
            }
            try {
                commit(app, file)
            } catch (e: Exception) {
                Log.w(TAG, "Install failed to start: ${e.javaClass.simpleName}")
                _state.value = State.Failed(UpdateProblem.INSTALL, manifest, ready = true)
            }
        }
    }

    private fun commit(context: Context, file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) setInstallReason(PackageManager.INSTALL_REASON_USER)
            // Always Android's own confirmation, even where it could skip it.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            }
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                file.inputStream().use { input ->
                    session.openWrite(file.name, 0, file.length()).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
                session.commit(UpdateInstallReceiver.pendingIntent(context, id).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    /** From [UpdateInstallReceiver]: the person backed out of Android's confirmation. */
    fun installCancelled() {
        val now = _state.value as? State.Installing ?: return
        _state.value = State.Ready(now.manifest)
    }

    fun installFailed() {
        val manifest = (_state.value as? State.Installing)?.manifest ?: return
        _state.value = State.Failed(UpdateProblem.INSTALL, manifest, ready = true)
    }

    /**
     * Posts "CalmOS X is ready to install" once per version, never while
     * [busy]; then it tries again a little later.
     */
    fun notifyIfReady(context: Context) {
        val ready = _state.value as? State.Ready ?: return
        val prefs = Prefs(context)
        if (prefs.updateNotifiedVersion == ready.manifest.version) return
        if (busy(context)) {
            UpdateWorker.notifyLater(context)
            return
        }
        if (UpdateNotifier.showReady(context, ready.manifest)) prefs.updateNotifiedVersion = ready.manifest.version
    }

    private fun metered(context: Context): Boolean =
        context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: true

    private fun updatesDir(context: Context): File = File(context.noBackupFilesDir, DIR)

    /** The downloaded APK for [manifest], if it finished and passed every check. */
    private fun readyFile(context: Context, manifest: UpdateManifest): File? =
        File(updatesDir(context), manifest.apkName).takeIf {
            it.isFile && Prefs(context).updateReadyVersion == manifest.version
        }

    private fun clearDownloads(context: Context) {
        updatesDir(context).listFiles()?.forEach { it.delete() }
        Prefs(context).updateReadyVersion = ""
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return hex(digest.digest())
    }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun certificate(signature: Signature): String =
        hex(MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()))

    private val SIGNING_FLAGS: Int
        @Suppress("DEPRECATION")
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    @SuppressLint("PackageManagerGetSignatures")
    private fun archiveInfo(pm: PackageManager, path: String): PackageInfo? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(SIGNING_FLAGS.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(path, SIGNING_FLAGS)
        }

    @SuppressLint("PackageManagerGetSignatures")
    private fun ownInfo(pm: PackageManager, packageName: String): PackageInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(SIGNING_FLAGS.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, SIGNING_FLAGS)
        }

    /** The certificates signing it now, and (one signer, Android 9+) those it rotated from. */
    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo): Pair<Set<String>, Set<String>> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo ?: return emptySet<String>() to emptySet()
            if (signing.hasMultipleSigners()) {
                return signing.apkContentsSigners.orEmpty().map(::certificate).toSet() to emptySet()
            }
            val history = signing.signingCertificateHistory.orEmpty().map(::certificate)
            return setOfNotNull(history.lastOrNull()) to history.toSet()
        }
        return info.signatures.orEmpty().map(::certificate).toSet() to emptySet()
    }
}
