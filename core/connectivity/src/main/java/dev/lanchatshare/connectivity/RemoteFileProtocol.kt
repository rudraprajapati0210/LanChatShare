package dev.lanchatshare.connectivity

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** One manifest and one contiguous payload per bidirectional QUIC stream. */
internal data class RemoteFileManifest(val name: String, val size: Long, val sha256: String) {
    init {
        require(
            name.isNotBlank() && name.length <= 200 &&
                name.none { it < ' ' || it == '/' || it == '\\' }
        )
        require(size >= 0)
        require(sha256.matches(Regex("[0-9a-f]{64}")))
    }

    fun encode(): ByteArray {
        val title = name.encodeToByteArray()
        require(title.size <= 400)
        return ByteBuffer.allocate(4 + 2 + title.size + 8 + 32)
            .putInt(MAGIC).putShort(title.size.toShort()).put(title)
            .putLong(size).put(
                sha256.chunked(2).map {
                    it.toInt(16).toByte()
                }.toByteArray()
            ).array()
    }

    companion object {
        const val MAGIC = 0x4c435331 // LCS1
        fun decode(bytes: ByteArray): RemoteFileManifest {
            val data = ByteBuffer.wrap(bytes)
            require(data.int == MAGIC)
            val nameSize = data.short.toInt() and 0xffff
            require(nameSize in 1..400 && data.remaining() == nameSize + 40)
            val title = ByteArray(
                nameSize
            ).also(data::get).decodeToString(throwOnInvalidSequence = true)
            val size = data.long
            val hash = ByteArray(32).also(data::get).joinToString("") { "%02x".format(it) }
            return RemoteFileManifest(title, size, hash)
        }
    }
}

internal fun longBytes(value: Long) = ByteBuffer.allocate(8).putLong(value).array()
internal fun bytesLong(value: ByteArray): Long {
    require(value.size == 8)
    return ByteBuffer.wrap(value).long
}

/** Partial length is the checkpoint; fsync precedes each in-memory progress update. */
internal class RemoteFileStore(
    root: File,
    peerId: String,
    private val manifest: RemoteFileManifest
) {
    private val directory = File(root, peerId.take(64).filter { it.isLetterOrDigit() })
    private val part = File(directory, "${manifest.sha256}-${manifest.size}.partial")
    val completed = File(directory, "${manifest.sha256}-${manifest.size}.file")
    val displayName = manifest.name

    fun offset(): Long {
        directory.mkdirs()
        if (completed.exists()) {
            if (completed.length() == manifest.size &&
                fileHash(completed.inputStream()) == manifest.sha256
            ) {
                return manifest.size
            }
            check(completed.delete()) { "Could not remove invalid completed file" }
        }
        if (part.length() > manifest.size) part.delete()
        return part.length().coerceAtMost(manifest.size)
    }

    fun append(offset: Long, bytes: ByteArray) {
        require(offset >= 0 && offset + bytes.size <= manifest.size)
        directory.mkdirs()
        RandomAccessFile(part, "rw").use { file ->
            require(file.length() == offset) { "Partial file changed during transfer" }
            file.seek(offset)
            file.write(bytes)
            file.fd.sync()
        }
    }

    fun finish(): Boolean {
        if (completed.exists() && completed.length() == manifest.size &&
            fileHash(completed.inputStream()) == manifest.sha256
        ) {
            return true
        }
        if (part.length() != manifest.size) return false
        if (fileHash(part.inputStream()) != manifest.sha256) {
            part.delete()
            return false
        }
        directory.mkdirs()
        return part.renameTo(completed)
    }
}
