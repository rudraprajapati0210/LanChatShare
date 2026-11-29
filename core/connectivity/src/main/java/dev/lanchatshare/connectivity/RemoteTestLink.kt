package dev.lanchatshare.connectivity

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import computer.iroh.Connection
import computer.iroh.Endpoint
import computer.iroh.EndpointOptions
import computer.iroh.EndpointTicket
import computer.iroh.IrohAndroid
import computer.iroh.RelayMode
import computer.iroh.presetN0
import java.io.Closeable
import java.net.URI
import java.io.File
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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
import kotlinx.coroutines.flow.update

data class RemoteTestState(
    val code: String = "",
    val status: String = "Starting iroh…",
    val peer: String = "",
    val path: String = "",
    val rttMs: Long? = null,
    val busy: Boolean = true,
    val transfer: String = "",
    val transferred: Long = 0,
    val transferTotal: Long = 0,
    val receivedName: String = "",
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
    private val workDir = File(appContext.filesDir, "remote-test")
    private val outgoing = RemoteOutgoingStore(File(workDir, "outgoing"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutable = MutableStateFlow(RemoteTestState())
    val state = mutable.asStateFlow()
    private val operations = MutableStateFlow(0)
    val activeOperations = operations.asStateFlow()
    private var endpoint: Endpoint? = null
    private var connection: Connection? = null
    private var monitor: Job? = null
    private var acceptor: Job? = null
    private var streamAcceptor: Job? = null
    private var lastReceived: File? = null
    private var connectJob: Job? = null
    private var sendJob: Job? = null
    private var desiredTicket = runCatching { File(workDir, "peer.ticket").takeIf { it.exists() }?.readText().orEmpty() }.getOrDefault("")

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
            mutable.value = RemoteTestState(
                status = "Connecting to iroh discovery and relay…",
                transfer = outgoing.pending()?.let { "Waiting to resume ${it.manifest.name}" }.orEmpty(),
            )
            try {
                val options = EndpointOptions(
                    preset = presetN0(),
                    secretKey = endpointKey(),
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
                reconnect()
            } catch (_: CancellationException) {
                throw CancellationException()
            } catch (e: Exception) {
                mutable.value = RemoteTestState(status = "Iroh could not start: " + e.javaClass.simpleName, busy = false)
            }
        }
    }

    fun connect(code: String) {
        val value = code.trim()
        if (runCatching { EndpointTicket.fromString(value).close() }.isFailure) {
            mutable.value = mutable.value.copy(status = "Invalid connection code", busy = false)
            return
        }
        val saved = runCatching {
            workDir.mkdirs()
            val ticketFile = File(workDir, "peer.ticket")
            File(workDir, "peer.ticket.new").apply {
                outputStream().use { stream -> stream.write(value.encodeToByteArray()); stream.fd.sync() }
                ticketFile.delete()
                check(renameTo(ticketFile))
            }
        }
        if (saved.isFailure) {
            mutable.value = mutable.value.copy(status = "Could not save peer code for reconnection", busy = false)
            return
        }
        desiredTicket = value
        connection?.close()
        connection = null
        mutable.value = mutable.value.copy(status = "Connecting…", busy = true)
        reconnect()
    }

    private fun endpointKey(): ByteArray {
        workDir.mkdirs()
        val file = File(workDir, "endpoint.key")
        if (file.exists()) return file.readBytes().also { require(it.size == 32) }
        val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
        File(workDir, "endpoint.key.new").apply {
            outputStream().use { stream -> stream.write(bytes); stream.fd.sync() }
            check(renameTo(file))
        }
        return bytes
    }

    private fun reconnect() {
        connectJob?.cancel()
        if (desiredTicket.isBlank()) return
        connectJob = scope.launch {
            while (isActive) {
                val local = endpoint
                if (local == null || connection != null) { delay(1000); continue }
                try {
                    EndpointTicket.fromString(desiredTicket).use { ticket ->
                        val address = ticket.endpointAddr()
                        val expected = address.id().toString()
                        val connected = withTimeout(30_000) { local.connect(address, alpn) }
                        check(connected.remoteId().toString() == expected)
                        select(connected)
                    }
                } catch (_: CancellationException) {
                    throw CancellationException()
                } catch (_: Exception) {
                    mutable.value = mutable.value.copy(status = "Reconnecting…", busy = false)
                    delay(3000)
                }
            }
        }
    }

    fun sendFile(uri: Uri) {
        scope.launch {
            val connected = connection ?: run {
                mutable.value = mutable.value.copy(transfer = "Connect to a peer first.")
                return@launch
            }
            try {
                mutable.value = mutable.value.copy(transfer = "Preparing file…", transferred = 0, transferTotal = 0)
                val resolver = appContext.contentResolver
                val rawName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } ?: "Attachment"
                val name = rawName.filter { it >= ' ' && it != '/' && it != '\\' }.take(200).ifBlank { "Attachment" }
                val pending = outgoing.stage(connected.remoteId().toString(), name, resolver.openInputStream(uri)!!)
                mutable.value = mutable.value.copy(transfer = "Offering $name", transferTotal = pending.manifest.size)
                connection?.let(::sendPending)
            } catch (_: CancellationException) {
                throw CancellationException()
            } catch (e: Exception) {
                mutable.value = mutable.value.copy(transfer = "Could not prepare file: ${e.javaClass.simpleName}")
            }
        }
    }

    @Synchronized private fun sendPending(connected: Connection) {
        if (sendJob?.isActive == true) return
        val pending = outgoing.pending()?.takeIf { it.peerId == connected.remoteId().toString() } ?: return
        val attempt = scope.launch(start = CoroutineStart.LAZY) {
            operations.update { it + 1 }
            try {
                val manifest = pending.manifest
                mutable.value = mutable.value.copy(transfer = "Offering ${manifest.name}", transferTotal = manifest.size)
                connected.openBi().use { stream ->
                    stream.send().use { sending ->
                        stream.recv().use { receiving ->
                            sending.writeAll(manifest.encode())
                            val offset = bytesLong(receiving.readExact(8u))
                            require(offset in 0..manifest.size) { "Invalid resume offset" }
                            mutable.value = mutable.value.copy(
                                transfer = if (offset > 0) "Resuming ${manifest.name}" else "Sending ${manifest.name}",
                                transferred = offset,
                            )
                            pending.file.inputStream().use { input ->
                                input.channel.position(offset)
                                val buffer = ByteArray(64 * 1024)
                                var sent = offset
                                while (sent < manifest.size) {
                                    val read = input.read(buffer, 0, minOf(buffer.size.toLong(), manifest.size - sent).toInt())
                                    check(read > 0) { "Source file shortened" }
                                    sending.writeAll(buffer.copyOf(read))
                                    sent += read
                                    mutable.value = mutable.value.copy(transferred = sent)
                                }
                            }
                            sending.finish()
                            val result = receiving.readExact(1u)[0].toInt()
                            if (result == 1) outgoing.clear(pending)
                            mutable.value = mutable.value.copy(
                                transfer = if (result == 1) "Receiver verified ${manifest.name} (SHA-256 matches)" else "Receiver rejected ${manifest.name}: hash mismatch",
                            )
                        }
                    }
                }
            } catch (_: CancellationException) {
                throw CancellationException()
            } catch (e: Exception) {
                mutable.value = mutable.value.copy(transfer = "Transfer interrupted: ${e.javaClass.simpleName}. Retrying saved file after reconnection.")
            } finally {
                operations.update { it - 1 }
                synchronized(this@RemoteTestLink) {
                    if (sendJob === coroutineContext[Job]) sendJob = null
                }
                if (connection === connected && outgoing.pending() != null) {
                    scope.launch { delay(2000); if (connection === connected) sendPending(connected) }
                }
            }
        }
        sendJob = attempt
        attempt.start()
    }

    fun saveReceived(uri: Uri) {
        scope.launch {
            val source = lastReceived ?: return@launch
            try {
                appContext.contentResolver.openOutputStream(uri)?.use { output ->
                    source.inputStream().use { input -> input.copyTo(output, 64 * 1024) }
                } ?: error("Could not open destination")
                mutable.value = mutable.value.copy(transfer = "Saved verified file to your chosen location.")
            } catch (e: Exception) {
                mutable.value = mutable.value.copy(transfer = "Save failed: ${e.javaClass.simpleName}")
            }
        }
    }

    @Synchronized private fun select(connected: Connection) {
        monitor?.cancel()
        streamAcceptor?.cancel()
        sendJob?.cancel()
        sendJob = null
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
        streamAcceptor = scope.launch {
            while (isActive && connection === connected) {
                val stream = try { connected.acceptBi() } catch (_: Exception) { break }
                launch { receiveFile(connected, stream) }
            }
        }
        sendPending(connected)
        scope.launch {
            connected.closed()
            if (connection === connected) {
                monitor?.cancel()
                connection = null
                mutable.value = mutable.value.copy(status = "Disconnected", peer = "", path = "", rttMs = null)
            }
        }
    }

    private suspend fun receiveFile(connected: Connection, stream: computer.iroh.BiStream) {
        operations.update { it + 1 }
        try {
            stream.use { bi ->
                bi.recv().use { receiving ->
                    bi.send().use { sending ->
                        val prefix = receiving.readExact(6u)
                        val nameLength = java.nio.ByteBuffer.wrap(prefix, 4, 2).short.toInt() and 0xffff
                        require(nameLength in 1..400)
                        val manifest = RemoteFileManifest.decode(prefix + receiving.readExact((nameLength + 40).toUInt()))
                        val store = RemoteFileStore(File(appContext.filesDir, "remote-test"), connected.remoteId().toString(), manifest)
                        val offset = store.offset()
                        require(manifest.size - offset <= store.completed.parentFile!!.usableSpace) { "Insufficient storage" }
                        mutable.value = mutable.value.copy(
                            transfer = if (offset > 0) "Resuming ${manifest.name}" else "Receiving ${manifest.name}",
                            transferred = offset, transferTotal = manifest.size,
                        )
                        sending.writeAll(longBytes(offset))
                        var received = offset
                        while (received < manifest.size) {
                            val bytes = receiving.read(minOf(64 * 1024L, manifest.size - received).toUInt())
                            check(bytes != null && bytes.isNotEmpty()) { "Transfer ended early" }
                            store.append(received, bytes)
                            received += bytes.size
                            mutable.value = mutable.value.copy(transferred = received)
                        }
                        val verified = store.finish()
                        sending.writeAll(byteArrayOf(if (verified) 1 else 0))
                        sending.finish()
                        if (verified) lastReceived = store.completed
                        mutable.value = mutable.value.copy(
                            transfer = if (verified) "Verified ${manifest.name}: SHA-256 matches. Saved in app storage."
                                else "Hash mismatch for ${manifest.name}; partial file was not accepted.",
                            receivedName = if (verified) manifest.name else "",
                        )
                    }
                }
            }
        } catch (_: CancellationException) {
            throw CancellationException()
        } catch (e: Exception) {
            mutable.value = mutable.value.copy(transfer = "Receive interrupted: ${e.javaClass.simpleName}. Reconnect to resume.")
        } finally {
            operations.update { it - 1 }
        }
    }

    private suspend fun stopCurrent() {
        connectJob?.cancel()
        sendJob?.cancel()
        monitor?.cancel()
        acceptor?.cancel()
        streamAcceptor?.cancel()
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
