package dev.lanchatshare.connectivity

import java.io.RandomAccessFile
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteChunksTest {
    private fun offer(bytes: ByteArray) = ParallelOffer(
        RemoteFileManifest("large.bin", bytes.size.toLong(), sha256(bytes).toHex()),
        512 * 1024,
        4
    )

    @Test fun offerAndMissingBitmapRoundTrip() {
        val input = ByteArray(2 * 512 * 1024 + 5)
        val value = offer(input)
        assertEquals(value, ParallelOffer.decode(value.encode()))
        assertEquals(3, value.totalChunks)
        assertEquals(5, value.chunkLength(2))
        assertEquals(listOf(1), missingChunks(byteArrayOf(0b00000101), 3))
        assertNotEquals(
            value.transferId,
            value.copy(transferId = "0123456789abcdef0123456789abcdef").transferId
        )
        assertThrows(IllegalArgumentException::class.java) {
            ParallelOffer(
                value.manifest,
                512 * 1024,
                3
            )
        }
    }

    @Test fun outOfOrderChunksResumeAndCorruptionIsRechecked() {
        val root = Files.createTempDirectory("parallel-chunks").toFile()
        try {
            val bytes = ByteArray(2 * 512 * 1024 + 23) { (it * 13).toByte() }
            val offer = offer(bytes)
            RemoteChunkStore(root, "peer1", offer).use { store ->
                val second = bytes.copyOfRange(offer.chunkSize, 2 * offer.chunkSize)
                assertTrue(store.write(1, second, sha256(second)))
                assertEquals(1, store.doneChunks())
                assertEquals(bytes.size.toLong(), fileLength(store))
            }
            RemoteChunkStore(root, "peer1", offer).use { store ->
                assertEquals(listOf(0, 2), missingChunks(store.bitmap(), offer.totalChunks))
                assertEquals(1, store.doneChunks())
                assertEquals(offer.chunkSize.toLong(), store.receivedBytes())
            }
            val partial = root.walkTopDown().first { it.name.endsWith(".partial") }
            RandomAccessFile(partial, "rw").use {
                it.seek(offer.chunkSize.toLong())
                it.writeByte(7)
            }
            RemoteChunkStore(root, "peer1", offer).use { store ->
                assertEquals(listOf(0, 1, 2), missingChunks(store.bitmap(), offer.totalChunks))
                assertEquals(0L, store.receivedBytes())
                for (index in listOf(2, 0, 1)) {
                    val start = index * offer.chunkSize
                    val chunk = bytes.copyOfRange(start, start + offer.chunkLength(index))
                    assertTrue(store.write(index, chunk, sha256(chunk)))
                    val received = store.receivedBytes()
                    assertTrue(store.write(index, chunk, sha256(chunk)))
                    assertEquals(received, store.receivedBytes())
                }
                assertEquals(bytes.size.toLong(), store.receivedBytes())
                assertTrue(store.verifyAndComplete())
                assertArrayEquals(bytes, store.completed.readBytes())
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun invalidChunkCannotSetBitmap() {
        val root = Files.createTempDirectory("parallel-invalid").toFile()
        try {
            val bytes = ByteArray(600_000) { it.toByte() }
            val offer = offer(bytes)
            RemoteChunkStore(root, "peer2", offer).use { store ->
                val chunk = bytes.copyOfRange(0, offer.chunkSize)
                assertFalse(store.write(0, chunk, ByteArray(32)))
                assertEquals(0, store.doneChunks())
                assertFalse(store.verifyAndComplete())
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun wholeFileMismatchRequestsResend() {
        val root = Files.createTempDirectory("parallel-mismatch").toFile()
        try {
            val actual = ByteArray(600_000) { it.toByte() }
            val offer = ParallelOffer(
                RemoteFileManifest(
                    "changed.bin",
                    actual.size.toLong(),
                    sha256(ByteArray(actual.size)).toHex()
                ),
                512 * 1024,
                2
            )
            RemoteChunkStore(root, "peer3", offer).use { store ->
                for (index in 0 until offer.totalChunks) {
                    val start = index * offer.chunkSize
                    val chunk = actual.copyOfRange(start, start + offer.chunkLength(index))
                    assertTrue(store.write(index, chunk, sha256(chunk)))
                }
                assertFalse(store.verifyAndComplete())
                assertEquals(listOf(0, 1), missingChunks(store.bitmap(), offer.totalChunks))
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun fileLength(store: RemoteChunkStore): Long =
        store.completed.parentFile!!.listFiles()!!
            .first { it.name.endsWith(".partial") }.length()
}
