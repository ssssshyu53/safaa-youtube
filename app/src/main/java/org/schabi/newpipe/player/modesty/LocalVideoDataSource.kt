package org.schabi.newpipe.player.modesty

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.FileDescriptorDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException

/** Records the identity from the exact descriptor handed to the player. */
internal class LocalVideoDataSource(private val context: Context, private val version: LocalVideoVersion) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private lateinit var delegate: DataSource
    private var descriptor: AssetFileDescriptor? = null
    private var identity: LocalVideoVersion.Identity? = null

    override fun addTransferListener(transferListener: TransferListener) {
        listeners.add(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        descriptor = try {
            LocalVideoVersion.open(context, dataSpec.uri)
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null
        }
        val fd = descriptor
        identity = fd?.let { LocalVideoVersion.identity(context, dataSpec.uri, it) }
        version.playerOpened(identity)
        delegate = if (fd != null && identity != null) {
            FileDescriptorDataSource(fd.parcelFileDescriptor.fileDescriptor, fd.startOffset, fd.declaredLength)
        } else {
            fd?.close()
            descriptor = null
            DefaultDataSource.Factory(context).createDataSource()
        }
        listeners.forEach(delegate::addTransferListener)
        return delegate.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = delegate.read(buffer, offset, length)
        val before = identity
        if (!version.invalid && before != null && !LocalVideoVersion.sameDescriptor(descriptor!!, before)) version.playerOpened(null)
        return count
    }

    override fun getUri(): Uri? = if (::delegate.isInitialized) delegate.uri else null

    override fun getResponseHeaders(): Map<String, List<String>> = if (::delegate.isInitialized) delegate.responseHeaders else emptyMap()

    override fun close() {
        try {
            if (::delegate.isInitialized) delegate.close()
        } finally {
            descriptor?.close()
            descriptor = null
        }
    }
}
