package dev.lanchatshare.connectivity

import computer.iroh.Connection
import computer.iroh.RecvStream
import computer.iroh.SendStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout

internal data class ParallelProgress(
    val bytes: Long,
    val total: Long,
    val doneChunks: Int,
    val totalChunks: Int,
    val activeStreams: Int,
    val stage: String,
)

internal class RemoteParallelTransfer(private val root: File) {
    private data class Receiving(val store: RemoteChunkStore, val updates: Channel<Unit>, val active: AtomicInteger = AtomicInteger(0))
    private val receiving = ConcurrentHashMap<String, Receiving>()
    private fun key(peer: String, id: ByteArray) = "$peer/${id.toHex()}"
    private fun intBytes(value: Int) = ByteBuffer.allocate(4).putInt(value).array()

    suspend fun send(connection: Connection, pending: PendingRemoteFile, progress: (ParallelProgress) -> Unit): Boolean {
        val tuning = requireNotNull(pending.tuning)
        val offer = ParallelOffer(pending.manifest, tuning.chunkSize, tuning.streams, pending.transferId, pending.benchmark)
        return connection.openBi().use { control ->
            control.send().use { sending -> control.recv().use { replies ->
                sending.writeAll(offer.encode())
                if (replies.readExact(1u)[0].toInt() != 1) {
                    val reason = replies.readExact(1u)[0].toInt()
                    error(if (reason == 1) "Receiver has insufficient storage" else "Receiver is already handling this transfer")
                }
                val bitmapLength = ByteBuffer.wrap(replies.readExact(4u)).int
                require(bitmapLength == (offer.totalChunks + 7) / 8)
                val bitmap = if (bitmapLength == 0) ByteArray(0) else replies.readExact(bitmapLength.toUInt())
                val missing = missingChunks(bitmap, offer.totalChunks)
                val verified = AtomicInteger(offer.totalChunks - missing.size)
                val cursor = AtomicInteger(0)
                val active = AtomicInteger(0)
                val sent = java.util.concurrent.atomic.AtomicLong(offer.manifest.size - missing.sumOf { offer.chunkLength(it).toLong() })
                progress(ParallelProgress(sent.get(), offer.manifest.size, verified.get(), offer.totalChunks, 0, "Resuming"))
                coroutineScope {
                    val feedback = async {
                        while (true) {
                            when (replies.readExact(1u)[0].toInt()) {
                                2 -> {
                                    val size = ByteBuffer.wrap(replies.readExact(4u)).int
                                    require(size == bitmapLength)
                                    val current = if (size == 0) ByteArray(0) else replies.readExact(size.toUInt())
                                    val count = (0 until offer.totalChunks).count { i -> current[i / 8].toInt() and (1 shl (i % 8)) != 0 }
                                    verified.set(count)
                                    progress(ParallelProgress(sent.get(), offer.manifest.size, count, offer.totalChunks, active.get(), "Receiving"))
                                }
                                3 -> return@async replies.readExact(1u)[0].toInt() == 1
                                else -> error("Unknown transfer frame")
                            }
                        }
                        @Suppress("UNREACHABLE_CODE") false
                    }
                    try {
                        (0 until minOf(tuning.streams, missing.size)).map {
                            async {
                                connection.openUni().use { data ->
                                    RandomAccessFile(pending.file, "r").use { source ->
                                        active.incrementAndGet()
                                        try {
                                            while (true) {
                                                val next = cursor.getAndIncrement()
                                                if (next >= missing.size) break
                                                val index = missing[next]
                                                val bytes = ByteArray(offer.chunkLength(index))
                                                source.seek(index.toLong() * offer.chunkSize)
                                                source.readFully(bytes)
                                                val header = ByteBuffer.allocate(56).put(offer.id).putInt(index)
                                                    .putInt(bytes.size).put(sha256(bytes)).array()
                                                data.writeAll(header)
                                                data.writeAll(bytes)
                                                val totalSent = sent.addAndGet(bytes.size.toLong())
                                                progress(ParallelProgress(totalSent, offer.manifest.size, verified.get(), offer.totalChunks, active.get(), "Sending"))
                                            }
                                            data.finish()
                                        } finally { active.decrementAndGet() }
                                    }
                                }
                            }
                        }.awaitAll()
                        withTimeout(180_000) { feedback.await() }
                    } catch (e: Exception) {
                        feedback.cancel()
                        throw e
                    }
                }
            } }
        }
    }

