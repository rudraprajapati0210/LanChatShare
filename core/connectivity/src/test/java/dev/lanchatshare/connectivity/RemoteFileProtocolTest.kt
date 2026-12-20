package dev.lanchatshare.connectivity

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteFileProtocolTest {
    private fun manifest(bytes: ByteArray): RemoteFileManifest {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            "%02x".format(it)
        }
        return RemoteFileManifest("sample.bin", bytes.size.toLong(), hash)
    }

    @Test fun manifestRoundTripAndBounds() {
        val original = manifest(byteArrayOf(1, 2, 3))
        assertEquals(original, RemoteFileManifest.decode(original.encode()))
        assertThrows(IllegalArgumentException::class.java) {
            RemoteFileManifest.decode(byteArrayOf(0, 0, 0, 0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RemoteFileManifest("../bad", 3, original.sha256)
        }
        assertEquals(123456789L, bytesLong(longBytes(123456789L)))
    }

    @Test fun restartResumesFromDurableLengthAndVerifies() {
        val root = Files.createTempDirectory("remote-protocol").toFile()
        try {
            val bytes = ByteArray(200_000) { (it * 31).toByte() }
            val expected = manifest(bytes)
            RemoteFileStore(root, "peer1", expected).append(0, bytes.copyOfRange(0, 65_536))
            val restarted = RemoteFileStore(root, "peer1", expected)
            assertEquals(65_536L, restarted.offset())
            restarted.append(65_536, bytes.copyOfRange(65_536, bytes.size))
            assertTrue(restarted.finish())
            assertArrayEquals(bytes, restarted.completed.readBytes())
            assertEquals(bytes.size.toLong(), RemoteFileStore(root, "peer1", expected).offset())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun truncatedAndCorruptPayloadsNeverComplete() {
        val root = Files.createTempDirectory("remote-protocol").toFile()
        try {
            val bytes = ByteArray(100) { it.toByte() }
            val store = RemoteFileStore(root, "peer2", manifest(bytes))
            store.append(0, bytes.copyOfRange(0, 50))
            assertFalse(store.finish())
            assertFalse(store.completed.exists())
            store.append(50, ByteArray(50))
            assertFalse(store.finish())
            assertFalse(store.completed.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
