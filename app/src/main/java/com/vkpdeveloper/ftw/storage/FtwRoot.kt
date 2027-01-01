package com.vkpdeveloper.ftw.storage

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.vkpdeveloper.ftw.data.Prefs
import java.io.File

/**
 * The single place that answers "where does FTW keep its files?".
 *
 * Two backing stores, one API:
 *  - **Internal** (the default): `filesDir/ftw-root`, available from the first
 *    launch with no picker, no permission and no decision to make.
 *  - **Custom** (opt-in): the SAF tree the user picked, recorded in
 *    [Prefs.moneyLogDirectoryUri]. Worth choosing when the folder should be
 *    synced by Syncthing/Dropbox/git or browsable in a file manager.
 *
 * Both come back as a [DocumentFile], so config, finance, logs, habits, chat
 * history and memory are written once and work against either. Internally that
 * is a raw `file://` document for the internal root and a SAF `content://` tree
 * for a custom one.
 *
 * Two places have to know which one they are holding:
 *  - Creating a file: [createFile] instead of `DocumentFile.createFile`, because
 *    the raw implementation appends an extension derived from the MIME type and
 *    would turn `config.json` into `config.json.json`.
 *  - SAF-only bulk queries (`DocumentsContract.buildChildDocumentsUriUsingTree`)
 *    are meaningless against a raw document, so callers check [isCustom].
 */
object FtwRoot {

    private const val TAG = "FtwRoot"

    /** Directory name under `filesDir` backing the default root. */
    private const val INTERNAL_DIR = "ftw-root"

    /**
     * Stands in for a tree Uri in the `*_FILE_ROOT_URI` change-detection
     * markers. Switching between internal and custom therefore invalidates
     * every marker, which is what we want: the files moved.
     */
    const val INTERNAL_URI = "ftw-internal:root"

    /** True once the user has picked their own folder. */
    fun isCustom(context: Context): Boolean = Prefs(context).moneyLogDirectoryUri.isNotBlank()

    /** Identity of the current root, for mirror change-detection markers. */
    fun uriString(context: Context): String =
        Prefs(context).moneyLogDirectoryUri.takeIf { it.isNotBlank() } ?: INTERNAL_URI

    /** The internal root as a plain [File]. Created on demand. */
    fun internalDirectory(context: Context): File =
        File(context.filesDir, INTERNAL_DIR).apply { if (!exists()) mkdirs() }

    /**
     * The current root, writable. `null` only when a custom folder was picked
     * and its grant has since died (uninstall, SD card pulled, provider gone).
     * Callers treat that exactly as they always treated "no root".
     */
    fun dir(context: Context): DocumentFile? = resolve(context) { it.canWrite() }

    /**
     * Like [dir] but only requires readability, matching the read paths that
     * used to accept an unwritable tree.
     */
    fun readableDir(context: Context): DocumentFile? = resolve(context) { it.canRead() }

    /** Root child directory, created if missing. */
    fun subDirectory(context: Context, name: String): DocumentFile? {
        val root = dir(context) ?: return null
        val existing = child(context, root, name)
        if (existing != null && existing.isDirectory) return existing
        return root.createDirectory(name)
    }

    /**
     * What [dir] holds under exactly [name], or `null`.
     *
     * Use this instead of `DocumentFile.findFile`, which asks a custom folder's
     * provider for one child's name after another until one matches. This reads
     * all the names in one query.
     */
    fun child(context: Context, dir: DocumentFile, name: String): DocumentFile? {
        val parent = dir.uri
        if (parent.scheme == "file") {
            // Some names come from a paired computer: "../config.json" must not reach outside the folder.
            if ('/' in name) return null
            val folder = parent.path?.let(::File) ?: return null
            return File(folder, name).takeIf { it.exists() }?.let { DocumentFile.fromFile(it) }
        }
        val match = runCatching { childUri(context, parent, name) }
            .getOrElse {
                Log.w(TAG, "Could not look for $name", it)
                null
            } ?: return null
        // When the provider's app is hidden from this one, fromTreeUri answers with the top folder instead.
        return DocumentFile.fromTreeUri(context, match)?.takeIf { it.uri == match } ?: dir.findFile(name)
    }