    suspend fun receiveControl(
        peer: String, prefix: ByteArray, input: RecvStream, output: SendStream,
        progress: (ParallelProgress, ParallelOffer) -> Unit, verified: (File, String, Boolean) -> Unit,
    ) {
        val fixed = input.readExact(7u)
        val nameLength = ByteBuffer.wrap(fixed, 5, 2).short.toInt() and 0xffff
        require(nameLength in 1..400)
        val offer = ParallelOffer.decode(prefix + fixed + input.readExact((nameLength + 57).toUInt()))
        val store = try { RemoteChunkStore(root, peer, offer) } catch (_: Exception) {
            output.writeAll(byteArrayOf(0, 1)); output.finish(); return
        }
        val session = Receiving(store, Channel(Channel.CONFLATED))
        val sessionKey = key(peer, offer.id)
        if (receiving.putIfAbsent(sessionKey, session) != null) {
            store.close()
            output.writeAll(byteArrayOf(0, 2)); output.finish(); return
        }
        try {
            val bitmap = store.bitmap()
            output.writeAll(byteArrayOf(1) + intBytes(bitmap.size) + bitmap)
            val initiallyHeld = (0 until offer.totalChunks).sumOf { i ->
                if (bitmap[i / 8].toInt() and (1 shl (i % 8)) != 0) offer.chunkLength(i).toLong() else 0L
            }
            progress(ParallelProgress(initiallyHeld, offer.manifest.size, store.doneChunks(), offer.totalChunks, 0, "Receiving"), offer)
            while (true) {
                if (store.isComplete()) {
                    val okay = store.verifyAndComplete()
                    output.writeAll(byteArrayOf(3, if (okay) 1 else 0))
                    output.finish()
                    if (okay) {
                        verified(store.completed, offer.manifest.name, offer.benchmark)
                        if (offer.benchmark) store.completed.delete()
                    }
                    return
                }
                withTimeout(120_000) { session.updates.receive() }
                val current = store.bitmap()
                output.writeAll(byteArrayOf(2) + intBytes(current.size) + current)
                val chunks = store.doneChunks()
                val receivedBytes = (0 until offer.totalChunks).sumOf { i ->
                    if (current[i / 8].toInt() and (1 shl (i % 8)) != 0) offer.chunkLength(i).toLong() else 0L
                }
                progress(ParallelProgress(receivedBytes, offer.manifest.size, chunks, offer.totalChunks, session.active.get(), "Receiving"), offer)
            }
        } finally {
            receiving.remove(sessionKey, session)
            session.updates.close()
            store.close()
        }
    }

    suspend fun receiveData(peer: String, input: RecvStream) {
        var tracked: Receiving? = null
        try {
            while (true) {
                val first = try { input.read(1u) } catch (_: Exception) { return }
                if (first == null || first.isEmpty()) return
                val header = ByteBuffer.wrap(first + input.readExact(55u))
                val id = ByteArray(16).also(header::get)
                val session = receiving[key(peer, id)] ?: return
                if (tracked == null) { tracked = session; session.active.incrementAndGet() }
                require(tracked === session)
                val index = header.int
                val length = header.int
                val hash = ByteArray(32).also(header::get)
                val offer = session.store.offer
                require(index in 0 until offer.totalChunks && length == offer.chunkLength(index))
                val bytes = input.readExact(length.toUInt())
                if (session.store.write(index, bytes, hash)) session.updates.trySend(Unit)
            }
        } finally {
            tracked?.active?.decrementAndGet()
        }
    }
}
