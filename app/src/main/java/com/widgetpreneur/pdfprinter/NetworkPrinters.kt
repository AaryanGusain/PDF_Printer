package com.widgetpreneur.pdfprinter

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Xml
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class NetworkDeviceKind(val label: String) { PRINTER("Printer"), SCANNER("Scanner") }

data class SavedNetworkDevice(val id: String, val name: String, val address: String, val kind: NetworkDeviceKind)

internal class PrinterConnections(context: Context) {
    private val preferences = context.getSharedPreferences("connected_printers", Context.MODE_PRIVATE)

    fun load(): List<SavedNetworkDevice> = runCatching {
        val rows = JSONArray(preferences.getString("devices", "[]"))
        List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            SavedNetworkDevice(row.getString("id"), row.getString("name"), row.getString("address"),
                NetworkDeviceKind.valueOf(row.getString("kind")))
        }
    }.getOrDefault(emptyList())

    fun save(items: List<SavedNetworkDevice>) {
        val rows = JSONArray()
        items.forEach { device ->
            rows.put(JSONObject().put("id", device.id).put("name", device.name).put("address", device.address).put("kind", device.kind.name))
        }
        preferences.edit().putString("devices", rows.toString()).apply()
    }
}

internal data class NearbyPrinter(val name: String, val kind: NetworkDeviceKind, val info: NsdServiceInfo)
private val serviceTypes = listOf("_ipp._tcp.", "_ipps._tcp.", "_uscan._tcp.", "_uscans._tcp.")

/** Most devices announce a plain and a secure service under one name. That is one device, not two. */
internal class NearbyDevices {
    private val services = linkedMapOf<Pair<NetworkDeviceKind, String>, java.util.TreeMap<Int, NsdServiceInfo>>()

    // The plain service comes first: printers usually sign their own certificates, which Android refuses.
    val list get() = services.map { (device, found) -> NearbyPrinter(device.second, device.first, found.firstEntry()!!.value) }

    fun found(type: String, info: NsdServiceInfo) {
        services.getOrPut(key(type, info)) { java.util.TreeMap() }[serviceTypes.indexOf(type)] = info
    }

    fun lost(type: String, info: NsdServiceInfo) {
        val key = key(type, info)
        val rest = services[key] ?: return
        rest.remove(serviceTypes.indexOf(type))
        if (rest.isEmpty()) services.remove(key)
    }

    private fun key(type: String, info: NsdServiceInfo) =
        (if (type.startsWith("_ipp")) NetworkDeviceKind.PRINTER else NetworkDeviceKind.SCANNER) to info.serviceName
}

internal fun nearbyPrinters(manager: NsdManager) = callbackFlow<List<NearbyPrinter>> {
    val matches = NearbyDevices()
    val refused = java.util.concurrent.atomic.AtomicInteger()
    val listeners = serviceTypes.map { type ->
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) = synchronized(matches) {
                matches.found(type, info)
                trySend(matches.list)
                Unit
            }
            override fun onServiceLost(info: NsdServiceInfo) = synchronized(matches) {
                matches.lost(type, info)
                trySend(matches.list)
                Unit
            }
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) {
                if (refused.incrementAndGet() == serviceTypes.size) close(SearchRefused())
            }
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
        }
        manager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
        listener
    }
    awaitClose { listeners.forEach { runCatching { manager.stopServiceDiscovery(it) } } }
}

/** Android refuses to search when too many apps do it or its network service is not running. */
private class SearchRefused : Exception()

/** Looks for devices on the network for a few seconds. Whatever answers is listed at once. */
internal class DeviceSearch(private val manager: NsdManager?) {
    enum class State { IDLE, SEARCHING, DONE, IMPOSSIBLE }
    var state by mutableStateOf(State.IDLE)
        private set
    var devices by mutableStateOf<List<NearbyPrinter>>(emptyList())
        private set

    suspend fun run() {
        if (manager == null) { state = State.IMPOSSIBLE; return }
        state = State.SEARCHING
        devices = emptyList()
        try {
            withTimeoutOrNull(9_000L) { nearbyPrinters(manager).collect { devices = it } }
            state = State.DONE
        } catch (_: SearchRefused) {
            state = State.IMPOSSIBLE
        } catch (_: SecurityException) {
            state = State.IMPOSSIBLE
        } finally { if (state == State.SEARCHING) state = State.IDLE }
    }
}

