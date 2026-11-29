package dev.lanchatshare.connectivity

import java.nio.file.Files
import org.junit.Assert.*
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
        } finally { root.deleteRecursively() }
    }
}
