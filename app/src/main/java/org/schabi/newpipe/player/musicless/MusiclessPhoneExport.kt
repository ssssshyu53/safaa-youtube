package org.schabi.newpipe.player.musicless

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.AtomicFile
import androidx.preference.PreferenceManager
import java.io.File
import java.io.IOException
import java.io.InputStream
import org.json.JSONObject
import org.schabi.newpipe.R
import org.schabi.newpipe.download.OfflineDownloadMetadata
import org.schabi.newpipe.download.OfflinePlaybackMetadata
import org.schabi.newpipe.streams.io.StoredDirectoryHelper
import org.schabi.newpipe.streams.io.StoredFileHelper
import org.schabi.newpipe.util.FilenameUtils

/** Only private staging is processed; the source is opened read-only and never mutated. */
object MusiclessPhoneExport {
    internal fun filename(original: String, audio: Boolean, skipSilence: Boolean): String = "${original.substringBeforeLast('.', original)} (${if (skipSilence && audio) "no music, no silence" else "no music"}).${if (audio) "m4a" else "mp4"}"

    private fun journal(context: Context) = AtomicFile(File(context.filesDir, "musicless-phone-output.json"))

    private fun retireJournal(context: Context) {
        val record = journal(context)
        record.delete()
        if (listOf(record.baseFile, File(record.baseFile.path + ".bak"), File(record.baseFile.path + ".new")).any { it.exists() }) throw IOException("Cannot retire phone export record")
    }

    @Synchronized
    internal fun recover(context: Context) {
        val record = journal(context)
        if (!record.baseFile.exists() && !File(record.baseFile.path + ".bak").exists()) return
        val text = record.openRead().bufferedReader().use { it.readText() }
        val json = try {
            JSONObject(text)
        } catch (_: org.json.JSONException) {
            retireJournal(context)
            return
        }
        val uri = Uri.parse(json.optString("uri"))
        if (uri.scheme !in listOf("file", "content") || uri.path.isNullOrEmpty() || uri.scheme == "content" && uri.authority.isNullOrEmpty()) {
            retireJournal(context)
            return
        }
        if (uri.scheme == "content") {
            // A document ID can name a different object after restart. Never scrub it by URI.
            retireJournal(context)
            return
        }
        if (uri.scheme == "file") {
            val file = File(requireNotNull(uri.path))
            if (!file.exists()) {
                retireJournal(context)
                return
            }
            if (json.optString("fileKey") != fileKey(uri)) {
                retireJournal(context)
                return
            }
        }
        discard(context, uri, json.optString("parent").takeIf { it.isNotEmpty() }?.let(Uri::parse))
        OfflinePlaybackMetadata.remove(context, uri.toString())
        retireJournal(context)
    }

