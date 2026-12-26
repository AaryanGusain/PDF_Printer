package com.widgetpreneur.pdfprinter

import android.content.Context
import android.print.PrintJobInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

private const val STATUS_UNAVAILABLE = -1

data class PrintHistoryEntry(val id: String, val systemId: String, val title: String,
                             val pages: Int, val time: Long, val status: Int, val webAddress: String? = null, val archived: Boolean = true,
                             /** The files in My Files that were printed. Without them there is no copy for reprinting either. */
                             val sources: List<String> = emptyList()) {
    val statusLabel get() = when (status) {
        PrintJobInfo.STATE_CREATED -> "Waiting for confirmation"
        PrintJobInfo.STATE_QUEUED -> "Queued"
        PrintJobInfo.STATE_STARTED -> "Printing"
        PrintJobInfo.STATE_BLOCKED -> "Needs attention"
        PrintJobInfo.STATE_COMPLETED -> "Completed"
        PrintJobInfo.STATE_FAILED -> "Failed"
        PrintJobInfo.STATE_CANCELED -> "Canceled"
        else -> "Status unavailable"
    }

    val active get() = status in setOf(PrintJobInfo.STATE_QUEUED, PrintJobInfo.STATE_STARTED, PrintJobInfo.STATE_BLOCKED)
    val failed get() = status == PrintJobInfo.STATE_FAILED

    val finished get() = status in setOf(PrintJobInfo.STATE_COMPLETED, PrintJobInfo.STATE_FAILED,
        PrintJobInfo.STATE_CANCELED, STATUS_UNAVAILABLE)
}

internal class PrintHistoryStore(context: Context) {
    private val root = File(context.filesDir, "print-history")
    private val prefs = context.getSharedPreferences("print_history", Context.MODE_PRIVATE)

    fun load(): List<PrintHistoryEntry> = runCatching {
        val list = JSONArray(prefs.getString("jobs", "[]"))
        (0 until list.length()).map { index ->
            val item = list.getJSONObject(index)
            PrintHistoryEntry(item.getString("id"), item.getString("systemId"), item.getString("title"),
                item.getInt("pages"), item.getLong("time"), item.getInt("status"),
                item.optString("webAddress").takeIf(String::isNotBlank), item.optBoolean("archived", true),
                item.optJSONArray("sources")?.let { ids -> List(ids.length(), ids::getString) }.orEmpty())
        }
    }.getOrDefault(emptyList())

    fun save(entries: List<PrintHistoryEntry>) {
        val data = JSONArray()
        entries.forEach { entry ->
            data.put(JSONObject().put("id", entry.id).put("systemId", entry.systemId).put("title", entry.title)
                .put("pages", entry.pages).put("time", entry.time).put("status", entry.status)
                .put("webAddress", entry.webAddress).put("archived", entry.archived)
                .put("sources", JSONArray(entry.sources)))
        }
        prefs.edit().putString("jobs", data.toString()).apply()
    }

    fun archive(file: File): String {
        val id = UUID.randomUUID().toString()
        val target = source(id)
        try {
            target.parentFile?.makeDirectory()
            file.copyTo(target)
            return id
        } catch (failure: Exception) {
            remove(id)
            throw failure
        }
    }

    fun source(id: String): File = File(File(root, id), "job.pdf")

    fun remove(id: String) { source(id).parentFile?.deleteRecursively() }

    fun cleanOrphans(ids: Set<String>) {
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1_000
        root.listFiles().orEmpty().filter { it.name !in ids && it.lastModified() < cutoff }.forEach { it.deleteRecursively() }
    }
}

/**
 * How long to wait before asking Android about the print jobs again, or null to stop until people come back.
 * A job can wait for days for a printer that is switched off. [away] is how long the app has not been on screen.
 */
internal fun nextPrintCheck(active: Boolean, failedIsListed: Boolean, away: Long?): Long? = when {
    away != null -> if (active && away < 120_000L) 5_000L else null
    active -> 1_500L
    // Android's notification can restart it.
    failedIsListed -> 5_000L
    else -> null
}

