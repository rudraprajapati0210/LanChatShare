package dev.lanchatshare

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import dev.lanchatshare.connectivity.RemoteTestLink

@Composable internal fun remoteTestSetting(open: () -> Unit) {
    ListItem(
        headlineContent = { Text("Remote Test") },
        supportingContent = { Text("Connect and send files across networks") },
        modifier = Modifier.fillMaxWidth(),
        trailingContent = { TextButton(onClick = open) { Text("Open") } }
    )
}

@Composable internal fun remoteTestScreen() {
    val context = LocalContext.current
    val link = remember { RemoteSession.open(context) }
    val state by link.state.collectAsStateWithLifecycle()
    val active by link.activeOperations.collectAsStateWithLifecycle()
    var peerCode by remember { mutableStateOf("") }
    var relayUrl by remember { mutableStateOf("") }
    var streamCount by remember { mutableIntStateOf(4) }
    var chunkSize by remember { mutableIntStateOf(2 * 1024 * 1024) }
    var benchmarkMB by remember { mutableIntStateOf(100) }
    var showBenchmark by remember { mutableStateOf(false) }
    val scan = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let { peerCode = it }
    }
    val pickFile =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let { link.sendFile(it, chunkSize, streamCount) }
        }
    val saveFile =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream")
        ) { uri ->
            uri?.let(link::saveReceived)
        }
    val qr = remember(state.code) {
        state.code.takeIf(String::isNotBlank)?.let { code ->
            runCatching {
                BarcodeEncoder().encodeBitmap(code, BarcodeFormat.QR_CODE, 400, 400).asImageBitmap()
            }.getOrNull()
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Remote Test", style = MaterialTheme.typography.headlineMedium)
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Remote file sharing", style = MaterialTheme.typography.titleLarge)
                Text(
                    if (state.peer.isNotBlank()) {
                        "Connected · ${state.path}"
                    } else {
                        "Connect the two phones below, then send a file."
                    }
                )
                Button(
                    onClick = { pickFile.launch(arrayOf("*/*")) },
                    enabled =
                        state.peer.isNotBlank() && active == 0 &&
                            !state.transfer.startsWith("Preparing"),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Send file remotely") }
                TextButton(onClick = { showBenchmark = !showBenchmark }) {
                    Text(if (showBenchmark) "Hide benchmark controls" else "Benchmark controls")
                }
                if (showBenchmark) {
                    Text("Streams", style = MaterialTheme.typography.titleMedium)
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(1, 2, 4, 8).forEach { value ->
                            FilterChip(streamCount == value, {
                                streamCount = value
                            }, { Text("$value") })
                        }
                    }
                    Text("Chunk size", style = MaterialTheme.typography.titleMedium)
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            512 * 1024,
                            1024 * 1024,
                            2 * 1024 * 1024,
                            4 * 1024 * 1024
                        ).forEach { value ->
                            FilterChip(chunkSize == value, { chunkSize = value }, {
                                Text(
                                    if (value <
                                        1024 * 1024
                                    ) {
                                        "512 KB"
                                    } else {
                                        "${value / (1024 * 1024)} MB"
                                    }
                                )
                            })
                        }
                    }
                    Text("Benchmark file", style = MaterialTheme.typography.titleMedium)
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(10, 100, 1000).forEach { value ->
                            FilterChip(benchmarkMB == value, {
                                benchmarkMB = value
                            }, { Text("$value MB") })
                        }
                    }
                    OutlinedButton(
                        onClick = { link.sendBenchmark(benchmarkMB, chunkSize, streamCount) },
                        enabled =
                            state.peer.isNotBlank() && active == 0 &&
                                !state.transfer.startsWith("Preparing"),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Run remote benchmark") }
                }
                if (state.transfer.isNotBlank()) {
                    Text(state.transfer, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    if (state.transferTotal > 0) {
                        LinearProgressIndicator(
                            progress = {
                                state.transferred.toFloat() / state.transferTotal.toFloat()
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                        val transferredMB = state.transferred / 1_000_000
                        val totalMB = state.transferTotal / 1_000_000
                        val chunks = "${state.doneChunks}/${state.totalChunks} chunks"
                        Text("$transferredMB / $totalMB MB · $chunks")
                        val streams = "${state.activeStreams}/${state.configuredStreams}"
                        val rateLabel = "%.2f MB/s now · %.2f peak · %.2f average".format(
                            state.rateMBps,
                            state.peakMBps,
                            state.averageMBps
                        )
                        Text("$streams streams · $rateLabel")
                        if (state.rateHistory.size >= 2) {
                            val colour = MaterialTheme.colorScheme.primary
                            Canvas(Modifier.fillMaxWidth().height(64.dp)) {
                                val values = state.rateHistory
                                val top = maxOf(1.0, values.maxOrNull() ?: 1.0)
                                values.zipWithNext().forEachIndexed { index, pair ->
                                    val x1 = size.width * index / (values.size - 1)
                                    val x2 = size.width * (index + 1) / (values.size - 1)
                                    drawLine(
                                        colour,
                                        Offset(
                                            x1,
                                            size.height * (1 - pair.first / top).toFloat()
                                        ),
                                        Offset(x2, size.height * (1 - pair.second / top).toFloat()),
                                        strokeWidth = 3.dp.toPx()
                                    )
                                }
                            }
                        }
                    }
                }
                if (state.receivedName.isNotBlank()) {
                    OutlinedButton(onClick = {
                        saveFile.launch(state.receivedName)
                    }) { Text("Save verified file") }
                }
            }
        }
        Text(
            "This test uses the phone's internet. Mobile data charges may apply. " +
                "Relayed links can be slower."
        )
        Text(state.status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })

        Text("Your connection code", style = MaterialTheme.typography.titleMedium)
        if (qr != null) Image(qr, "QR code containing your connection code", Modifier.size(240.dp))
        SelectionContainer {
            Text(
                state.code.ifBlank {
                    "Preparing code…"
                },
                style = MaterialTheme.typography.bodySmall
            )
        }
        OutlinedButton(
            onClick = {
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Remote connection code", state.code))
            },
            enabled = state.code.isNotBlank()
        ) { Text("Copy code") }

        HorizontalDivider()
        Text("Connect to another phone", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = peerCode,
            onValueChange = { peerCode = it },
            label = { Text("Peer connection code") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            maxLines = 5
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { scan.launch(ScanOptions()) }) { Text("Scan QR") }
            Button(
                onClick = { link.connect(peerCode) },
                enabled = state.code.isNotBlank() && peerCode.isNotBlank() && !state.busy
            ) { Text("Connect") }
        }
        if (state.peer.isNotBlank()) {
            Text("Connected peer: " + state.peer)
            Text("Path: " + state.path)
            Text("RTT: " + (state.rttMs?.let { "$it ms" } ?: "Measuring…"))
        }

        HorizontalDivider()
        Text("Relay", style = MaterialTheme.typography.titleMedium)
        Text(
            "Blank uses iroh's free public relays and address lookup. A custom relay must serve HTTPS."
        )
        OutlinedTextField(
            value = relayUrl,
            onValueChange = { relayUrl = it },
            label = { Text("Custom relay URL (optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            isError = relayUrl.isNotBlank() && !RemoteTestLink.validRelayUrl(relayUrl)
        )
        OutlinedButton(
            onClick = { link.start(relayUrl.trim()) },
            enabled =
                !state.busy && (
                    relayUrl.isBlank() || RemoteTestLink.validRelayUrl(
                        relayUrl.trim()
                    )
                    )
        ) { Text("Apply relay and restart") }
    }
}