    private fun discard(context: Context, uri: Uri, parent: Uri?) {
        if (uri.authority == MediaStore.AUTHORITY) {
            // MediaStore rows are not SAF documents, even when wrapped by StoredFileHelper.
            if (context.contentResolver.delete(uri, null, null) > 0) return
            val missing = context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.count == 0 } == true
            if (!missing) throw IOException("Cannot delete saved copy")
            return
        }
        val storage = StoredFileHelper(context, parent, uri, "")
        if (!storage.isInvalid) {
            MusiclessFiles.discard(storage)
            return
        }
        if (context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { it.count == 0 } == true) return
        // Deleted SAF documents may return null; a readable parent can establish their absence.
        if (parent == null) throw IOException("Cannot verify interrupted destination")
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(parent, DocumentsContract.getTreeDocumentId(parent))
        val id = DocumentsContract.getDocumentId(uri)
        val missing = context.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) if (cursor.getString(0) == id) return@use false
            true
        } == true
        if (!missing) throw IOException("Cannot verify interrupted destination")
    }

    internal fun metadata(uri: String, title: String, audio: Boolean, durationMillis: Long) = OfflineDownloadMetadata(-1, uri, title, "", durationMillis, if (audio) 'a' else 'v', false, emptyList()).apply { voicesOnly = true }

    internal fun fileKey(uri: Uri): String = android.system.Os.lstat(requireNotNull(uri.path)).let { "${it.st_dev}:${it.st_ino}" }

    internal fun candidates(parent: Uri, name: String): Sequence<File> = (0..10000).asSequence().map { index ->
        val candidate = if (index == 0) name else "${name.substringBeforeLast('.')} ($index).${name.substringAfterLast('.')}"
        File(requireNotNull(parent.path), candidate)
    }

    internal fun createCopy(context: Context, directory: StoredDirectoryHelper, name: String, mime: String): StoredFileHelper {
        require(name.isNotEmpty() && name == File(name).name && '/' !in name && '\\' !in name) { "Invalid copy filename" }
        if (!directory.isDirect) {
            val uri = DocumentsContract.createDocument(context.contentResolver, directory.uri, mime, name)
                ?: throw IOException("Cannot create saved copy")
            return StoredFileHelper(context, directory.uri, uri, directory.tag)
        }
        for (file in candidates(directory.uri, name)) {
            try {
                java.nio.file.Files.createFile(file.toPath())
                return StoredFileHelper(context, directory.uri, Uri.fromFile(file), directory.tag)
            } catch (_: java.nio.file.FileAlreadyExistsException) {
                // Exclusive creation, never the downloader's delete-then-create overwrite path.
            }
        }
        throw IOException("Too many saved copies")
    }

    private fun destination(context: Context, name: String, audio: Boolean): StoredFileHelper {
        val key = context.getString(if (audio) R.string.download_path_audio_key else R.string.download_path_video_key)
        val configured = PreferenceManager.getDefaultSharedPreferences(context).getString(key, null)
        val mime = if (audio) "audio/mp4" else "video/mp4"
        if (!configured.isNullOrEmpty()) {
            val directory = StoredDirectoryHelper(context, Uri.parse(configured), "")
            if (!directory.exists() && !directory.mkdirs()) throw IOException("Cannot create download folder")
            return createCopy(context, directory, name, mime)
        }
        val folder = if (audio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = if (audio) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            val uri = context.contentResolver.insert(
                collection,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/Safaa")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            ) ?: throw IOException("Cannot create saved copy")
            return StoredFileHelper(context, null, uri, "")
        }
        val directory = StoredDirectoryHelper(context, Uri.fromFile(File(Environment.getExternalStoragePublicDirectory(folder), "Safaa")), "")
        if (!directory.mkdirs()) throw IOException("Cannot create download folder")
        return createCopy(context, directory, name, mime)
    }

    @Synchronized
    internal fun save(context: Context, source: InputStream, title: String, audio: Boolean, skipSilence: Boolean, checkCancelled: () -> Unit, progress: (Int) -> Unit = {}): Uri {
        val directory = MusiclessFiles.workDirectory(context.cacheDir)
        if (!directory.mkdirs()) throw IOException("Cannot create staging directory")
        var storage: StoredFileHelper? = null
        try {
            val input = File(directory, "source")
            source.use { stream ->
                input.outputStream().use { out ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        checkCancelled()
                        val count = stream.read(buffer)
                        if (count < 0) break
                        out.write(buffer, 0, count)
                    }
                }
            }
            MusiclessDownload.awaitModels(context, checkCancelled)
            val output = File(directory, "output.mp4")
            MusiclessDownload.export(context, input, output, audio, skipSilence = audio && skipSilence, checkCancelled = checkCancelled, progress = progress)
            checkCancelled()
            val name = filename(FilenameUtils.createFilename(context, title), audio, skipSilence)
            storage = destination(context, name, audio)
            val record = journal(context)
            val json = JSONObject().put("uri", storage.uri.toString()).put("parent", storage.parentUri?.toString().orEmpty())
            if (storage.uri.scheme == "file") json.put("fileKey", fileKey(storage.uri))
            val bytes = json.toString().toByteArray()
            val stream = record.startWrite()
            try {
                stream.write(bytes)
                record.finishWrite(stream)
            } catch (error: Exception) {
                record.failWrite(stream)
                throw error
            }
            output.inputStream().use { from ->
                storage.stream.use { to ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        checkCancelled()
                        val count = from.read(buffer)
                        if (count < 0) break
                        to.write(buffer, 0, count)
                    }
                }
            }
            checkCancelled()
            OfflinePlaybackMetadata.save(context, storage.uri.toString(), storage.name.orEmpty(), metadata(storage.uri.toString(), title, audio, MusiclessDownload.durationMillis(output)))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && storage.uri.authority == MediaStore.AUTHORITY) {
                if (context.contentResolver.update(storage.uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) != 1) throw IOException("Cannot publish saved copy")
            }
            retireJournal(context)
            if (storage.uri.scheme == "file") android.media.MediaScannerConnection.scanFile(context, arrayOf(storage.uri.path), null, null)
            return storage.uri
        } catch (error: Exception) {
            storage?.let {
                try {
                    discard(context, it.uri, it.parentUri)
                    OfflinePlaybackMetadata.remove(context, it.uri.toString())
                    retireJournal(context)
                } catch (cleanup: Exception) {
                    error.addSuppressed(cleanup)
                }
            }
            throw error
        } finally {
            directory.deleteRecursively()
        }
    }
}