@Suppress("DEPRECATION")
internal suspend fun resolveNearbyPrinter(manager: NsdManager, found: NearbyPrinter): URI =
    suspendCancellableCoroutine { continuation ->
        try {
            manager.resolveService(found.info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, error: Int) {
                    if (continuation.isActive) continuation.resumeWithException(FileProblem("Couldn’t reach this device. Try again on the same Wi-Fi."))
                }

                override fun onServiceResolved(info: NsdServiceInfo) {
                    if (!continuation.isActive) return
                    val secure = info.serviceType.trim('.').startsWith("_ipps") || info.serviceType.trim('.').startsWith("_uscans")
                    val host = info.host?.hostAddress
                    val address = runCatching {
                        val printer = found.kind == NetworkDeviceKind.PRINTER
                        val key = if (printer) "rp" else "rs"
                        val path = info.attributes[key]?.toString(Charsets.UTF_8).orEmpty().trim('/')
                            .ifBlank { if (printer) "ipp/print" else "eSCL" }
                        val scheme = if (printer) (if (secure) "ipps" else "ipp") else if (secure) "https" else "http"
                        URI(scheme, null, requireNotNull(host), info.port, "/" + path, null, null)
                    }
                    continuation.resumeWith(address)
                }
            })
        } catch (failure: Exception) {
            if (continuation.isActive) continuation.resumeWithException(failure)
        }
    }

internal fun deviceAddress(input: String, kind: NetworkDeviceKind): URI? {
    val value = input.trim()
    if (value.isEmpty() || value.any { it.isWhitespace() || it.isISOControl() }) return null
    val printer = kind == NetworkDeviceKind.PRINTER
    val defaultScheme = if (printer) "ipp" else "http"
    val uri = runCatching { URI(if ("://" in value) value else "$defaultScheme://$value") }.getOrNull() ?: return null
    if (uri.host.isNullOrEmpty() || uri.userInfo != null || uri.query != null || uri.fragment != null) return null
    val scheme = uri.scheme.lowercase(java.util.Locale.ROOT)
    if (scheme !in (if (printer) setOf("ipp", "ipps") else setOf("http", "https"))) return null
    if (uri.port != -1 && uri.port !in 1..65535) return null
    val path = uri.path.trimEnd('/').ifEmpty { if (printer) "/ipp/print" else "/eSCL" }
    return URI(scheme, null, uri.host, uri.port, path, null, null)
}

internal data class ConsumableLevel(val name: String, val percent: Int)
internal data class PrinterStatus(val title: String, val state: String?, val supplies: List<ConsumableLevel>)
internal data class ScannerOptions(val title: String, val flatbed: ScanSource?, val feeder: ScanSource?) {
    fun choose(useFeeder: Boolean) = if (useFeeder) feeder else flatbed
}
internal data class ScanSource(val format: String, val resolution: Int, val color: String, val width: Int, val height: Int)

