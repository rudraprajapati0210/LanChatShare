package dev.lanchatshare.connectivity

import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer

internal data class PendingRemoteFile(val peerId: String, val manifest: RemoteFileManifest, val file: File)

/** One durable outgoing offer for the temporary Remote Test. */
internal class RemoteOutgoingStore(private val directory: File) {
    private val payload = File(directory, "payload")
    private val metadata = File(directory, "manifest")

    fun pending(): PendingRemoteFile? {
        if (!metadata.exists() || !payload.exists()) return null
        return runCatching {
            val bytes = metadata.readBytes()
            require(bytes.size in 8..580)
            val peerLength = ByteBuffer.wrap(bytes, 0, 2).short.toInt() and 0xffff
            require(peerLength in 1..128 && bytes.size > peerLength + 2)
            val peer = bytes.copyOfRange(2, 2 + peerLength).decodeToString(throwOnInvalidSequence = true)
            require(peer.matches(Regex("[a-zA-Z0-9]{1,128}")))
            val manifest = RemoteFileManifest.decode(bytes.copyOfRange(2 + peerLength, bytes.size))
            require(payload.length() == manifest.size)
            PendingRemoteFile(peer, manifest, payload)
        }.getOrNull()
    }

    fun stage(peerId: String, name: String, input: InputStream): PendingRemoteFile {
        require(peerId.matches(Regex("[a-zA-Z0-9]{1,128}")))
        directory.mkdirs()
        val temp = File(directory, "payload.new")
        val metaTemp = File(directory, "manifest.new")
        try {
            input.use { source -> temp.outputStream().use { target -> source.copyTo(target, 64 * 1024); target.fd.sync() } }
            val manifest = RemoteFileManifest(name, temp.length(), fileHash(temp.inputStream()))
            val peer = peerId.encodeToByteArray()
            val encoded = manifest.encode()
            metaTemp.outputStream().use { target ->
                target.write(ByteBuffer.allocate(2).putShort(peer.size.toShort()).array())
                target.write(peer)
                target.write(encoded)
                target.fd.sync()
            }
            metadata.delete()
            payload.delete()
            check(temp.renameTo(payload) && metaTemp.renameTo(metadata))
            return PendingRemoteFile(peerId, manifest, payload)
        } finally {
            temp.delete()
            metaTemp.delete()
        }
    }

    fun clear(expected: PendingRemoteFile) {
        if (pending()?.manifest == expected.manifest) {
            metadata.delete()
            payload.delete()
        }
    }
}