    private fun childUri(context: Context, parent: Uri, name: String): Uri? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(parent, DocumentsContract.getDocumentId(parent))
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        )
        context.contentResolver.query(children, columns, null, null, null)?.use { rows ->
            while (rows.moveToNext()) {
                if (rows.getString(1) == name) {
                    return DocumentsContract.buildDocumentUriUsingTree(parent, rows.getString(0))
                }
            }
        }
        return null
    }

    /**
     * Create (or return) a file named exactly [name] inside [dir].
     *
     * `RawDocumentFile.createFile` appends the extension mapped from the MIME
     * type, so `createFile("application/json", "config.json")` lands on disk as
     * `config.json.json` in the internal root while the SAF root gets the name
     * we asked for. Create it directly there instead; SAF providers need the
     * real MIME type, so they still go through the DocumentFile API.
     */
    fun createFile(context: Context, dir: DocumentFile, mimeType: String, name: String): DocumentFile? {
        val existing = child(context, dir, name)?.takeIf { it.isFile }
        if (existing != null) return existing
        if (dir.uri.scheme != "file") return dir.createFile(mimeType, name)

        val parent = dir.uri.path?.let(::File) ?: return null
        val target = File(parent, name)
        val created = runCatching { target.exists() || target.createNewFile() }
            .getOrElse {
                Log.w(TAG, "Could not create $name", it)
                false
            }
        return if (created) DocumentFile.fromFile(target) else null
    }

    /**
     * Move everything from the internal root into a freshly picked [target]
     * tree, then drop the internal copy.
     *
     * Runs when someone opts into a custom folder after having used the app for
     * a while: their config, spends, logs and chats already exist and have to
     * travel with them. Files already present at the destination win — a folder
     * that already holds an FTW root (a resynced Syncthing directory, say) is
     * the newer truth, not something to overwrite.
     *
     * Best-effort by design: anything that cannot be copied stays in the
     * internal root rather than disappearing, and the whole thing is safe to
     * run again.
     */
    fun migrateInternalTo(context: Context, target: DocumentFile): MigrationResult {
        val source = File(context.filesDir, INTERNAL_DIR)
        if (!source.isDirectory) return MigrationResult(0, 0)
        val result = copyTree(context, source, target)
        // Keep the originals when anything failed, so a retry can still find them.
        if (result.failed == 0) source.deleteRecursively()
        return result
    }

    data class MigrationResult(val copied: Int, val failed: Int)

    private inline fun resolve(context: Context, usable: (DocumentFile) -> Boolean): DocumentFile? {
        val custom = Prefs(context).moneyLogDirectoryUri.takeIf { it.isNotBlank() }
            ?: return DocumentFile.fromFile(internalDirectory(context))
        val tree = DocumentFile.fromTreeUri(context, Uri.parse(custom)) ?: return null
        return tree.takeIf(usable)
    }

    private fun copyTree(context: Context, source: File, target: DocumentFile): MigrationResult {
        var copied = 0
        var failed = 0
        source.listFiles()?.forEach { child ->
            if (child.isDirectory) {
                val childTarget = FtwRoot.child(context, target, child.name)?.takeIf { it.isDirectory }
                    ?: target.createDirectory(child.name)
                if (childTarget == null) {
                    failed++
                    return@forEach
                }
                val nested = copyTree(context, child, childTarget)
                copied += nested.copied
                failed += nested.failed
                return@forEach
            }
            if (FtwRoot.child(context, target, child.name) != null) {
                // Destination already has this file. Treat it as authoritative
                // and drop ours instead of clobbering synced data.
                copied++
                return@forEach
            }
            val ok = runCatching {
                val created = createFile(context, target, mimeFor(child.name), child.name)
                    ?: return@runCatching false
                context.contentResolver.openOutputStream(created.uri, "wt")?.use { out ->
                    child.inputStream().use { it.copyTo(out) }
                } ?: return@runCatching false
                true
            }.getOrElse {
                Log.w(TAG, "Could not migrate ${child.name}", it)
                false
            }
            if (ok) copied++ else failed++
        }
        return MigrationResult(copied, failed)
    }

    private fun mimeFor(fileName: String): String =
        when (fileName.substringAfterLast('.', "").lowercase()) {
            "json" -> "application/json"
            "md" -> "text/markdown"
            "csv" -> "text/csv"
            else -> "application/octet-stream"
        }
}
