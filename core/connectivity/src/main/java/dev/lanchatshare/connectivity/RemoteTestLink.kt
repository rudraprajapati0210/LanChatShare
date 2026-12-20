package dev.lanchatshare.connectivity

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import computer.iroh.Connection
import computer.iroh.Endpoint
import computer.iroh.EndpointAddr
import computer.iroh.EndpointId
import computer.iroh.EndpointOptions
import computer.iroh.EndpointTicket
import computer.iroh.IrohAndroid
import computer.iroh.RelayMode
import computer.iroh.Side
import computer.iroh.presetN0
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.net.URI
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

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
    val rateMBps: Double = 0.0,
    val peakMBps: Double = 0.0,
    val averageMBps: Double = 0.0,
    val doneChunks: Int = 0,
    val totalChunks: Int = 0,
    val activeStreams: Int = 0,
    val configuredStreams: Int = 0,
    val chunkSize: Int = 0,
    val rateHistory: List<Double> = emptyList()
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
    private val parallel = RemoteParallelTransfer(workDir)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutable = MutableStateFlow(RemoteTestState())
    val state = mutable.asStateFlow()
    private val operations = MutableStateFlow(0)
    val activeOperations = operations.asStateFlow()

    @Volatile private var endpoint: Endpoint? = null

    @Volatile private var connection: Connection? = null
    private val routeChanged = Channel<Unit>(Channel.CONFLATED)
    private var monitor: Job? = null
    private var acceptor: Job? = null
    private var streamAcceptor: Job? = null
    private var dataAcceptor: Job? = null
    private var lastReceived: File? = null
    private var connectJob: Job? = null
    private var sendJob: Job? = null
    private val preparing = AtomicBoolean(false)

    @Volatile private var desiredTicket = runCatching {
        File(workDir, "peer.ticket").takeIf { it.exists() }?.readText().orEmpty()
    }.getOrDefault("")
    private var startedAt = 0L
    private var sampleAt = 0L
    private var sampleBytes = 0L
    private var baseBytes = 0L
    private var peak = 0.0

    @Synchronized private fun updateProgress(item: ParallelProgress, offer: ParallelOffer) {
        val now = System.nanoTime()
        if (startedAt == 0L || item.bytes < sampleBytes) {
            startedAt = now
            sampleAt = now
            sampleBytes = item.bytes
            baseBytes = item.bytes
            peak =
                0.0
        }
        val elapsed = (now - startedAt).coerceAtLeast(1) / 1e9
        var rate = mutable.value.rateMBps
        var history = mutable.value.rateHistory
        val window = (now - sampleAt) / 1e9
        if (window >= 0.25) {
            rate = ((item.bytes - sampleBytes).coerceAtLeast(0) / 1e6 / window)
            peak = maxOf(peak, rate)
            sampleAt = now
            sampleBytes = item.bytes
            history = (history + rate).takeLast(40)
        }
        mutable.value = mutable.value.copy(
            transfer = "${item.stage} ${offer.manifest.name}",
            transferred = item.bytes, transferTotal = item.total,
            doneChunks = item.doneChunks, totalChunks = item.totalChunks,
            activeStreams = item.activeStreams,
            configuredStreams = offer.streams,
            chunkSize = offer.chunkSize,
            rateMBps = rate, peakMBps = peak,
            averageMBps = ((item.bytes - baseBytes).coerceAtLeast(0) / 1e6 / elapsed),
            rateHistory = history
        )
    }

    init {
        IrohAndroid.installAndroidContext(appContext)
        scope.launch {
            defaultNetworkChanges(appContext).distinctUntilChanged().collectLatest { network ->
                routeChanged.trySend(Unit)
                val connected = connection ?: return@collectLatest
                if (operations.value == 0) return@collectLatest
                val transferred = mutable.value.transferred
                // Give iroh time to migrate the existing connection before retrying the offer.
                delay(8_000)
                if (connection === connected && operations.value > 0 &&
                    mutable.value.transferred == transferred
                ) {
                    mutable.update {
                        it.copy(
                            status = if (network ==
                                null
                            ) {
                                "Waiting for network…"
                            } else {
                                "Reconnecting…"
                            }
                        )
                    }
                    closeTransport(connected)
                }
            }
        }
        start()
    }

    private fun closeTransport(connected: Connection) {
        runCatching { connected.close(0L, byteArrayOf()) }
    }

    fun start(relayUrl: String = "") {
        if (relayUrl.isNotBlank() && !validRelayUrl(relayUrl)) {
            mutable.value =
                mutable.value.copy(
                    status = "Enter an HTTPS relay URL without credentials or a query.",
                    busy = false
                )
            return
        }
        scope.launch {
            stopCurrent()
            mutable.value = RemoteTestState(
                status = "Connecting to iroh discovery and relay…",
                transfer = outgoing.pending()?.let {
                    "Waiting to resume ${it.manifest.name}"
                }.orEmpty()
            )
            try {
                val options = EndpointOptions(
                    preset = presetN0(),
                    secretKey = endpointKey(),
                    alpns = listOf(alpn),
                    relayMode = relayUrl.takeIf {
                        it.isNotBlank()
                    }?.let { RelayMode.customFromUrls(listOf(it)) }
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
                                        select(received, bound)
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
                                mutable.value =
                                    mutable.value.copy(code = ticket.toString(), busy = false)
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
                mutable.value =
                    RemoteTestState(
                        status = "Iroh could not start: " + e.javaClass.simpleName,
                        busy = false
                    )
            }
        }
    }

    @Synchronized fun connect(code: String) {
        val value = code.trim()
        if (runCatching { EndpointTicket.fromString(value).close() }.isFailure) {
            mutable.value = mutable.value.copy(status = "Invalid connection code", busy = false)
            return
        }
        val saved = runCatching {
            workDir.mkdirs()
            val ticketFile = File(workDir, "peer.ticket")
            File(workDir, "peer.ticket.new").apply {
                outputStream().use { stream ->
                    stream.write(value.encodeToByteArray())
                    stream.fd.sync()
                }
                ticketFile.delete()
                check(renameTo(ticketFile))
            }
        }
        if (saved.isFailure) {
            mutable.value =
                mutable.value.copy(
                    status = "Could not save peer code for reconnection",
                    busy = false
                )
            return
        }
        desiredTicket = value
        connection?.let(::closeTransport)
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
            outputStream().use { stream ->
                stream.write(bytes)
                stream.fd.sync()
            }
            check(renameTo(file))
        }
        return bytes
    }

    @Synchronized private fun reconnect() {
        connectJob?.cancel()
        connectJob = scope.launch {
            var useDiscovery = false
            while (isActive) {
                val local = endpoint
                if (local == null || connection != null) {
                    useDiscovery = false
                    withTimeoutOrNull(1_000) { routeChanged.receive() }
                    continue
                }
                val ticketText = desiredTicket
                val pendingPeer = if (ticketText.isBlank()) outgoing.pending()?.peerId else null
                if (ticketText.isBlank() && pendingPeer == null) {
                    withTimeoutOrNull(3_000) { routeChanged.receive() }
                    continue
                }
                try {
                    val ticket = ticketText.takeIf {
                        it.isNotBlank()
                    }?.let(EndpointTicket::fromString)
                    ticket.use {
                        val address = if (ticket != null) {
                            ticket.endpointAddr()
                        } else {
                            EndpointId.fromString(requireNotNull(pendingPeer)).use {
                                EndpointAddr(it, null, emptyList())
                            }
                        }
                        address.use {
                            val expected = address.id().use { it.toString() }
                            val connected = withTimeoutOrNull(12_000) {
                                if (useDiscovery && ticket != null) {
                                    address.id().use { id ->
                                        EndpointAddr(id, address.relayUrl(), emptyList()).use {
                                            local.connect(it, alpn)
                                        }
                                    }
                                } else {
                                    local.connect(address, alpn)
                                }
                            } ?: error("Connection timed out")
                            if (connected.remoteId().use { it.toString() } ==
                                expected
                            ) {
                                select(connected, local)
                            } else {
                                closeTransport(connected)
                                connected.close()
                            }
                        }
                    }
                } catch (_: CancellationException) {
                    throw CancellationException()
                } catch (_: Exception) {
                    useDiscovery = !useDiscovery
                    mutable.value = mutable.value.copy(status = "Reconnecting…", busy = false)
                    withTimeoutOrNull(3_000) { routeChanged.receive() }
                }
            }
        }
    }

    fun sendFile(uri: Uri, chunkSize: Int = 2 * 1024 * 1024, streams: Int = 4) {
        if (!preparing.compareAndSet(false, true)) return
        if (sendJob?.isActive == true) {
            preparing.set(false)
            return
        }
        scope.launch {
            val connected = connection ?: run {
                mutable.value = mutable.value.copy(transfer = "Connect to a peer first.")
                preparing.set(false)
                return@launch
            }
            try {
                val tuning = TransferTuning(chunkSize, streams)
                mutable.value =
                    mutable.value.copy(
                        transfer = "Preparing file…",
                        transferred = 0,
                        transferTotal = 0
                    )
                val resolver = appContext.contentResolver
                val rawName =
                    resolver.query(
                        uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME),
                        null,
                        null,
                        null
                    )?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    } ?: "Attachment"
                val name = rawName.filter {
                    it >= ' ' && it != '/' && it != '\\'
                }.take(200).ifBlank { "Attachment" }
                val pending = outgoing.stage(
                    connected.remoteId().toString(),
                    name,
                    resolver.openInputStream(uri)!!,
                    tuning
                )
                mutable.value =
                    mutable.value.copy(
                        transfer = "Offering $name",
                        transferTotal = pending.manifest.size
                    )
                connection?.let(::sendPending)
            } catch (_: CancellationException) {
                throw CancellationException()
            } catch (e: Exception) {
                mutable.value =
                    mutable.value.copy(
                        transfer = "Could not prepare file: ${e.javaClass.simpleName}"
                    )
            } finally {
                preparing.set(false)
            }
        }
    }

    fun sendBenchmark(megabytes: Int, chunkSize: Int, streams: Int) {
        if (!preparing.compareAndSet(false, true)) return
        if (sendJob?.isActive == true) {
            preparing.set(false)
            return
        }
        scope.launch {
            val connected = connection ?: run {
                preparing.set(false)
                return@launch
            }
            try {
                require(megabytes in setOf(10, 100, 1000))
                val tuning = TransferTuning(chunkSize, streams)
                mutable.value =
                    mutable.value.copy(
                        transfer = "Preparing $megabytes MB benchmark…",
                        transferred = 0,
                        transferTotal = 0
                    )
                val pattern = ByteArray(64 * 1024).also { java.util.Random(147).nextBytes(it) }
                val input = object : InputStream() {
                    var remaining = megabytes * 1_000_000L
                    var cursor = 0
                    override fun read(): Int {
                        if (remaining == 0L) return -1
                        remaining--
                        return pattern[(cursor++ and 65535)].toInt() and 255
                    }
                    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                        if (remaining == 0L) return -1
                        val count = minOf(length.toLong(), remaining).toInt()
                        var copied = 0
                        while (copied < count) {
                            val part = minOf(count - copied, pattern.size - (cursor and 65535))
                            pattern.copyInto(
                                bytes,
                                offset + copied,
                                cursor and 65535,
                                (cursor and 65535) + part
                            )
                            cursor += part
                            copied += part
                        }
                        remaining -= count
                        return count
                    }
                }
                val name = "Remote benchmark $megabytes MB - $streams streams.bin"
                val pending = outgoing.stage(
                    connected.remoteId().toString(),
                    name,
                    input,
                    tuning,
                    benchmark = true
                )
                mutable.value =
                    mutable.value.copy(
                        transfer = "Offering $name",
                        transferTotal = pending.manifest.size
                    )
                connection?.let(::sendPending)
            } catch (_: CancellationException) {
                throw CancellationException()
            } catch (e: Exception) {
                mutable.value =
                    mutable.value.copy(
                        transfer = "Benchmark failed to prepare: ${e.javaClass.simpleName}"
                    )
            } finally {
                preparing.set(false)
            }
        }
    }

    @Synchronized private fun sendPending(connected: Connection) {
        if (sendJob?.isActive == true) return
        val pending =
            outgoing.pending()?.takeIf { it.peerId == connected.remoteId().toString() } ?: return
        val attempt = scope.launch(start = CoroutineStart.LAZY) {
            operations.update { it + 1 }
            try {
                val manifest = pending.manifest
                mutable.value =
                    mutable.value.copy(
                        transfer = "Offering ${manifest.name}",
                        transferTotal = manifest.size
                    )
                if (pending.tuning != null) {
                    val offer =
                        ParallelOffer(
                            manifest,
                            pending.tuning.chunkSize,
                            pending.tuning.streams,
                            pending.transferId,
                            pending.benchmark
                        )
                    synchronized(this@RemoteTestLink) {
                        startedAt = 0L
                        sampleAt = 0L
                        sampleBytes =
                            0L
                        baseBytes = 0L
                        peak = 0.0
                    }
                    mutable.value =
                        mutable.value.copy(
                            rateHistory = emptyList(),
                            rateMBps = 0.0,
                            peakMBps = 0.0,
                            averageMBps = 0.0
                        )
                    val verified = parallel.send(connected, pending) { updateProgress(it, offer) }
                    if (verified) outgoing.clear(pending)
                    mutable.value = mutable.value.copy(
                        transfer = if (verified) {
                            "Receiver verified ${manifest.name} (SHA-256 matches)"
                        } else {
                            "Receiver rejected ${manifest.name}: hash mismatch"
                        },
                        activeStreams = 0,
                        rateMBps = 0.0,
                        doneChunks = if (verified) offer.totalChunks else mutable.value.doneChunks,
                        peakMBps = maxOf(mutable.value.peakMBps, mutable.value.averageMBps)
                    )
                } else {
                    connected.openBi().use { stream ->
                        stream.send().use { sending ->
                            stream.recv().use { receiving ->
                                sending.writeAll(manifest.encode())
                                val offset = bytesLong(receiving.readExact(8u))
                                require(offset in 0..manifest.size) { "Invalid resume offset" }
                                mutable.value = mutable.value.copy(
                                    transfer = if (offset >
                                        0
                                    ) {
                                        "Resuming ${manifest.name}"
                                    } else {
                                        "Sending ${manifest.name}"
                                    },
                                    transferred = offset
                                )
                                pending.file.inputStream().use { input ->
                                    input.channel.position(offset)
                                    val buffer = ByteArray(64 * 1024)
                                    var sent = offset
                                    while (sent < manifest.size) {
                                        val read = input.read(
                                            buffer,
                                            0,
                                            minOf(
                                                buffer.size.toLong(),
                                                manifest.size - sent
                                            ).toInt()
                                        )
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
                                    transfer = if (result ==
                                        1
                                    ) {
                                        "Receiver verified ${manifest.name} (SHA-256 matches)"
                                    } else {
                                        "Receiver rejected ${manifest.name}: hash mismatch"
                                    }
                                )
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                throw CancellationException()
            } catch (e: Exception) {
                mutable.value =
                    mutable.value.copy(
                        transfer = "Transfer interrupted: ${e.javaClass.simpleName}. " +
                            "Retrying saved file after reconnection."
                    )
                closeTransport(connected)
            } finally {
                operations.update { it - 1 }
                synchronized(this@RemoteTestLink) {
                    if (sendJob === coroutineContext[Job]) sendJob = null
                }
                if (outgoing.pending() != null) {
                    scope.launch {
                        delay(2000)
                        connection?.let(::sendPending)
                    }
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
                mutable.value =
                    mutable.value.copy(transfer = "Saved verified file to your chosen location.")
            } catch (e: Exception) {
                mutable.value =
                    mutable.value.copy(transfer = "Save failed: ${e.javaClass.simpleName}")
            }
        }
    }

    @Synchronized private fun select(connected: Connection, source: Endpoint) {
        if (endpoint !== source) {
            closeTransport(connected)
            connected.close()
            return
        }
        val previous = connection
        val remoteId = connected.remoteId().use { it.toString() }
        if (previous != null && previous.closeReason() == null &&
            previous.remoteId().use { it.toString() } == remoteId
        ) {
            // Both peers can dial after a handoff. Both sides choose the same connection.
            val preferred = if (source.id().use { it.toString() } <
                remoteId
            ) {
                Side.CLIENT
            } else {
                Side.SERVER
            }
            if (previous.side() == preferred || connected.side() != preferred) {
                closeTransport(connected)
                connected.close()
                return
            }
        }
        monitor?.cancel()
        streamAcceptor?.cancel()
        dataAcceptor?.cancel()
        sendJob?.cancel()
        connection?.let(::closeTransport)
        connection = connected
        mutable.value = mutable.value.copy(
            status = "Connected",
            peer = remoteId,
            busy = false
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
                    rttMs = chosen?.rttMs?.toLong() ?: connected.rtt()?.toLong()
                )
                delay(1000)
            }
        }
        streamAcceptor = scope.launch {
            while (isActive && connection === connected) {
                val stream = try {
                    connected.acceptBi()
                } catch (_: Exception) {
                    break
                }
                launch { receiveFile(connected, stream) }
            }
        }
        dataAcceptor = scope.launch {
            while (isActive && connection === connected) {
                val stream = try {
                    connected.acceptUni()
                } catch (_: Exception) {
                    break
                }
                launch {
                    try {
                        stream.use { parallel.receiveData(connected.stableId(), it) }
                    } catch (
                        _: CancellationException
                    ) {
                        throw CancellationException()
                    } catch (
                        _: Exception
                    ) { /* Invalid data stream leaves the connection available. */ }
                }
            }
        }
        sendPending(connected)
        scope.launch {
            try {
                connected.closed()
            } finally {
                synchronized(this@RemoteTestLink) {
                    if (connection === connected) {
                        monitor?.cancel()
                        streamAcceptor?.cancel()
                        dataAcceptor?.cancel()
                        connection = null
                        mutable.update {
                            it.copy(
                                status = "Disconnected",
                                peer = "",
                                path = "",
                                rttMs = null,
                                rateMBps = 0.0,
                                activeStreams = 0
                            )
                        }
                        routeChanged.trySend(Unit)
                    }
                }
                connected.close()
            }
        }
    }

    private suspend fun receiveFile(connected: Connection, stream: computer.iroh.BiStream) {
        operations.update { it + 1 }
        try {
            stream.use { bi ->
                bi.recv().use { receiving ->
                    bi.send().use { sending ->
                        val magic = receiving.readExact(4u)
                        if (java.nio.ByteBuffer.wrap(magic).int == PARALLEL_MAGIC) {
                            synchronized(this@RemoteTestLink) {
                                startedAt = 0L
                                sampleAt = 0L
                                sampleBytes =
                                    0L
                                baseBytes = 0L
                                peak = 0.0
                            }
                            mutable.value =
                                mutable.value.copy(
                                    rateHistory = emptyList(),
                                    rateMBps = 0.0,
                                    peakMBps = 0.0,
                                    averageMBps = 0.0
                                )
                            parallel.receiveControl(
                                connected.remoteId().use {
                                    it.toString()
                                },
                                connected.stableId(),
                                magic,
                                receiving,
                                sending,
                                { item, offer -> updateProgress(item, offer) },
                                { file, name, benchmark ->
                                    lastReceived = if (benchmark) null else file
                                    mutable.value = mutable.value.copy(
                                        transfer = if (benchmark) {
                                            "Verified $name: SHA-256 matches. Benchmark file removed."
                                        } else {
                                            "Verified $name: SHA-256 matches. Saved in app storage."
                                        },
                                        receivedName = if (benchmark) "" else name,
                                        activeStreams = 0
                                    )
                                }
                            )
                            return@use
                        }
                        val prefix = magic + receiving.readExact(2u)
                        val nameLength =
                            java.nio.ByteBuffer.wrap(prefix, 4, 2).short.toInt() and 0xffff
                        require(nameLength in 1..400)
                        val manifest = RemoteFileManifest.decode(
                            prefix + receiving.readExact((nameLength + 40).toUInt())
                        )
                        val store =
                            RemoteFileStore(
                                File(appContext.filesDir, "remote-test"),
                                connected.remoteId().toString(),
                                manifest
                            )
                        val offset = store.offset()
                        require(
                            manifest.size - offset <= store.completed.parentFile!!.usableSpace
                        ) {
                            "Insufficient storage"
                        }
                        mutable.value = mutable.value.copy(
                            transfer = if (offset >
                                0
                            ) {
                                "Resuming ${manifest.name}"
                            } else {
                                "Receiving ${manifest.name}"
                            },
                            transferred = offset,
                            transferTotal = manifest.size
                        )
                        sending.writeAll(longBytes(offset))
                        var received = offset
                        while (received < manifest.size) {
                            val bytes = receiving.read(
                                minOf(64 * 1024L, manifest.size - received).toUInt()
                            )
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
                            transfer = if (verified) {
                                "Verified ${manifest.name}: SHA-256 matches. Saved in app storage."
                            } else {
                                "Hash mismatch for ${manifest.name}; partial file was not accepted."
                            },
                            receivedName = if (verified) manifest.name else ""
                        )
                    }
                }
            }
        } catch (_: CancellationException) {
            throw CancellationException()
        } catch (e: Exception) {
            mutable.value =
                mutable.value.copy(
                    transfer = "Receive interrupted: ${e.javaClass.simpleName}. " +
                        "Reconnect to resume."
                )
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
        dataAcceptor?.cancel()
        connection?.let(::closeTransport)
        connection = null
        endpoint?.let { old ->
            endpoint = null
            runCatching { withTimeout(3000) { old.shutdown() } }
            old.close()
        }
    }

    override fun close() {
        scope.launch {
            stopCurrent()
            scope.cancel()
        }
    }
}
