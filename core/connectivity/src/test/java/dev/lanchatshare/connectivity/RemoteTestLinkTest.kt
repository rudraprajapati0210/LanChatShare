package dev.lanchatshare.connectivity

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteTestLinkTest {
    @Test fun relayUrlRejectsCredentialsAndNonHttpsDestinations() {
        assertTrue(RemoteTestLink.validRelayUrl("https://relay.example.org"))
        assertTrue(RemoteTestLink.validRelayUrl("https://relay.example.org:443"))
        assertFalse(RemoteTestLink.validRelayUrl("http://relay.example.org"))
        assertFalse(RemoteTestLink.validRelayUrl("https://token@relay.example.org"))
        assertFalse(RemoteTestLink.validRelayUrl("https://relay.example.org?token=secret"))
        assertFalse(RemoteTestLink.validRelayUrl("https://relay.example.org:70000"))
    }
}
