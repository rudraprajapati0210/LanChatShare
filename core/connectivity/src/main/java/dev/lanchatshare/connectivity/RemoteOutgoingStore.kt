package dev.lanchatshare.connectivity

import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

internal data class PendingRemoteFile(
    val peerId: String,
    val manifest: RemoteFileManifest,
    val file: File,
    val tuning: TransferTuning? = null,
    val transferId: String = manifest.sha256.take(32),
    val benchmark: Boolean = false
)

/** One durable outgoing offer for the temporary Remote Test. */
internal class RemoteOutgoingStore(private val directory: File) {
    private val payload = File(directory, "payload")
    private val metadata = File(directory, "manifest")

    fun pending(): PendingRemoteFile? {
        if (!metadata.exists() || !payload.exists()) return null
        return runCatching {
            val bytes = metadata.readBytes()
            require(bytes.size in 8..605)
            val peerLength = ByteBuffer.wrap(bytes, 0, 2).short.toInt() and 0xffff
            require(peerLength in 1..128 && bytes.size > peerLength + 2)
            val peer = bytes.copyOfRange(
                2,
                2 + peerLength
            ).decodeToString(throwOnInvalidSequence = true)
            require(peer.matches(Regex("[a-zA-Z0-9]{1,128}")))
            val body = bytes.copyOfRange(2 + peerLength, bytes.size)
            require(body.size >= 46)
            val titleLength = ByteBuffer.wrap(body, 4, 2).short.toInt() and 0xffff
            val manifestLength = 46 + titleLength
            require(
                body.size == manifestLength || body.size == manifestLength + 8 ||
                    body.size == manifestLength + 24 || body.size == manifestLength + 25
            )
            val manifest = RemoteFileManifest.decode(body.copyOfRange(0, manifestLength))
            val tuning = if (body.size >
                manifestLength
            ) {
                ByteBuffer.wrap(body, manifestLength, 8).let {
                    TransferTuning(it.int, it.int)
                }
            } else {
                null
            }
            val transferId = if (body.size >= manifestLength + 24) {
                body.copyOfRange(manifestLength + 8, manifestLength + 24).toHex()
            } else {
                manifest.sha256.take(32)
            }
            val benchmark = body.size == manifestLength + 25 && body.last().toInt() == 1
            require(payload.length() == manifest.size)
            PendingRemoteFile(peer, manifest, payload, tuning, transferId, benchmark)
        }.getOrNull()
    }

    fun stage(
        peerId: String,
        name: String,
        input: InputStream,
        tuning: TransferTuning? = null,
        benchmark: Boolean = false
    ): PendingRemoteFile {
        require(peerId.matches(Regex("[a-zA-Z0-9]{1,128}")))
        directory.mkdirs()
        val temp = File(directory, "payload.new")
        val metaTemp = File(directory, "manifest.new")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            input.use { source ->
                temp.outputStream().use { target ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        if (count >
                            0
                        ) {
                            target.write(buffer, 0, count)
                            digest.update(buffer, 0, count)
                        }
                    }
                    target.fd.sync()
                }
            }
            val manifest = RemoteFileManifest(name, temp.length(), digest.digest().toHex())
            val peer = peerId.encodeToByteArray()
            val encoded = manifest.encode()
            val transferId = if (tuning == null) {
                manifest.sha256.take(32)
            } else {
                ByteArray(16).also(java.security.SecureRandom()::nextBytes).toHex()
            }
            metaTemp.outputStream().use { target ->
                target.write(ByteBuffer.allocate(2).putShort(peer.size.toShort()).array())
                target.write(peer)
                target.write(encoded)
                tuning?.let {
                    target.write(
                        ByteBuffer.allocate(8).putInt(it.chunkSize).putInt(it.streams).array()
                    )
                    target.write(
                        transferId.chunked(2).map { pair ->
                            pair.toInt(16).toByte()
                        }.toByteArray()
                    )
                    target.write(if (benchmark) 1 else 0)
                }
                target.fd.sync()
            }
            metadata.delete()
            payload.delete()
            check(temp.renameTo(payload) && metaTemp.renameTo(metadata))
            return PendingRemoteFile(peerId, manifest, payload, tuning, transferId, benchmark)
        } finally {
            temp.delete()
            metaTemp.delete()
        }
    }

    fun clear(expected: PendingRemoteFile) {
        if (pending()?.let {
                it.manifest == expected.manifest &&
                    it.transferId == expected.transferId
            } ==
            true
        ) {
            metadata.delete()
            payload.delete()
        }
    }
}
