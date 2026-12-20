package dev.lanchatshare.connectivity

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest

internal const val PARALLEL_MAGIC = 0x4c435332 // LCS2
internal val CHUNK_SIZES = setOf(512 * 1024, 1024 * 1024, 2 * 1024 * 1024, 4 * 1024 * 1024)
internal val STREAM_COUNTS = setOf(1, 2, 4, 8)

internal data class TransferTuning(val chunkSize: Int = 2 * 1024 * 1024, val streams: Int = 4) {
    init {
        require(chunkSize in CHUNK_SIZES && streams in STREAM_COUNTS)
    }
}

internal data class ParallelOffer(
    val manifest: RemoteFileManifest,
    val chunkSize: Int,
    val streams: Int,
    val transferId: String = manifest.sha256.take(32),
    val benchmark: Boolean = false
) {
    init {
        require(chunkSize in CHUNK_SIZES && streams in STREAM_COUNTS)
        require(totalChunks <= 100_000)
        require(transferId.matches(Regex("[0-9a-f]{32}")))
    }
    val totalChunks: Int get() {
        val count = if (manifest.size == 0L) 0L else (manifest.size - 1) / chunkSize + 1
        require(count <= 100_000)
        return count.toInt()
    }
    val id: ByteArray get() = transferId.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    fun chunkLength(index: Int): Int {
        require(index in 0 until totalChunks)
        return minOf(chunkSize.toLong(), manifest.size - index.toLong() * chunkSize).toInt()
    }
    fun encode(): ByteArray {
        val title = manifest.name.encodeToByteArray()
        return ByteBuffer.allocate(4 + 4 + 1 + 2 + title.size + 8 + 32 + 16 + 1)
            .putInt(PARALLEL_MAGIC).putInt(chunkSize).put(streams.toByte())
            .putShort(title.size.toShort()).put(title).putLong(manifest.size)
            .put(manifest.sha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
            .put(id).put(if (benchmark) 1 else 0).array()
    }
    companion object {
        fun decode(bytes: ByteArray): ParallelOffer {
            val data = ByteBuffer.wrap(bytes)
            require(data.int == PARALLEL_MAGIC)
            val chunkSize = data.int
            val streams = data.get().toInt() and 0xff
            val nameLength = data.short.toInt() and 0xffff
            require(nameLength in 1..400 && data.remaining() == nameLength + 57)
            val name = ByteArray(
                nameLength
            ).also(data::get).decodeToString(throwOnInvalidSequence = true)
            val size = data.long
            val hash = ByteArray(32).also(data::get).toHex()
            val id = ByteArray(16).also(data::get).toHex()
            val flag = data.get().toInt()
            require(flag == 0 || flag == 1)
            return ParallelOffer(
                RemoteFileManifest(name, size, hash),
                chunkSize,
                streams,
                id,
                flag == 1
            )
        }
    }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
internal fun sha256(bytes: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(bytes)
internal fun missingChunks(bitmap: ByteArray, totalChunks: Int): List<Int> {
    require(totalChunks >= 0 && bitmap.size == (totalChunks + 7) / 8)
    return (0 until totalChunks).filter { index ->
        bitmap[index / 8].toInt() and (1 shl (index % 8)) ==
            0
    }
}

/** Durable bitmap and chunk hashes. Chunk data is forced in batches before its bitmap is persisted. */
internal class RemoteChunkStore(root: File, peerId: String, val offer: ParallelOffer) :
    AutoCloseable {
    private val directory = File(root, peerId.take(64).filter(Char::isLetterOrDigit))
    private val key = "${offer.transferId}-${offer.manifest.sha256}-" +
        "${offer.manifest.size}-${offer.chunkSize}"
    private val partial = File(directory, "$key.partial")
    private val journal = File(directory, "$key.bitmap")
    val completed = File(directory, "$key.file")
    private val bits = ByteArray((offer.totalChunks + 7) / 8)
    private val hashes = Array(offer.totalChunks) { ByteArray(32) }
    private val file: RandomAccessFile
    private val completeExisting: Boolean
    private var unsaved = 0
    private var chunkCount = 0
    private var byteCount = 0L

    init {
        directory.mkdirs()
        completeExisting = completed.exists() && completed.length() == offer.manifest.size &&
            fileHash(completed.inputStream()) == offer.manifest.sha256
        require(
            completeExisting || offer.manifest.size <= directory.usableSpace + partial.length()
        ) {
            "Insufficient storage"
        }
        file = RandomAccessFile(partial, "rw")
        if (!completeExisting && file.length() != offer.manifest.size) {
            file.setLength(offer.manifest.size)
        }
        if (completeExisting) (0 until offer.totalChunks).forEach(::mark) else restore()
    }

    private fun has(index: Int) = bits[index / 8].toInt() and (1 shl (index % 8)) != 0
    private fun mark(index: Int) {
        bits[index / 8] = (bits[index / 8].toInt() or (1 shl (index % 8))).toByte()
        chunkCount++
        byteCount += offer.chunkLength(index)
    }
    private fun recount() {
        chunkCount = 0
        byteCount = 0
        for (index in 0 until offer.totalChunks) {
            if (has(index)) {
                chunkCount++
                byteCount += offer.chunkLength(index)
            }
        }
    }

    @Synchronized fun bitmap(): ByteArray = bits.copyOf()

    @Synchronized fun doneChunks(): Int = chunkCount

    @Synchronized fun receivedBytes(): Long = byteCount

    @Synchronized fun isComplete(): Boolean = doneChunks() == offer.totalChunks

    fun write(index: Int, bytes: ByteArray, expectedHash: ByteArray): Boolean {
        require(
            index in 0 until offer.totalChunks && bytes.size == offer.chunkLength(index) &&
                expectedHash.size == 32
        )
        if (!sha256(bytes).contentEquals(expectedHash)) return false
        synchronized(this) {
            if (has(index)) return true
            val buffer = ByteBuffer.wrap(bytes)
            var offset = index.toLong() * offer.chunkSize
            while (buffer.hasRemaining()) offset += file.channel.write(buffer, offset)
            expectedHash.copyInto(hashes[index])
            mark(index)
            unsaved++
            if (unsaved >= 8) persist()
        }
        return true
    }

    @Synchronized fun flush() {
        if (unsaved > 0) persist()
    }

    @Synchronized fun verifyAndComplete(): Boolean {
        if (completeExisting) return true
        if (!isComplete()) return false
        persist()
        if (fileHash(partial.inputStream()) != offer.manifest.sha256) {
            recheckChunks()
            // A source changed after staging can leave every chunk individually valid
            // while the assembled file disagrees with the offer. Request a full resend.
            if (isComplete()) {
                bits.fill(0)
                recount()
            }
            persist()
            return false
        }
        file.close()
        completed.delete()
        if (!partial.renameTo(completed)) return false
        journal.delete()
        return true
    }

    private fun restore() {
        if (!journal.exists()) return
        runCatching {
            val state = journal.readBytes()
            val expected = 12 + bits.size + hashes.size * 32
            require(state.size == expected)
            val data = ByteBuffer.wrap(state)
            require(
                data.int == PARALLEL_MAGIC && data.int == offer.chunkSize &&
                    data.int == offer.totalChunks
            )
            data.get(bits)
            hashes.forEach(data::get)
            recheckChunks()
        }.onFailure {
            bits.fill(0)
            hashes.forEach { it.fill(0) }
            recount()
        }
    }

    private fun recheckChunks() {
        for (index in 0 until offer.totalChunks) {
            if (has(index)) {
                val bytes = ByteArray(offer.chunkLength(index))
                val buffer = ByteBuffer.wrap(bytes)
                var offset = index.toLong() * offer.chunkSize
                while (buffer.hasRemaining()) {
                    val read = file.channel.read(buffer, offset)
                    if (read <= 0) break
                    offset += read
                }
                if (buffer.hasRemaining() || !sha256(bytes).contentEquals(hashes[index])) {
                    bits[index / 8] =
                        (bits[index / 8].toInt() and (1 shl (index % 8)).inv()).toByte()
                }
            }
        }
        recount()
    }

    private fun persist() {
        file.channel.force(false)
        val temp = File(journal.path + ".new")
        temp.outputStream().use { output ->
            val buffered = output.buffered()
            buffered.write(
                ByteBuffer.allocate(
                    12
                ).putInt(PARALLEL_MAGIC).putInt(offer.chunkSize).putInt(offer.totalChunks).array()
            )
            buffered.write(bits)
            hashes.forEach(buffered::write)
            buffered.flush()
            output.fd.sync()
        }
        java.nio.file.Files.move(
            temp.toPath(),
            journal.toPath(),
            java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            java.nio.file.StandardCopyOption.REPLACE_EXISTING
        )
        unsaved = 0
    }

    @Synchronized override fun close() {
        try {
            flush()
        } finally {
            file.close()
        }
    }
}
