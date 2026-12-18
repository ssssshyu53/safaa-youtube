package org.schabi.newpipe.player.modesty

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.IOException

/** A playback source may reopen, but may never switch versions and keep its analysis. */
internal class LocalVideoVersion {
    data class Identity(
        val device: Long,
        val inode: Long,
        val size: Long,
        val modified: Long,
        val changed: Long,
        val offset: Long,
        val length: Long,
        val providerSize: Long?,
        val providerModified: Long?
    )

    private var playing: Identity? = null
    private var analyzed: Identity? = null

    @Volatile
    var invalid = false
        private set

    @Synchronized
    fun playerOpened(identity: Identity?) {
        if (identity == null || (playing != null && playing != identity)) invalid = true
        playing = identity
    }

    @Synchronized
    fun verify(identity: Identity?): Boolean {
        if (identity == null || playing != identity || (analyzed != null && analyzed != identity)) invalid = true
        if (invalid) return false
        analyzed = identity
        return true
    }

    @Synchronized
    fun playerReady(): Boolean = playing != null || invalid

    @Synchronized
    fun permitsSamples(): Boolean = analyzed != null && !invalid

    companion object {
        @JvmStatic
        @Throws(IOException::class)
        fun open(context: Context, uri: Uri): AssetFileDescriptor? = context.contentResolver.openAssetFileDescriptor(uri, "r")

        @JvmStatic
        fun identity(context: Context, uri: Uri, fd: AssetFileDescriptor): Identity? {
            val stat = try {
                Os.fstat(fd.parcelFileDescriptor.fileDescriptor)
            } catch (_: ErrnoException) {
                return null
            }
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size <= 0 || stat.st_mtime <= 0 || stat.st_ino == 0L) return null
            var size: Long? = null
            var modified: Long? = null
            if (uri.scheme == "content") {
                val resolver = context.contentResolver
                val column = DocumentsContract.Document.COLUMN_LAST_MODIFIED
                val projection = if (DocumentsContract.isDocumentUri(context, uri)) arrayOf(OpenableColumns.SIZE, column) else arrayOf(OpenableColumns.SIZE)
                try {
                    resolver.query(uri, projection, null, null, null)?.use {
                        if (it.moveToFirst()) {
                            val s = it.getColumnIndex(OpenableColumns.SIZE)
                            val m = it.getColumnIndex(column)
                            if (s >= 0 && !it.isNull(s)) size = it.getLong(s)
                            if (m >= 0 && !it.isNull(m)) modified = it.getLong(m)
                        }
                    }
                } catch (_: RuntimeException) {
                    // Providers need not support these columns; the regular descriptor is required.
                }
            }
            return Identity(stat.st_dev, stat.st_ino, stat.st_size, modifiedNs(stat), changedNs(stat), fd.startOffset, fd.declaredLength, size, modified)
        }

        private fun modifiedNs(stat: StructStat): Long = stat.st_mtime * 1_000_000_000L + if (Build.VERSION.SDK_INT >= 27) stat.st_mtim.tv_nsec else 0L

        private fun changedNs(stat: StructStat): Long = stat.st_ctime * 1_000_000_000L + if (Build.VERSION.SDK_INT >= 27) stat.st_ctim.tv_nsec else 0L

        private fun matches(stat: StructStat, identity: Identity): Boolean = stat.st_dev == identity.device && stat.st_ino == identity.inode && stat.st_size == identity.size &&
            modifiedNs(stat) == identity.modified && changedNs(stat) == identity.changed

        fun sameDescriptor(fd: AssetFileDescriptor, identity: Identity): Boolean = try {
            matches(Os.fstat(fd.parcelFileDescriptor.fileDescriptor), identity)
        } catch (_: ErrnoException) {
            false
        }

        @JvmStatic
        fun stillAtUri(context: Context, uri: Uri, fd: AssetFileDescriptor, identity: Identity): Boolean {
            if (!sameDescriptor(fd, identity)) return false
            return try {
                if (uri.scheme == "file") {
                    matches(Os.stat(uri.path ?: return false), identity)
                } else {
                    open(context, uri)?.use { identity(context, uri, it) == identity } == true
                }
            } catch (_: ErrnoException) {
                false
            } catch (_: IOException) {
                false
            } catch (_: RuntimeException) {
                false
            }
        }
    }
}