internal fun printerStatus(address: URI): PrinterStatus {
    val fields = listOf("printer-name", "printer-make-and-model", "printer-state", "marker-names", "marker-levels", "marker-types", "printer-supply", "printer-supply-description")
    val request = ByteArrayOutputStream().apply {
        DataOutputStream(this).use { wire ->
            wire.writeByte(1)
            wire.writeByte(1)
            wire.writeShort(11)
            wire.writeInt(1)
            wire.writeByte(1)
            fun property(tag: Int, name: String, value: String) {
                val key = name.toByteArray()
                val bytes = value.toByteArray()
                wire.writeByte(tag)
                wire.writeShort(key.size)
                wire.write(key)
                wire.writeShort(bytes.size)
                wire.write(bytes)
            }
            property(0x47, "attributes-charset", "utf-8")
            property(0x48, "attributes-natural-language", "en")
            property(0x45, "printer-uri", address.toASCIIString())
            fields.forEachIndexed { index, name -> property(0x44, if (index == 0) "requested-attributes" else "", name) }
            wire.writeByte(3)
        }
    }.toByteArray()
    val transport = URI(if (address.scheme == "ipps") "https" else "http", null, address.host,
        address.port.takeIf { it >= 0 } ?: 631, address.path, null, null)
    return connected(transport, "POST", "application/ipp", request) { http ->
        if (http.responseCode != 200) throw FileProblem("The address did not return printer information.")
        val attributes = DataInputStream(http.inputStream.limited(256 * 1024)).use(::decodePrinterAttributes)
        fun strings(name: String) = attributes[name].orEmpty().map { it.toString(Charsets.UTF_8) }
        fun integers(name: String) = attributes[name].orEmpty().map { data ->
            if (data.size == 4) DataInputStream(data.inputStream()).readInt() else -1
        }
        val descriptions = strings("printer-supply-description")
        val supplyData = strings("printer-supply").map { item ->
            item.split(';').mapNotNull { element ->
                val key = element.substringBefore('=', "").trim()
                if (key.isEmpty()) null else key to element.substringAfter('=').trim()
            }.toMap()
        }
        val names = strings("marker-names")
        val kinds = strings("marker-types")
        val markers = integers("marker-levels").mapIndexedNotNull { index, value ->
            if (value !in 0..100 || kinds.getOrNull(index)?.contains("Waste", true) == true) null
            else ConsumableLevel(names.getOrNull(index)?.takeIf(String::isNotBlank) ?: "Supply " + (index + 1), value)
        }
        val levels = markers.ifEmpty {
            supplyData.mapIndexedNotNull { index, attrs ->
                val remaining = attrs["level"]?.toIntOrNull() ?: return@mapIndexedNotNull null
                val max = attrs["maxcapacity"]?.toIntOrNull() ?: return@mapIndexedNotNull null
                if (max < 1 || remaining !in 0..max || attrs["class"] == "receptacleThatIsFilled") return@mapIndexedNotNull null
                ConsumableLevel(descriptions.getOrNull(index) ?: attrs["type"].orEmpty().ifBlank { "Supply " + (index + 1) },
                    ((100L * remaining) / max).toInt())
            }
        }
        val state = when (integers("printer-state").firstOrNull()) {
            3 -> "Ready"
            4 -> "Printing"
            5 -> "Stopped"
            else -> null
        }
        val title = strings("printer-name").firstOrNull()?.takeIf(String::isNotBlank)
            ?: strings("printer-make-and-model").firstOrNull()?.takeIf(String::isNotBlank)
            ?: address.host
        PrinterStatus(title, state, levels)
    }
}

private fun decodePrinterAttributes(input: DataInputStream): Map<String, List<ByteArray>> {
    val major = input.readUnsignedByte()
    input.readUnsignedByte()
    val status = input.readUnsignedShort()
    val request = input.readInt()
    if (major !in 1..2 || status > 0xff || request != 1) throw FileProblem("The printer rejected the information request.")
    val output = linkedMapOf<String, MutableList<ByteArray>>()
    var property: String? = null
    var collection = 0
    var printerGroup = false
    while (true) {
        val tag = input.readUnsignedByte()
        if (tag == 3) break
        if (tag < 0x10) {
            property = null
            collection = 0
            printerGroup = tag == 4
            continue
        }
        if (tag == 0x7f) input.readInt()
        val key = ByteArray(input.readUnsignedShort()).also(input::readFully)
        val value = ByteArray(input.readUnsignedShort()).also(input::readFully)
        if (collection == 0 && key.isNotEmpty()) property = key.toString(Charsets.UTF_8)
        if (tag == 0x34) collection++
        if (collection > 0) {
            if (tag == 0x37) collection--
            continue
        }
        val name = property
        if (printerGroup && name != null) output.getOrPut(name, ::mutableListOf).add(value)
    }
    if (output.isEmpty()) throw FileProblem("The device didn’t return any printer details.")
    return output
}

