package com.widgetpreneur.pdfprinter

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import androidx.lifecycle.DEFAULT_ARGS_KEY
import androidx.lifecycle.viewmodel.MutableCreationExtras
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import java.io.File

class MainActivity : ComponentActivity() {
    // What another app put in its intent is not part of the saved state of this window.
    private val model: WorkspaceModel by viewModels(extrasProducer = {
        MutableCreationExtras(defaultViewModelCreationExtras).apply { set(DEFAULT_ARGS_KEY, Bundle.EMPTY) }
    })
    private var pendingExport: File? = null
    private var scanForPrintJob = false
    private var paused = false
    private var lastLaunch = NEVER
    private val exportPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val source = pendingExport
        pendingExport = null
        model.awaitingExportDestination = false
        if (result.resultCode == Activity.RESULT_OK) {
            val destination = result.data?.data
            if (source != null && destination != null) model.saveToFiles(source, destination)
            else model.error = "Couldn’t save this copy. Open the file and try again."
        }
        model.resumeSharedFiles()
    }
    /** The picker starts here, because Android lets nobody choose the start page of the storage or Download. */
    private val documents = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents")
    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { place ->
        model.awaitingExportDestination = false
        if (place != null) model.saveAllFiles(place)
        model.resumeSharedFiles()
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        model.consumeUris(listOfNotNull(it))
    }
    private val filesPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        model.consumeUris(it)
    }
    private val photoPicker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) {
        model.consumeUris(listOfNotNull(it))
    }
    private val photosPicker = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) {
        model.consumeUris(it)
    }
    private val scanLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        model.scannerStarting = false
        val forPrintJob = scanForPrintJob
        scanForPrintJob = false
        if (result.resultCode == Activity.RESULT_OK) {
            val pdf = GmsDocumentScanningResult.fromActivityResultIntent(result.data)?.pdf
            if (pdf == null) model.scannerMessage = "Couldn’t read this scan. Try scanning again or choose photos."
            else model.acceptScan(pdf.uri, forPrintJob)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        pendingExport = savedInstanceState?.getString("export_source")?.let(::File)
        scanForPrintJob = savedInstanceState?.getBoolean("scan_for_print_job") ?: false
        model.awaitingExportDestination = pendingExport != null
        if (model.pendingMode == null) {
            model.pendingMode = savedInstanceState?.getString("picker_mode")
                ?.let { name -> SourceMode.entries.firstOrNull { it.name == name } }
        }
        // Recents starts the activity with the share it was first opened with.
        val fromRecents = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromRecents) receiveSharedFiles(intent)
        setContent {
            PrinterTheme {
                val entry = model.phase == SessionPhase.ONBOARDING || model.phase == SessionPhase.OFFER
                val darkSystemIcons = !entry && !isSystemInDarkTheme()
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = darkSystemIcons
                        isAppearanceLightNavigationBars = darkSystemIcons
                    }
                }
                LaunchedEffect(model.printRequest) {
                    val request = model.printRequest ?: return@LaunchedEffect
                    model.printRequest = null
                    if (!model.hasPremiumAccess) {
                        model.discardPrint(request)
                        return@LaunchedEffect
                    }
                    try {
                        val job = openPrintDialog(request, model.engine)
                        model.trackPrint(request, job)
                    } catch (_: Exception) {
                        model.discardPrint(request)
                        model.error = "Couldn’t open Android’s print sheet."
                    }
                }
                // Play services can answer after the phone was turned. Then this is a new window, and it opens the camera.
                LaunchedEffect(model.scannerToOpen) {
                    val scanner = model.scannerToOpen ?: return@LaunchedEffect
                    model.scannerToOpen = null
                    if (!model.hasPremiumAccess) return@LaunchedEffect
                    try {
                        scanLauncher.launch(IntentSenderRequest.Builder(scanner).build())
                    } catch (_: Exception) {
                        model.scannerMessage = "Couldn’t open the camera scanner. You can choose photos instead."
                    }
                }
                PdfPrinterApp(
                    model = model,
                    browse = ::browse,
                    photos = ::photos,
                    scan = ::startScanner,
                    printSettings = ::printSettings,
                    share = ::share,
                    saveToFiles = ::saveToFiles,
                    saveAll = ::saveAll,
                    openExternal = ::openExternal,
                    purchase = { model.subscriptions.purchase(this, it) },
                    manageSubscription = ::manageSubscription,
                    askToNotify = ::askToNotify.takeIf { !WorkService.allowed(this) && !model.askedToNotify },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receiveSharedFiles(intent)
    }

    override fun onStart() {
        super.onStart()
        model.returnToScreen()
        model.reloadSavedState()
        model.resumePrintPolling()
    }

    override fun onStop() {
        if (!isChangingConfigurations && !isFinishing) model.leaveScreen()
        model.pausePrintPolling()
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing) model.forgetScreens()
        super.onDestroy()
    }

    override fun onPause() {
        paused = true
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        // Results arrive before this. A picker that never answered must not block the next one. A window that was
        // recreated behind an open picker, for example by turning the phone, is still waiting for its answer.
        if (paused) model.pendingMode = null
        lastLaunch = NEVER
        model.resumeSharedFiles()
        model.subscriptions.refreshAccess()
    }

    private fun askToNotify() {
        model.askedToNotify = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun manageSubscription() {
        safelyLaunch("Couldn’t open Google Play subscriptions.") {
            startActivity(Intent(Intent.ACTION_VIEW, googlePlaySubscriptionPage))
        }
    }

    private fun receiveSharedFiles(intent: Intent) {
        val streams = try {
            intent.sharedStreams()
        } catch (_: RuntimeException) {
            model.error = "Couldn’t read the shared files. Share them again from the original app."
            return
        }
        if (streams?.isEmpty() == true && intent.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val value = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
            if (value.isNotBlank()) {
                model.receiveSharedText(value, intent.getStringExtra(Intent.EXTRA_SUBJECT))
                return
            }
        }
        streams?.let(model::receiveSharedFiles)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("picker_mode", model.pendingMode?.name)
        outState.putString("export_source", pendingExport?.absolutePath)
        outState.putBoolean("scan_for_print_job", scanForPrintJob)
        super.onSaveInstanceState(outState)
    }

    private fun browse(mode: SourceMode) {
        if (model.pendingMode != null) return
        model.pendingMode = mode
        safelyLaunch("Couldn’t open Android’s file picker.", onFailure = { model.pendingMode = null }) {
            if (mode.multiple) filesPicker.launch(mode.mimeTypes())
            else filePicker.launch(mode.mimeTypes())
        }
    }

    private fun photos(mode: SourceMode) {
        if (model.pendingMode != null) return
        model.pendingMode = mode
        safelyLaunch("Couldn’t open Android’s photo picker.", onFailure = { model.pendingMode = null }) {
            val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            if (mode.multiple) photosPicker.launch(request) else photoPicker.launch(request)
        }
    }

    private fun startScanner() {
        if (!model.hasPremiumAccess || model.scannerStarting) return
        val printPacket = model.currentPrintPacket
        if (printPacket == null && model.route !is Route.Scan) model.push(Route.Scan)
        scanForPrintJob = printPacket != null
        model.scannerStarting = true
        model.scannerMessage = null
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(false)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
            .build()
        GmsDocumentScanning.getClient(options).getStartScanIntent(this)
            .addOnSuccessListener { sender ->
                model.scannerStarting = false
                val stillHere = if (printPacket == null) model.route is Route.Scan else model.currentPrintPacket === printPacket
                if (stillHere) model.scannerToOpen = sender
            }
            .addOnFailureListener {
                model.scannerStarting = false
                model.scannerMessage = "Camera scanning is unavailable. Google Play services may need to finish setting up the scanner. You can choose photos instead."
            }
    }

    private fun printSettings() = safelyLaunch("Couldn’t open Android’s printer settings.") {
        startActivity(Intent(Settings.ACTION_PRINT_SETTINGS))
    }

    private fun share(files: List<File>) = safelyLaunch("Couldn’t share these files.") { shareFiles(files) }

    private fun openExternal(file: File) = safelyLaunch("No app on this phone opens this kind of file. You can save or share a copy.") {
        val uri = androidx.core.content.FileProvider.getUriForFile(this, packageName + ".files", file)
        val action = Intent(Intent.ACTION_VIEW).setDataAndType(uri, ExportFormat.forFile(file)?.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // This app opens such files too, but it is not what "another app" means.
        val others = packageManager.queryIntentActivities(action, PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.packageName } - packageName
        if (others.isEmpty()) throw ActivityNotFoundException()
        val usual = packageManager.resolveActivity(action, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        startActivity(if (usual in others) action else Intent.createChooser(action, null)
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this, MainActivity::class.java))))
    }

    private fun saveToFiles(file: File) {
        if (pendingExport != null) return
        pendingExport = file
        model.awaitingExportDestination = true
        safelyLaunch("Couldn’t open Android’s save picker.", onFailure = {
            pendingExport = null
            model.awaitingExportDestination = false
        }) {
            exportPicker.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = mimeType(file)
                putExtra(Intent.EXTRA_TITLE, file.name)
            })
        }
    }

    private fun saveAll() {
        if (pendingExport != null) return
        model.awaitingExportDestination = true
        safelyLaunch("Couldn’t open Android’s folder picker.", onFailure = { model.awaitingExportDestination = false }) { folderPicker.launch(documents) }
    }

    /** Opens another app’s page. Until that is on the screen, further taps still land here, and must not open it again. */
    private fun safelyLaunch(message: String, onFailure: () -> Unit = {}, action: () -> Unit) {
        val now = SystemClock.uptimeMillis()
        if (now - lastLaunch < LAUNCH_MILLIS) return onFailure()
        try {
            action()
            lastLaunch = now
        } catch (_: Exception) {
            onFailure()
            model.error = message
        }
    }

    private companion object {
        const val NEVER = Long.MIN_VALUE / 2
        /** Longer than another app’s page takes to come up. */
        const val LAUNCH_MILLIS = 1_000L
    }
}