internal fun refreshPrintHistory(entries: List<PrintHistoryEntry>, states: Map<String, Int>, now: Long): List<PrintHistoryEntry> =
    entries.map { entry ->
        // A failed job can be restarted from Android's notification, so it stays open to news.
        if (entry.finished && !entry.failed) entry
        else {
            val status = states[entry.systemId] ?: if (now - entry.time > 8_000L && !entry.failed) STATUS_UNAVAILABLE else entry.status
            if (status == entry.status) entry else entry.copy(status = status)
        }
    }

@Composable
fun PrinterConnectionScreen(jobCount: Int, settings: () -> Unit, testPage: () -> Unit, history: () -> Unit, devices: () -> Unit) {
    FlowColumn {
        PrinterArtwork(sample = false, height = 168.dp)
        SectionLabel("Connect a printer")
        Text("Connect your phone and printer to the same Wi-Fi. Android lists available printers when you open the test page.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        PrimaryAction("Find printers with a test page", icon = Icons.Rounded.Print, onClick = testPage)
        ActionRow("Printing settings", "Enable or add a print service in Android", Icons.Rounded.Settings,
            tone = ActionTone.AQUA, onClick = settings)
        ActionRow("Printers and scanners", "Check ink or scan from a network device", Icons.Rounded.Print,
            tone = ActionTone.MINT, onClick = devices)
        ActionRow("Print History", if (jobCount == 1) "1 job" else "$jobCount jobs", Icons.Rounded.History,
            tone = ActionTone.VIOLET, onClick = history)
        SectionLabel("If your printer is missing")
        Text("Make sure the printer is awake and on the same network. Open Printing settings to turn on a compatible service, then try the test page again.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun PrintHistoryScreen(entries: List<PrintHistoryEntry>, reprint: (PrintHistoryEntry) -> Unit,
                       manage: (PrintHistoryEntry, Boolean) -> Unit, clear: () -> Unit) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    var canceling by rememberSaveable { mutableStateOf<String?>(null) }
    val largeText = LocalDensity.current.fontScale >= 1.4f
    Column(Modifier.fillMaxSize().padding(horizontal = 17.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)) {
        if (entries.isEmpty()) EmptyCard("No print jobs", "Jobs started from this app appear here.")
        else {
            Text("Status from Android printing", color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(entries, key = { it.id }) { entry ->
                    val buttons = @Composable {
                        when {
                            entry.active -> TextButton(onClick = { canceling = entry.id }) { Text("Cancel job") }
                            entry.failed -> TextButton(onClick = { manage(entry, true) }) { Text("Restart") }
                        }
                        if (!entry.active && (entry.archived || entry.webAddress != null)) TextButton(onClick = { reprint(entry) }) {
                            Text(if (entry.archived) "Reprint" else "Open page")
                        }
                    }
                    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(15.dp)).padding(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                            IconBox(Icons.Rounded.Print, 38.dp, if (entry.status == PrintJobInfo.STATE_COMPLETED) ActionTone.MINT else ActionTone.VIOLET)
                            Column(Modifier.weight(1f)) {
                                Text(entry.title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                                Text(entry.statusLabel + " · " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(entry.time)),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (!largeText) Column(horizontalAlignment = Alignment.End) { buttons() }
                        }
                        // Beside large buttons there would be no room for the words.
                        if (largeText) FlowRow(Modifier.align(Alignment.End)) { buttons() }
                    }
                }
            }
            TextButton(onClick = { confirm = true }, modifier = Modifier.align(Alignment.End)) { Text("Clear history") }
        }
    }
    entries.firstOrNull { it.id == canceling }?.let { entry ->
        AppDialog("Cancel print job?", { canceling = null },
            confirmButton = { TextButton(onClick = { canceling = null; manage(entry, false) }) { Text("Cancel job") } },
            dismissButton = { TextButton(onClick = { canceling = null }) { Text("Keep printing") } }) { Text(entry.title) }
    }
    if (confirm) AppDialog("Clear print history?", { confirm = false },
        confirmButton = { TextButton(onClick = { confirm = false; clear() }) { Text("Clear") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }) {
        Text("This clears the job list and copies kept for reprinting.")
    }
}