internal fun scannerOptions(address: URI): ScannerOptions =
    connected(childAddress(address, "ScannerCapabilities"), "GET") { http ->
        if (http.responseCode != 200) throw FileProblem("The address did not return AirScan capabilities.")
        val sources = mutableMapOf<String, MutableMap<String, MutableList<String>>>()
        val global = mutableMapOf<String, MutableList<String>>()
        http.inputStream.limited(1_500_000).use { data ->
            val xml = Xml.newPullParser().apply {
                setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
                setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
                setInput(data, null)
            }
            var source: String? = null
            var sourceDepth = -1
            while (xml.eventType != XmlPullParser.END_DOCUMENT) {
                when (xml.eventType) {
                    XmlPullParser.START_TAG -> when (val key = xml.name) {
                        "PlatenInputCaps", "AdfSimplexInputCaps" -> {
                            source = key
                            sourceDepth = xml.depth
                            sources.getOrPut(key, ::mutableMapOf)
                        }
                        "AdminURI", "MakeAndModel", "DocumentFormat", "DocumentFormatExt", "ColorMode", "XResolution", "MaxWidth", "MaxHeight" -> {
                            val item = xml.nextText().trim()
                            val fields = source?.let(sources::get) ?: global
                            fields.getOrPut(key, ::mutableListOf).add(item)
                        }
                    }
                    XmlPullParser.END_TAG -> if (xml.depth == sourceDepth) { sourceDepth = -1; source = null }
                }
                xml.next()
            }
        }
        fun read(name: String): ScanSource? {
            val meta = sources[name] ?: return null
            val supported = meta["DocumentFormat"].orEmpty() + meta["DocumentFormatExt"].orEmpty()
            val format = listOf("image/jpeg", "image/png", "application/pdf").firstOrNull { it in supported } ?: return null
            val dpi = meta["XResolution"].orEmpty().mapNotNull(String::toIntOrNull).filter { it in 75..600 }
                .minByOrNull { kotlin.math.abs(it - 300) } ?: 300
            val colors = meta["ColorMode"].orEmpty()
            val mode = listOf("RGB24", "Grayscale8", "BlackAndWhite1").firstOrNull { it in colors } ?: "RGB24"
            val width = meta["MaxWidth"]?.firstOrNull()?.toIntOrNull()?.coerceIn(240, 9_000) ?: 2550
            val height = meta["MaxHeight"]?.firstOrNull()?.toIntOrNull()?.coerceIn(300, 9_000) ?: 3300
            return ScanSource(format, dpi, mode, width, height)
        }
        val flatbed = read("PlatenInputCaps")
        val feeder = read("AdfSimplexInputCaps")
        if (flatbed == null && feeder == null) throw FileProblem("This scanner doesn’t offer a supported AirScan output.")
        ScannerOptions(global["MakeAndModel"]?.firstOrNull().orEmpty().ifBlank { address.host }, flatbed, feeder)
    }

