package dev.lanchatshare.connectivity

import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteOutgoingStoreTest {
    @Test fun stagedFileAndOfferSurviveRecreationUntilVerified() {
        val root = Files.createTempDirectory("remote-outgoing").toFile()
        try {
            val bytes = ByteArray(180_000) { (it * 17).toByte() }
            val store = RemoteOutgoingStore(root)
            val first = store.stage("peer123", "movie.bin", bytes.inputStream())
            val afterRestart = RemoteOutgoingStore(root).pending()!!
            assertEquals(first.peerId, afterRestart.peerId)
            assertEquals(first.manifest, afterRestart.manifest)
            assertArrayEquals(bytes, afterRestart.file.readBytes())
            assertTrue(afterRestart.file.exists())
            RemoteOutgoingStore(root).clear(afterRestart)
            assertNull(RemoteOutgoingStore(root).pending())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun eachBenchmarkRunGetsNewIdButResumeKeepsItsId() {
        val root = Files.createTempDirectory("remote-benchmark").toFile()
        try {
            val bytes = ByteArray(100_000) { it.toByte() }
            val tuning = TransferTuning(512 * 1024, 4)
            val store = RemoteOutgoingStore(root)
            val first = store.stage(
                "peer123",
                "test.bin",
                bytes.inputStream(),
                tuning,
                benchmark = true
            )
            val recovered = RemoteOutgoingStore(root).pending()!!
            assertEquals(first.transferId, recovered.transferId)
            assertEquals(tuning, recovered.tuning)
            assertTrue(recovered.benchmark)
            val second = store.stage(
                "peer123",
                "test.bin",
                bytes.inputStream(),
                tuning,
                benchmark = true
            )
            assertNotEquals(first.transferId, second.transferId)
            store.clear(first)
            assertEquals(second.transferId, store.pending()!!.transferId)
        } finally {
            root.deleteRecursively()
        }
    }
}
