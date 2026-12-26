package com.widgetpreneur.pdfprinter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.nsd.NsdServiceInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.Collections
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class NetworkPrinterTest {
    @Test fun aDeviceWithPlainAndSecureServicesIsListedOnce() {
        val services = listOf("_ipps._tcp.", "_ipp._tcp.", "_uscan._tcp.").associateWith { type ->
            NsdServiceInfo().apply { serviceName = "Office Printer"; serviceType = type }
        }
        val nearby = NearbyDevices()
        services.forEach(nearby::found)
        assertEquals(listOf(NetworkDeviceKind.PRINTER, NetworkDeviceKind.SCANNER), nearby.list.map { it.kind })
        assertEquals("The plain service is preferred", "_ipp._tcp.", nearby.list.first().info.serviceType)
        nearby.lost("_ipp._tcp.", services.getValue("_ipp._tcp."))
        assertEquals("The secure service still answers", "_ipps._tcp.", nearby.list.first().info.serviceType)
        nearby.lost("_ipps._tcp.", services.getValue("_ipps._tcp."))
        assertEquals(listOf(NetworkDeviceKind.SCANNER), nearby.list.map { it.kind })
    }

    @Test fun readsActualIppResponseAndRetrievesAnAirScanPage() = runBlocking {
        val image = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
        val jpeg = try {
            ByteArrayOutputStream().apply { image.compress(Bitmap.CompressFormat.JPEG, 92, this) }.toByteArray()
        } finally { image.recycle() }
        val calls = Collections.synchronizedList(mutableListOf<String>())
        val app = ApplicationProvider.getApplicationContext<Context>()
        val scratch = DocumentLibrary(app).scratch()
        try {
            LocalDevices { request, body ->
                calls.add(request)
                when (request) {
                    "POST /ipp/print" -> {
                        val prefix = DataInputStream(body.inputStream())
                        require(prefix.readUnsignedShort() == 0x0101 && prefix.readUnsignedShort() == 11)
                        Reply(200, "application/ipp", simulatedPrinter())
                    }
                    "GET /eSCL/ScannerCapabilities" -> Reply(200, "text/xml", capabilities.toByteArray())
                    "POST /eSCL/ScanJobs" -> {
                        require("<pwg:InputSource>Platen</pwg:InputSource>" in body.toString(Charsets.UTF_8))
                        Reply(201, "text/plain", location = "http://device.invalid/eSCL/ScanJobs/test")
                    }
                    "GET /eSCL/ScanJobs/test/NextDocument" ->
                        if (calls.count { it == request } == 1) Reply(503, "text/plain") else Reply(200, "image/jpeg", jpeg)
                    "DELETE /eSCL/ScanJobs/test" -> Reply(204, "text/plain")
                    else -> Reply(404, "text/plain")
                }
            }.use { mock ->
                val printer = requireNotNull(deviceAddress("ipp://127.0.0.1:" + mock.port, NetworkDeviceKind.PRINTER))
                val status = printerStatus(printer)
                assertEquals("Ridge Studio Printer", status.title)
                assertEquals("Ready", status.state)
                assertEquals(listOf(ConsumableLevel("Black", 42), ConsumableLevel("Cyan", 70)), status.supplies)
                val scanner = requireNotNull(deviceAddress("http://127.0.0.1:" + mock.port, NetworkDeviceKind.SCANNER))
                val readback = scannerOptions(scanner)
                assertEquals("Ridge Studio AirScan", readback.title)
                val source = requireNotNull(readback.flatbed)
                assertEquals(300, source.resolution)
                assertEquals(2550, source.width)
                val received = scanFromDevice(scanner, source, false, scratch)
                assertArrayEquals(jpeg, received.single().readBytes())
                val engine = PdfEngine(app)
                val pdf = engine.imagesToPdf(received, scratch.resolve("Network scan.pdf"))
                assertEquals(1, engine.check(pdf, FileKind.PDF))
                assertTrue("DELETE /eSCL/ScanJobs/test" in calls)
            }
        } finally { scratch.deleteRecursively() }
    }

    private fun simulatedPrinter() = ByteArrayOutputStream().apply {
        DataOutputStream(this).use { response ->
            response.writeShort(0x0200)
            response.writeShort(0)
            response.writeInt(1)
            response.writeByte(4)
            fun attribute(tag: Int, name: String, bytes: ByteArray) {
                response.writeByte(tag)
                response.writeShort(name.length)
                response.write(name.toByteArray())
                response.writeShort(bytes.size)
                response.write(bytes)
            }
            attribute(0x42, "printer-name", "Ridge Studio Printer".toByteArray())
            attribute(0x23, "printer-state", byteArrayOf(0, 0, 0, 3))
            attribute(0x42, "marker-names", "Black".toByteArray())
            attribute(0x42, "", "Cyan".toByteArray())
            attribute(0x21, "marker-levels", byteArrayOf(0, 0, 0, 42))
            attribute(0x21, "", byteArrayOf(0, 0, 0, 70))
            response.writeByte(3)
        }
    }.toByteArray()

    private val capabilities = """
        <scan:ScannerCapabilities xmlns:scan="http://schemas.hp.com/imaging/escl/2011/05/03" xmlns:pwg="http://www.pwg.org/schemas/2010/12/sm">
          <pwg:MakeAndModel>Ridge Studio AirScan</pwg:MakeAndModel>
          <scan:Platen><scan:PlatenInputCaps><scan:MaxWidth>2550</scan:MaxWidth><scan:MaxHeight>3300</scan:MaxHeight>
            <scan:SettingProfiles><scan:SettingProfile>
              <scan:ColorModes><scan:ColorMode>RGB24</scan:ColorMode></scan:ColorModes>
              <scan:DocumentFormats><pwg:DocumentFormat>image/jpeg</pwg:DocumentFormat></scan:DocumentFormats>
              <scan:SupportedResolutions><scan:DiscreteResolutions><scan:DiscreteResolution>
                <scan:XResolution>300</scan:XResolution><scan:YResolution>300</scan:YResolution>
              </scan:DiscreteResolution></scan:DiscreteResolutions></scan:SupportedResolutions>
            </scan:SettingProfile></scan:SettingProfiles>
          </scan:PlatenInputCaps></scan:Platen>
        </scan:ScannerCapabilities>
    """.trimIndent()
}