internal suspend fun scanFromDevice(address: URI, settings: ScanSource, fromFeeder: Boolean, work: File): List<File> {
    val scanXml = """<?xml version="1.0" encoding="UTF-8"?>
        <scan:ScanSettings xmlns:scan="http://schemas.hp.com/imaging/escl/2011/05/03" xmlns:pwg="http://www.pwg.org/schemas/2010/12/sm">
        <pwg:Version>2.0</pwg:Version><scan:Intent>Document</scan:Intent>
        <pwg:ScanRegions><pwg:ScanRegion><pwg:XOffset>0</pwg:XOffset><pwg:YOffset>0</pwg:YOffset>
        <pwg:Width>${settings.width}</pwg:Width><pwg:Height>${settings.height}</pwg:Height>
        </pwg:ScanRegion></pwg:ScanRegions>
        <pwg:DocumentFormat>${settings.format}</pwg:DocumentFormat><scan:DocumentFormatExt>${settings.format}</scan:DocumentFormatExt>
        <pwg:InputSource>${if (fromFeeder) "Feeder" else "Platen"}</pwg:InputSource>
        <scan:XResolution>${settings.resolution}</scan:XResolution><scan:YResolution>${settings.resolution}</scan:YResolution>
        <scan:ColorMode>${settings.color}</scan:ColorMode></scan:ScanSettings>""".trimIndent().toByteArray()
    val endpoint = childAddress(address, "ScanJobs")
    val job = connected(endpoint, "POST", "text/xml", scanXml) { http ->
        if (http.responseCode != 201) throw FileProblem("The scanner did not start the job. Check the paper and scanner status.")
        val location = http.getHeaderField("Location") ?: throw FileProblem("The scanner didn’t return a job address.")
        val raw = endpoint.resolve(location)
        if (raw.scheme !in setOf("http", "https") || raw.path.isNullOrEmpty() || raw.userInfo != null) {
            throw FileProblem("The scanner returned an invalid job address.")
        }
        // Devices occasionally advertise localhost or omit the port in Location.
        URI(address.scheme, null, address.host, address.port, raw.path, null, null)
    }
    val results = mutableListOf<File>()
    try {
        while (results.size < 100) {
            coroutineContext.ensureActive()
            var retries = 0
            var status: Int
            do {
                val current = coroutineContext
                status = connected(childAddress(job, "NextDocument"), "GET", timeout = 35_000) { http ->
                    val code = http.responseCode
                    if (code == 200) {
                        val extension = when (http.contentType?.substringBefore(';')?.trim()) {
                            "image/jpeg", "image/jpg" -> "jpg"
                            "image/png" -> "png"
                            "application/pdf" -> "pdf"
                            else -> throw FileProblem("The scanner returned an unsupported file format.")
                        }
                        val output = File(work, "Page " + (results.size + 1) + "." + extension)
                        http.inputStream.limited(64 * 1024 * 1024).use { input ->
                            storing { output.outputStream() }.use { destination ->
                                val buffer = ByteArray(32 * 1024)
                                while (true) {
                                    current.ensureActive()
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    storing { destination.write(buffer, 0, read) }
                                }
                            }
                        }
                        results.add(output)
                    }
                    code
                }
                if (status == 503 && retries++ < 25) delay(1000) else break
            } while (true)
            if (status in setOf(404, 410) && results.isNotEmpty() && fromFeeder) break
            if (status != 200) throw FileProblem("The scanner did not return the next page. Check its paper and connection.")
            if (!fromFeeder) break
        }
        if (results.isEmpty()) throw FileProblem("The scanner did not return any pages.")
        if (fromFeeder && results.size == 100) throw FileProblem("Scan documents in batches of fewer than 100 feeder pages.")
        return results
    } finally {
        runCatching { connected(job, "DELETE", timeout = 2200) { it.responseCode } }
    }
}

internal fun newDevice(kind: NetworkDeviceKind, name: String, address: URI) =
    SavedNetworkDevice(UUID.randomUUID().toString(), name.take(150), address.toASCIIString(), kind)

/** Whatever goes wrong on the wire is about the device or the Wi-Fi, never about a file. */
internal inline fun <T> reachingDevice(use: () -> T): T = try { use() }
    catch (problem: FileProblem) { throw problem }
    catch (_: IOException) { throw FileProblem("Couldn’t reach this device. Check its address and Wi-Fi connection.") }
    catch (_: XmlPullParserException) { throw FileProblem("This device sent an answer the app can’t read.") }

/** A full phone is not the scanner’s fault. */
private inline fun <T> storing(use: () -> T): T = try { use() }
    catch (_: IOException) { throw FileProblem("Couldn’t save the scanned page. Check available storage.") }

private fun childAddress(root: URI, path: String) = URI(root.toASCIIString().trimEnd('/') + "/" + path)

private fun <T> connected(address: URI, method: String, mime: String? = null, payload: ByteArray? = null,
                          timeout: Int = 8000, use: (HttpURLConnection) -> T): T {
    val http = address.toURL().openConnection() as HttpURLConnection
    try {
        http.requestMethod = method
        http.connectTimeout = minOf(timeout, 5000)
        http.readTimeout = timeout
        http.instanceFollowRedirects = false
        if (payload != null) {
            http.doOutput = true
            if (mime != null) http.setRequestProperty("Content-Type", mime)
            http.setFixedLengthStreamingMode(payload.size)
            http.outputStream.use { it.write(payload) }
        }
        return use(http)
    } finally { http.disconnect() }
}
