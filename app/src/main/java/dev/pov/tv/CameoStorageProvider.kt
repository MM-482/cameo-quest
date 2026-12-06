package dev.pov.tv

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException

/**
 * The TV's storage, offered to Cameo itself as Android documents.
 *
 * Android TVs such as the Hisense ship without Android's document picker: opening a file, a folder or a place to
 * save answers "no activity" or a stub that closes at once. Cameo's own picker ([CameoTvFileBrowser]) walks the
 * storage instead and hands back addresses from this provider, so everything that reads, imports or saves
 * documents works on them unchanged: a video file, a folder of videos (a document tree), an NZB, subtitles, a new
 * file to save a download into.
 *
 * Only the system's document service (MANAGE_DOCUMENTS) and Cameo itself can reach it. It lists no roots in other
 * apps' pickers, and every address must lie inside a mounted storage volume.
 */
class CameoStorageProvider : DocumentsProvider() {
    override fun onCreate(): Boolean = true

    // Other apps' pickers are not offered Cameo's view of the storage: they have their own.
    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(projection ?: ROOT_COLUMNS)

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: DOCUMENT_COLUMNS).also { add(it, file(documentId)) }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        val parent = file(parentDocumentId)
        return MatrixCursor(projection ?: DOCUMENT_COLUMNS).also { cursor ->
            parent.listFiles()?.filter { !it.name.startsWith(".") }?.sortedWith(ORDER)?.forEach { add(cursor, it) }
        }
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val file = file(documentId)
        if (file.isDirectory) throw FileNotFoundException("A folder cannot be opened as a file.")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val parent = file(parentDocumentId)
        if (!parent.isDirectory) throw FileNotFoundException("Not a folder.")
        val created = freshFile(parent, displayName)
        if (mimeType == Document.MIME_TYPE_DIR) { if (!created.mkdir()) throw FileNotFoundException("The folder could not be made.") }
        else if (!created.createNewFile()) throw FileNotFoundException("The file could not be made.")
        return documentId(created)
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean = runCatching {
        val parent = file(parentDocumentId).canonicalPath
        val child = file(documentId).canonicalPath
        child == parent || child.startsWith(parent.trimEnd(File.separatorChar) + File.separator)
    }.getOrDefault(false)

    override fun getDocumentType(documentId: String): String = type(file(documentId))

    private fun file(documentId: String): File = file(context ?: throw FileNotFoundException("No context"), documentId)

    private fun add(cursor: MatrixCursor, file: File) {
        val row = cursor.newRow()
        row.add(Document.COLUMN_DOCUMENT_ID, documentId(file))
        row.add(Document.COLUMN_DISPLAY_NAME, file.name.ifBlank { file.path })
        row.add(Document.COLUMN_MIME_TYPE, type(file))
        row.add(Document.COLUMN_SIZE, if (file.isFile) file.length() else null)
        row.add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
        row.add(Document.COLUMN_FLAGS, if (file.isDirectory && file.canWrite()) Document.FLAG_DIR_SUPPORTS_CREATE
            else if (file.canWrite()) Document.FLAG_SUPPORTS_WRITE else 0)
    }

    companion object {
        const val AUTHORITY = "dev.pov.tv.storage"
        private const val PREFIX = "file:"
        private val ROOT_COLUMNS = arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_FLAGS)
        private val DOCUMENT_COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)
        /** Folders first, then by name as people read it. */
        internal val ORDER: Comparator<File> = compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })

        fun documentId(file: File): String = PREFIX + file.absolutePath
        fun documentUri(file: File): Uri = DocumentsContract.buildDocumentUri(AUTHORITY, documentId(file))
        fun treeUri(folder: File): Uri = DocumentsContract.buildTreeDocumentUri(AUTHORITY, documentId(folder))

        /** A storage place Cameo can show: what people call it and where it is. */
        data class Place(val name: String, val folder: File, val removable: Boolean)

        /** The TV's mounted storage: its own, then each USB drive or card, as Android names them. */
        fun places(context: Context): List<Place> {
            val manager = context.getSystemService(StorageManager::class.java)
            val volumes = runCatching { manager.storageVolumes }.getOrDefault(emptyList())
            return volumes.mapNotNull { volume ->
                if (volume.state != android.os.Environment.MEDIA_MOUNTED && volume.state != android.os.Environment.MEDIA_MOUNTED_READ_ONLY) return@mapNotNull null
                val folder = (if (android.os.Build.VERSION.SDK_INT >= 30) volume.directory else null)
                    ?: (if (volume.isPrimary) android.os.Environment.getExternalStorageDirectory() else null)
                folder?.let { Place(if (volume.isPrimary) "Internal Storage" else volume.getDescription(context), it, volume.isRemovable) }
            }.ifEmpty { listOf(Place("Internal Storage", android.os.Environment.getExternalStorageDirectory(), false)) }
        }

        /** The file behind [documentId], refused unless it lies inside a mounted storage place. */
        fun file(context: Context, documentId: String): File {
            if (!documentId.startsWith(PREFIX)) throw FileNotFoundException("Not a Cameo storage document.")
            val file = File(documentId.removePrefix(PREFIX))
            val path = runCatching { file.canonicalPath }.getOrNull() ?: throw FileNotFoundException("Unreadable path.")
            val inside = places(context).any { place ->
                val root = runCatching { place.folder.canonicalPath }.getOrNull() ?: return@any false
                path == root || path.startsWith(root.trimEnd(File.separatorChar) + File.separator)
            }
            if (!inside) throw FileNotFoundException("Outside the TV's storage.")
            return file
        }

        fun type(file: File): String = when {
            file.isDirectory -> Document.MIME_TYPE_DIR
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
                ?: when (file.extension.lowercase()) {
                    "mkv" -> "video/x-matroska"
                    "nzb" -> "application/x-nzb"
                    "srt" -> "application/x-subrip"
                    "vtt" -> "text/vtt"
                    "ass", "ssa" -> "text/x-ssa"
                    else -> "application/octet-stream"
                }
        }

        /** [name] in [folder], or "name (2).ext" and so on when that is taken. Path separators never pass. */
        fun freshFile(folder: File, name: String): File {
            val clean = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().ifBlank { "Cameo file" }.take(180)
            val stem = clean.substringBeforeLast('.', clean)
            val extension = clean.substringAfterLast('.', "").let { if (it.isBlank() || it == clean) "" else ".$it" }
            var candidate = File(folder, clean)
            var number = 2
            while (candidate.exists() && number < 1000) candidate = File(folder, "$stem ($number)$extension").also { number++ }
            return candidate
        }
    }
}
