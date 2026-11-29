package dev.lanchatshare

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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

@Composable internal fun RemoteTestSetting(open: () -> Unit) {
    ListItem(
        headlineContent = { Text("Remote Test") },
        supportingContent = { Text("Connect and send files across networks") },
        modifier = Modifier.fillMaxWidth(),
        trailingContent = { TextButton(onClick = open) { Text("Open") } },
    )
}

@Composable internal fun RemoteTestScreen() {
    val context = LocalContext.current
    val link = remember { RemoteTestLink(context) }
    DisposableEffect(link) { onDispose { link.close() } }
    val state by link.state.collectAsStateWithLifecycle()
    var peerCode by remember { mutableStateOf("") }
    var relayUrl by remember { mutableStateOf("") }
    val scan = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let { peerCode = it }
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(link::sendFile)
    }
    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri?.let(link::saveReceived)
    }
    val qr = remember(state.code) {
        state.code.takeIf(String::isNotBlank)?.let { code ->
            runCatching { BarcodeEncoder().encodeBitmap(code, BarcodeFormat.QR_CODE, 400, 400).asImageBitmap() }.getOrNull()
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Remote Test", style = MaterialTheme.typography.headlineMedium)
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Remote file sharing", style = MaterialTheme.typography.titleLarge)
                Text(if (state.peer.isNotBlank()) "Connected · ${state.path}" else "Connect the two phones below, then send a file.")
                Button(
                    onClick = { pickFile.launch(arrayOf("*/*")) },
                    enabled = state.peer.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Send file remotely") }
            }
        }
        Text("This test uses the phone's internet. Mobile data charges may apply. Relayed links can be slower.")
        Text(state.status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })

        Text("Your connection code", style = MaterialTheme.typography.titleMedium)
        if (qr != null) Image(qr, "QR code containing your connection code", Modifier.size(240.dp))
        SelectionContainer {
            Text(state.code.ifBlank { "Preparing code…" }, style = MaterialTheme.typography.bodySmall)
        }
        OutlinedButton(
            onClick = {
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Remote connection code", state.code))
            },
            enabled = state.code.isNotBlank(),
        ) { Text("Copy code") }

        HorizontalDivider()
        Text("Connect to another phone", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = peerCode,
            onValueChange = { peerCode = it },
            label = { Text("Peer connection code") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            maxLines = 5,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { scan.launch(ScanOptions()) }) { Text("Scan QR") }
            Button(
                onClick = { link.connect(peerCode) },
                enabled = state.code.isNotBlank() && peerCode.isNotBlank() && !state.busy,
            ) { Text("Connect") }
        }
        if (state.peer.isNotBlank()) {
            Text("Connected peer: " + state.peer)
            Text("Path: " + state.path)
            Text("RTT: " + (state.rttMs?.let { "$it ms" } ?: "Measuring…"))
        }
        if (state.transfer.isNotBlank()) {
            Text(state.transfer, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (state.transferTotal > 0) {
                LinearProgressIndicator(
                    progress = { state.transferred.toFloat() / state.transferTotal.toFloat() },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("${state.transferred / 1_000_000} / ${state.transferTotal / 1_000_000} MB")
            }
        }
        if (state.receivedName.isNotBlank()) {
            OutlinedButton(onClick = { saveFile.launch(state.receivedName) }) { Text("Save verified file") }
        }

        HorizontalDivider()
        Text("Relay", style = MaterialTheme.typography.titleMedium)
        Text("Blank uses iroh's free public relays and address lookup. A custom relay must serve HTTPS.")
        OutlinedTextField(
            value = relayUrl,
            onValueChange = { relayUrl = it },
            label = { Text("Custom relay URL (optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            isError = relayUrl.isNotBlank() && !RemoteTestLink.validRelayUrl(relayUrl),
        )
        OutlinedButton(
            onClick = { link.start(relayUrl.trim()) },
            enabled = !state.busy && (relayUrl.isBlank() || RemoteTestLink.validRelayUrl(relayUrl.trim())),
        ) { Text("Apply relay and restart") }
    }
}
