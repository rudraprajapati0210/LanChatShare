package dev.lanchatshare.connectivity

import android.content.Context
import computer.iroh.Connection
import computer.iroh.Endpoint
import computer.iroh.EndpointOptions
import computer.iroh.EndpointTicket
import computer.iroh.IrohAndroid
import computer.iroh.RelayMode
import computer.iroh.presetN0
import java.io.Closeable
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class RemoteTestState(
    val code: String = "",
    val status: String = "Starting iroh…",
    val peer: String = "",
    val path: String = "",
    val rttMs: Long? = null,
    val busy: Boolean = true,
)

/** Temporary Phase 2 endpoint. The production account and contact identity are separate work. */
class RemoteTestLink(context: Context) : Closeable {
    companion object {
        private val alpn = "lanchatshare/1".encodeToByteArray()

        fun validRelayUrl(value: String): Boolean = runCatching {
            val uri = URI(value)
            uri.scheme == "https" && !uri.host.isNullOrBlank() &&
                uri.port in -1..65535 && uri.port != 0 &&
                uri.userInfo == null && uri.rawQuery == null && uri.rawFragment == null
        }.getOrDefault(false)
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutable = MutableStateFlow(RemoteTestState())
    val state = mutable.asStateFlow()
    private var endpoint: Endpoint? = null
    private var connection: Connection? = null
    private var monitor: Job? = null
    private var acceptor: Job? = null

    init {
        IrohAndroid.installAndroidContext(appContext)
        start()
    }

    fun start(relayUrl: String = "") {
        if (relayUrl.isNotBlank() && !validRelayUrl(relayUrl)) {
            mutable.value = mutable.value.copy(status = "Enter an HTTPS relay URL without credentials or a query.", busy = false)
            return
        }
        scope.launch {
            stopCurrent()
            mutable.value = RemoteTestState(status = "Connecting to iroh discovery and relay…")
            try {
                val options = EndpointOptions(
                    preset = presetN0(),
                    alpns = listOf(alpn),
                    relayMode = relayUrl.takeIf { it.isNotBlank() }?.let { RelayMode.customFromUrls(listOf(it)) },
                )
                val bound = Endpoint.bind(options)
                endpoint = bound
                acceptor = launch {
                    while (isActive) {
                        val incoming = bound.acceptNext() ?: break
                        launch {
                            try {
                                incoming.use { request ->
                                    request.accept().use { accepting ->
                                        val received = accepting.connect()
                                        select(received)
                                    }
                                }
                            } catch (_: CancellationException) {
                                throw CancellationException()
                            } catch (_: Exception) {
                                // An invalid or abandoned incoming handshake leaves the listener available.
                            }
                        }
                    }
                }
                launch {
                    while (isActive && endpoint === bound) {
                        bound.addr().use { addr ->
                            EndpointTicket.fromAddr(addr).use { ticket ->
                                mutable.value = mutable.value.copy(code = ticket.toString(), busy = false)
                            }
                        }
                        delay(1000)
                    }
                }
                mutable.value = mutable.value.copy(status = "Ready to connect", busy = false)
            } catch (_: CancellationException) {
                throw CancellationException()
            } catch (e: Exception) {
                mutable.value = RemoteTestState(status = "Iroh could not start: " + e.javaClass.simpleName, busy = false)
            }
        }
    }

    fun connect(code: String) {
        scope.launch {
            val local = endpoint
            if (local == null) {
                mutable.value = mutable.value.copy(status = "Wait for your connection code.", busy = false)
                return@launch
            }
            mutable.value = mutable.value.copy(status = "Connecting…", busy = true)
            try {
                EndpointTicket.fromString(code.trim()).use { ticket ->
                    val address = ticket.endpointAddr()
                    val expected = address.id().toString()
                    val connected = withTimeout(30_000) { local.connect(address, alpn) }
                    check(connected.remoteId().toString() == expected)
                    select(connected)
                }
            } catch (_: CancellationException) {
                throw CancellationException()
            } catch (e: Exception) {
                mutable.value = mutable.value.copy(status = "Connection failed: " + e.javaClass.simpleName, busy = false)
            }
        }
    }

    private fun select(connected: Connection) {
        monitor?.cancel()
        connection?.close()
        connection = connected
        mutable.value = mutable.value.copy(
            status = "Connected", peer = connected.remoteId().toString(), busy = false,
        )
        monitor = scope.launch {
            while (isActive && connection === connected) {
                val chosen = connected.paths().firstOrNull { it.isSelected }
                mutable.value = mutable.value.copy(
                    path = when {
                        chosen == null -> "Selecting path…"
                        chosen.isRelay -> "Relayed"
                        else -> "Direct"
                    },
                    rttMs = chosen?.rttMs?.toLong() ?: connected.rtt()?.toLong(),
                )
                delay(1000)
            }
        }
        scope.launch {
            connected.closed()
            if (connection === connected) {
                monitor?.cancel()
                connection = null
                mutable.value = mutable.value.copy(status = "Disconnected", peer = "", path = "", rttMs = null)
            }
        }
    }

    private suspend fun stopCurrent() {
        monitor?.cancel()
        acceptor?.cancel()
        connection?.close()
        connection = null
        endpoint?.let { old ->
            endpoint = null
            runCatching { withTimeout(3000) { old.shutdown() } }
            old.close()
        }
    }

    override fun close() {
        scope.launch { stopCurrent(); scope.cancel() }
    }
}
