package com.widgetpreneur.pdfprinter

import android.net.nsd.NsdManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withTimeoutOrNull

internal sealed interface DeviceReading {
    data class Printer(val status: PrinterStatus) : DeviceReading
    data class Scanner(val options: ScannerOptions) : DeviceReading
}

@Composable
fun PrinterDevicesScreen(model: WorkspaceModel) {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(NsdManager::class.java) }
    var searching by remember { mutableStateOf(false) }
    var searched by remember { mutableStateOf(false) }
    var nearby by remember { mutableStateOf<List<NearbyPrinter>>(emptyList()) }
    var showAddress by remember { mutableStateOf(false) }

    LaunchedEffect(searching) {
        if (searching && manager != null) {
            try { withTimeoutOrNull(9000L) { nearbyPrinters(manager).collect { nearby = it } } }
            catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) {}
            searching = false
            searched = true
        }
    }
    FlowColumn {
        ActionRow(if (searching) "Stop searching" else "Find nearby devices", "Look for printers and AirScan scanners on Wi-Fi",
            Icons.Rounded.Search, tone = ActionTone.INDIGO) {
            if (manager == null) model.error = "This Android device can’t look for nearby printers."
            else searching = !searching
        }
        ActionRow("Add by address", "Use an IPP printer or AirScan address", Icons.Rounded.Add, tone = ActionTone.AQUA) {
            showAddress = true
        }

        if (searching) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (nearby.isNotEmpty()) {
            SectionLabel("Nearby devices")
            for (device in nearby) ActionRow(device.name, device.kind.label,
                if (device.kind == NetworkDeviceKind.PRINTER) Icons.Rounded.Print else Icons.Rounded.DocumentScanner,
                tone = ActionTone.MINT) {
                if (manager != null) model.connectNetworkDevice(manager, device)
            }
        } else if (searched && !searching) {
            EmptyCard("No nearby devices found", "Connect your phone to the same Wi-Fi or add a device by address.")
        }

        SectionLabel("Saved devices")
        if (model.networkDevices.isEmpty()) {
            EmptyCard("No devices saved", "Add a printer to check its status or a scanner to capture a document.")
        } else {
            for (device in model.networkDevices) ActionRow(device.name, device.kind.label,
                if (device.kind == NetworkDeviceKind.PRINTER) Icons.Rounded.Print else Icons.Rounded.DocumentScanner,
                tone = ActionTone.VIOLET) { model.refreshNetworkDevice(device) }
        }
    }
    if (showAddress) DeviceAddressDialog(onClose = { showAddress = false }) { kind, address ->
        showAddress = false
        model.connectNetworkDevice(kind, address)
    }
}

@Composable
private fun DeviceAddressDialog(onClose: () -> Unit, add: (NetworkDeviceKind, String) -> Unit) {
    var kind by remember { mutableStateOf(NetworkDeviceKind.PRINTER) }
    var address by remember { mutableStateOf("") }
    val valid = deviceAddress(address, kind) != null
    AlertDialog(onDismissRequest = onClose, title = { Text("Add a device") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (option in NetworkDeviceKind.entries) {
                    FilterChip(kind == option, { kind = option }, { Text(option.label) })
                }
            }
            OutlinedTextField(address, { address = it.take(600) }, label = { Text("Device address") },
                placeholder = { Text(if (kind == NetworkDeviceKind.PRINTER) "ipp://printer.local/ipp/print" else "http://scanner.local/eSCL") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
        }
    }, confirmButton = { TextButton(enabled = valid, onClick = { add(kind, address) }) { Text("Connect") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } })
}

@Composable
internal fun PrinterDeviceScreen(device: SavedNetworkDevice, reading: DeviceReading, model: WorkspaceModel) {
    var feeder by remember(device.id) { mutableStateOf((reading as? DeviceReading.Scanner)?.options?.flatbed == null) }
    var remove by remember { mutableStateOf(false) }
    FlowColumn {
        when (reading) {
            is DeviceReading.Printer -> {
                SectionLabel(reading.status.title)
                Text(reading.status.state ?: "Printer connected", color = MaterialTheme.colorScheme.onSurfaceVariant)
                SectionLabel("Ink and toner")
                if (reading.status.supplies.isEmpty()) {
                    Text("This printer did not report supply levels.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                for (supply in reading.status.supplies) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(supply.name, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                        Text(supply.percent.toString() + "%")
                    }
                    LinearProgressIndicator({ supply.percent / 100f }, Modifier.fillMaxWidth())
                }
                ActionRow("Refresh status", "Read the latest details from the printer", Icons.Rounded.Print, tone = ActionTone.INDIGO) {
                    model.refreshNetworkDevice(device)
                }
            }
            is DeviceReading.Scanner -> {
                SectionLabel(reading.options.title)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (reading.options.flatbed != null) FilterChip(!feeder, { feeder = false }, { Text("Flatbed") })
                    if (reading.options.feeder != null) FilterChip(feeder, { feeder = true }, { Text("Document feeder") })
                }
                val options = reading.options.choose(feeder)
                if (options != null) {
                    Text(options.resolution.toString() + " dpi", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    PrimaryAction("Scan from device", icon = Icons.Rounded.DocumentScanner) {
                        model.scanNetworkDevice(device, options, feeder)
                    }
                }
            }
        }
        TextButton(onClick = { remove = true }) { Text("Remove saved device") }
    }
    if (remove) AlertDialog(onDismissRequest = { remove = false }, title = { Text("Remove this saved device?") },
        text = { Text(device.name) },
        confirmButton = { TextButton(onClick = { remove = false; model.forgetNetworkDevice(device) }) { Text("Remove") } },
        dismissButton = { TextButton(onClick = { remove = false }) { Text("Cancel") } })
}