private data class Reply(val status: Int, val mime: String, val bytes: ByteArray = byteArrayOf(), val location: String? = null)

private class LocalDevices(handle: (String, ByteArray) -> Reply) : AutoCloseable {
    private val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
    val port get() = server.localPort

    private val worker = thread(isDaemon = true) {
        while (!server.isClosed) {
            val socket = try { server.accept() } catch (_: SocketException) { break }
            socket.use {
                val input = BufferedInputStream(it.getInputStream())
                fun line(): String {
                    val value = ByteArrayOutputStream()
                    while (true) {
                        val b = input.read()
                        if (b == -1 || b == 10) return value.toString("US-ASCII").trimEnd('\r')
                        value.write(b)
                    }
                }
                val request = line().substringBeforeLast(" HTTP/")
                var length = 0
                while (true) {
                    val header = line()
                    if (header.isEmpty()) break
                    if (header.startsWith("Content-Length:", true)) length = header.substringAfter(':').trim().toInt()
                }
                val body = ByteArray(length).also { content -> DataInputStream(input).readFully(content) }
                val reply = try { handle(request, body) } catch (_: Exception) { Reply(500, "text/plain") }
                val dest = it.getOutputStream()
                val headers = buildString {
                    append("HTTP/1.1 ${reply.status} Response\r\nConnection: close\r\n")
                    append("Content-Length: ${reply.bytes.size}\r\nContent-Type: ${reply.mime}\r\n")
                    reply.location?.let { location -> append("Location: $location\r\n") }
                    append("\r\n")
                }
                dest.write(headers.toByteArray(Charsets.US_ASCII))
                dest.write(reply.bytes)
                dest.flush()
            }
        }
    }

    override fun close() {
        server.close()
        worker.join(2000)
    }
}
