package com.widgetpreneur.pdfprinter

import android.app.Application
import android.content.IntentSender
import android.net.Uri
import android.net.nsd.NsdManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.print.PrintJob
import android.print.PrintManager
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class SessionPhase { ONBOARDING, CHECKING_SUBSCRIPTION, OFFER, WORKSPACE, FILES_ONLY }

/** What the app shows. */
internal fun sessionPhase(hasPlan: Boolean, showsSavedFiles: Boolean, introduced: Boolean, checking: Boolean) = when {
    hasPlan -> SessionPhase.WORKSPACE
    showsSavedFiles -> SessionPhase.FILES_ONLY
    // New people meet the app first. Their subscription is checked meanwhile, and whoever has a plan already goes straight on.
    !introduced -> SessionPhase.ONBOARDING
    checking -> SessionPhase.CHECKING_SUBSCRIPTION
    else -> SessionPhase.OFFER
}

enum class Tab(val title: String) { HOME("Home"), FILES("My Files"), TOOLS("Tools") }

enum class SourceMode(val title: String, val prompt: String) {
    OPEN("Open a File", "Choose a PDF, photo, or Office document."),
    PRINT("Print", "Choose a PDF, photo, or Office document to print."),
    PRINT_JOB_FILES("Add to Print Job", "Choose the files or photos you want to add."),
    OFFICE_TO_PDF("Office to PDF", "Choose a Word (.docx), Excel (.xlsx), PowerPoint (.pptx), CSV, or text file."),
    PRINT_PHOTOS("Print Photos", "Choose photos for one or more sheets."),
    IMAGES_TO_PDF("Images to PDF", "Choose the images to combine."),
    PDF_TO_IMAGES("PDF to Images", "Choose a PDF to export as JPEGs."),
    EDIT("Edit PDF", "Choose a PDF to edit."),
    FILL("Fill & Sign", "Choose the PDF form you want to fill or sign."),
    EXPORT_EDITABLE("PDF to Office", "Choose a PDF to convert to an editable document."),
    ADD_IMAGES("Add Images", "Choose more photos for this PDF."),
    MERGE("Merge PDFs", "Choose PDFs to combine."),
    EXTRACT("Extract Pages", "Choose the PDF that contains the pages you want to keep."),
    COMPRESS("Compress PDF", "Choose a PDF to make smaller."),
    SCAN_PHOTOS("Create a Scan from Photos", "Choose photos of the pages.");

    val acceptsImages get() = this in setOf(OPEN, PRINT, PRINT_JOB_FILES, PRINT_PHOTOS, IMAGES_TO_PDF, SCAN_PHOTOS)
    val multiple get() = this == MERGE || this == PRINT_JOB_FILES || imagesOnly
    /** What the app does with the chosen file. */
    val working get() = if (this == PDF_TO_IMAGES) "Exporting pages…" else "Preparing file…"
    /** What a PDF has to allow for this tool. */
    val use get() = when (this) {
        FILL -> PdfUse.FILL
        EDIT -> PdfUse.EDIT
        EXTRACT -> PdfUse.EXTRACT
        COMPRESS -> PdfUse.COMPRESS
        PDF_TO_IMAGES, EXPORT_EDITABLE -> PdfUse.CONVERT
        else -> null
    }
    private val acceptsOffice get() = this in setOf(OPEN, PRINT, PRINT_JOB_FILES, OFFICE_TO_PDF)
    private val imagesOnly get() = this == IMAGES_TO_PDF || this == SCAN_PHOTOS || this == ADD_IMAGES || this == PRINT_PHOTOS
    fun accepts(kind: FileKind): Boolean = when (kind) {
        FileKind.IMAGE -> acceptsImages || imagesOnly
        FileKind.PDF -> !imagesOnly && this != OFFICE_TO_PDF
        FileKind.EDITABLE -> acceptsOffice
    }
    fun mimeTypes(): Array<String> = buildList {
        if (accepts(FileKind.PDF)) add("application/pdf")
        if (accepts(FileKind.IMAGE)) add("image/*")
        if (acceptsOffice) addAll(ExportFormat.entries.map { it.mime } + ANDROID_CSV)
    }.toTypedArray()
}

/** What Android calls a .csv file on the phone's own storage. Other apps use text/csv. */
private const val ANDROID_CSV = "text/comma-separated-values"

data class OpenDocument(val file: File, val kind: FileKind, val pages: Int, val id: String? = null, val security: PdfAccess? = null, val signed: Boolean = false) {
    val title get() = file.nameWithoutExtension
}
data class ImageInput(val file: File, val title: String)

/** A file that was just made, with what people want to know about the one it was made from. */
enum class SavedFile(val detail: String? = null) {
    /** From the camera or a scanner, so it can still turn out to be unwanted. */
    SCAN,
    NEW,
    COPY("The original is unchanged."),
    MERGED("The original files are unchanged."),
    PROTECTED("The original is still without a password."),
    NEW_PASSWORD("The original still has its old password."),
}

/** For example page 12 of 240. */
data class Progress(val unit: String, val done: Int, val all: Int) {
    val words get() = "$unit $done of $all"
}

sealed interface Route {
    data class Sources(val mode: SourceMode, val destinationFolder: String? = null) : Route
    data class SavedSource(val mode: SourceMode) : Route
    data class ImageOrder(val draft: ImagePdfDraft) : Route
    data class Merge(val draft: PdfMergeDraft) : Route
    data class Extract(val document: OpenDocument) : Route
    data class Compress(val document: OpenDocument, val choice: CompressionChoice = CompressionChoice()) : Route
    data class Detail(
        val document: OpenDocument,
        val reduction: PdfSizeReduction? = null,
        val officeNotes: List<String> = emptyList(),
        val reader: PdfReaderState = PdfReaderState(),
        /** Set while the screen says that this file was just saved. */
        val saved: SavedFile? = null,
    ) : Route
    data class Edit(val document: OpenDocument, val session: EditorState) : Route
    data class UnlockPdf(val item: LibraryFile, val mode: SourceMode = SourceMode.OPEN, val owner: Boolean = false) : Route {
        val forPrint get() = mode == SourceMode.PRINT
        /** Only here, in memory. A password is never stored, also not for the moment in which the phone is turned. */
        var password by mutableStateOf("")
        var passwordError by mutableStateOf<String?>(null)
        internal var sealed: SealedScreens? = null
    }
    data class ProtectPdf(val document: OpenDocument) : Route {
        /** Only here, in memory, like the one that opens a PDF. */
        var password by mutableStateOf("")
        var confirmation by mutableStateOf("")
    }
    data class RedactPdf(val document: OpenDocument, val session: RedactionSession = RedactionSession()) : Route
    data class ContentEdit(val document: OpenDocument, val session: PdfContentSession) : Route
    data class Fill(val document: OpenDocument, val session: FillSession) : Route
    data class Markup(val document: OpenDocument, val session: MarkupSession) : Route
    data class Find(val document: OpenDocument, val session: PdfFindSession = PdfFindSession()) : Route
    data class EditableFormats(val document: OpenDocument) : Route
    data class EditableResult(
        val item: LibraryFile,
        val recognizedPages: Int? = null,
        val sourceMode: SourceMode = SourceMode.OPEN,
        val saved: SavedFile? = null,
        /** It was just made from a PDF. Nobody wants to turn it back into one. */
        val made: Boolean = false,
    ) : Route
    data class Exported(val files: List<LibraryFile>) : Route
    data object Scan : Route
    data object Printer : Route
    data object NetworkDevices : Route
    data class NetworkDevice internal constructor(val device: SavedNetworkDevice, internal val reading: DeviceReading) : Route
    data object PrintHistory : Route
    data class PreparePrint(val setup: PrintSetup) : Route
    data class CreateTextPdf(val draft: TextPdfDraft) : Route
    data class WebPrint(val session: WebPrintSession = WebPrintSession()) : Route
    data object ConversionHistory : Route
}

internal fun Route.availableInMyFiles(): Boolean = when (this) {
    is Route.Detail -> document.id != null || saved == SavedFile.SCAN
    is Route.UnlockPdf -> mode == SourceMode.OPEN && !owner
    is Route.Find -> document.id != null
    is Route.EditableResult -> sourceMode == SourceMode.OPEN
    else -> false
}

/** Work that exists nowhere else yet. Leaving one of these screens needs a confirmation. */
internal val Route.unsaved: Boolean get() = when (this) {
    is Route.Edit -> session.dirty
    is Route.Fill -> session.dirty
    is Route.Markup -> session.dirty
    is Route.ContentEdit -> session.dirty
    is Route.RedactPdf -> session.count > 0
    is Route.PreparePrint -> setup.packet?.changed == true
    is Route.Detail -> document.id == null
    is Route.CreateTextPdf -> draft.changed
    is Route.ImageOrder -> draft.changed
    is Route.Merge -> draft.changed
    is Route.UnlockPdf -> sealed?.unsaved == true
    else -> false
}

private fun Route.uses(file: File) = pdf == file || when (this) {
    is Route.ImageOrder -> draft.images.any { it.file == file }
    is Route.Merge -> file in draft.files
    is Route.PreparePrint -> file in setup.sources
    else -> false
}

class PdfMergeDraft(val shareId: String? = null, val initial: List<File> = emptyList(), current: List<File> = initial) {
    var files by mutableStateOf(current)
        private set
    val staged = mutableListOf<File>()
    val changed get() = files != initial

    fun add(inputs: List<File>, folder: File? = null) {
        // The same file may come twice, for example a form in two copies.
        files = files + inputs
        if (folder != null) staged.add(folder)
    }

    fun move(index: Int, offset: Int) {
        val target = index + offset
        if (index !in files.indices || target !in files.indices) return
        files = files.toMutableList().apply { add(target, removeAt(index)) }
    }

    fun remove(index: Int) {
        if (index in files.indices) files = files.toMutableList().apply { removeAt(index) }
    }
}

internal class RemovedPage(val index: Int, val page: EditablePage)

class EditorState(source: EditSource) {
    val initial = source.pages
    val canAnnotate = source.canAnnotate
    val canOrganize = source.canOrganize
    var pages by mutableStateOf(source.pages)
    var selectedSource by mutableStateOf(source.pages.first().source)
    internal var removed by mutableStateOf<List<RemovedPage>>(emptyList())
    /** Text that is being typed, and text that still needs its place on the page. */
    internal var dialog by mutableStateOf<Draft<PdfNote?>?>(null)
    internal var placement by mutableStateOf<Placement?>(null)
    /** Waits for an answer: the text that was tapped can only be changed in a copy that has the other changes. */
    internal var savingFirst by mutableStateOf<TextToChange?>(null)
    /** The look of the text in the dialog, and of the next text box. */
    internal var style by mutableStateOf(TextBoxStyle())
    val currentIndex get() = pages.indexOfFirst { it.source == selectedSource }.coerceAtLeast(0)
    val current get() = pages[currentIndex]
    val dirty get() = pages != initial

    fun select(index: Int) { pages.getOrNull(index)?.let { selectedSource = it.source } }

    fun update(page: EditablePage) { pages = pages.map { if (it.source == page.source) page else it } }

    fun move(index: Int, offset: Int) {
        val target = index + offset
        if (!canOrganize || index !in pages.indices || target !in pages.indices) return
        pages = pages.toMutableList().apply { add(target, removeAt(index)) }
    }

    fun delete(index: Int) {
        if (!canOrganize || pages.size <= 1 || index !in pages.indices) return
        val removing = pages[index]
        removed = removed + RemovedPage(index, removing)
        pages = pages.toMutableList().apply { removeAt(index) }
        if (removing.source == selectedSource) select(index.coerceAtMost(pages.lastIndex))
    }

    /** Brings back the page that was removed last, in its old place. */
    fun undoDelete() {
        val last = removed.lastOrNull() ?: return
        removed = removed.dropLast(1)
        pages = pages.toMutableList().apply { add(last.index.coerceAtMost(size), last.page) }
    }

    fun putNote(note: PdfNote) {
        val page = current
        val notes = page.notes.toMutableList()
        val index = notes.indexOfFirst { it.id == note.id }
        if (index < 0) notes.add(note) else notes[index] = note
        update(page.copy(notes = notes))
    }
}

class WorkspaceModel(application: Application, state: SavedStateHandle) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, SavedStateHandle())

    private val prefs = application.getSharedPreferences("workspace", 0)
    private val readingPositions = linkedMapOf<String, Int>().apply { putAll(storedPositions()) }
    private fun storedPositions(): Map<String, Int> {
        val saved = runCatching { JSONObject(prefs.getString("pdf_reading_positions", "{}") ?: "{}") }.getOrNull()
        return saved?.keys()?.asSequence().orEmpty().associateWith { id -> saved?.optInt(id) ?: 0 }
    }
    private fun storedIds(key: String) = prefs.getString(key, "").orEmpty().split(',').filter(String::isNotEmpty)
    internal val subscriptions = Subscriptions(application, viewModelScope)
    internal val previewBilling = BuildConfig.DEBUG && !subscriptions.configured
    private val accessPrefs = application.getSharedPreferences("access", 0)
    private var previewUnlocked by mutableStateOf(previewBilling && accessPrefs.getBoolean("preview_unlocked", false))
    private var onboardingFinished by mutableStateOf(prefs.getBoolean("onboarding_finished", false))
    /** New pages get the paper that was used last and, before the first time, the one that is usual where people live. */
    val paper: PdfPaper get() = prefs.getString("paper", null)?.let { name -> PdfPaper.entries.firstOrNull { it.name == name } } ?: PdfPaper.usual()
    private fun usePaper(used: PdfPaper) { if (used != paper) prefs.edit().putString("paper", used.name).apply() }
    private var showingSavedFiles by mutableStateOf(false)
    private val library = DocumentLibrary(application)
    private val printStore = PrintHistoryStore(application)
    private val connections = PrinterConnections(application)
    var networkDevices by mutableStateOf(connections.load())
        private set
    private val printer = application.getSystemService(PrintManager::class.java)
    val engine = PdfEngine(application)
    private val screens = ScreenStore(application, engine)
    /** Android hands this name back when it reopens a window whose memory it had taken. */
    private val window = state.get<String>("window") ?: java.util.UUID.randomUUID().toString().also { state["window"] = it }
    private val searchCache = LruCache<String, PdfTextIndex>(3)
    private val inbox = IncomingShares(application, library, engine)
    private val queuedShares = mutableStateListOf<SharedBatch>()
    /** The tool for a text or a web page that another app shared. */
    private var sharedTool by mutableStateOf<Route?>(null)
    /** Open screens with unfinished work that made room for My Files after the plan ended. They come back together with the plan. */
    private var setAside by mutableStateOf<List<Route>>(emptyList())
    private val unfinished: Route? get() = (setAside + routes).lastOrNull { it.unsaved }
    val workWaits get() = !hasPremiumAccess && unfinished != null
    /** Names what has to wait for a plan: unfinished work, and what was opened or shared with the app. Without this it looks lost. */
    val waitingNotice: String? get() = listOfNotNull(unfinished?.let {
        "Your unfinished work" + it.pdf?.let { file -> " on “${file.nameWithoutExtension}”" }.orEmpty() +
            " is kept. It opens again as soon as you start or restore your plan."
    }, shareNotice).joinToString("\n\n").ifEmpty { null }
    private val shareNotice: String? get() {
        val names = queuedShares.flatMap { it.files }.map { it.name }
        val waiting = when {
            names.isEmpty() -> when (sharedTool) {
                null -> return null
                is Route.WebPrint -> "Your shared web page is"
                else -> "Your shared text is"
            }
            names.size == 1 -> names.single() + " is"
            else -> names.first() + (if (names.size == 2) " and 1 more file are" else " and ${names.size - 1} more files are")
        }
        return "$waiting ready to open as soon as you start or restore your plan."
    }
    private val knownShareIds = mutableSetOf<String>()
    private val intakeJobs = mutableStateListOf<Job>()
    private class WaitingResult(val needsAccess: Boolean, val deliver: () -> Unit)
    private val waitingResults = mutableListOf<WaitingResult>()
    private var inboxRestored = false
    private var job: Job? = null
    private var workMessage by mutableStateOf<String?>(null)
    /** How far the open work has come, if it can be counted. */
    var progress by mutableStateOf<Progress?>(null)
        private set

    private var reviewerUnlocked by mutableStateOf(false)
    val hasPremiumAccess get() = subscriptions.entitled || previewUnlocked || reviewerUnlocked

    suspend fun verifyReviewer(code: String): String? {
        val status = try {
            withContext(Dispatchers.IO) {
                val connection = java.net.URL("https://getpdfprinter.com/api/reviewer-access")
                    .openConnection() as javax.net.ssl.HttpsURLConnection
                try {
                    connection.requestMethod = "POST"
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = 8000
                    connection.readTimeout = 8000
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.outputStream.use { it.write(JSONObject().put("code", code).toString().toByteArray()) }
                    connection.responseCode
                } finally {
                    connection.disconnect()
                }
            }
        } catch (_: java.io.IOException) {
            return "Couldn’t reach the review service. Check your connection and try again."
        }
        if (status == 403) return "That review code was not recognized."
        if (status != 204) return "Review access is temporarily unavailable."
        reviewerUnlocked = true
        return null
    }

    val phase get() = sessionPhase(hasPremiumAccess, showingSavedFiles, onboardingFinished, subscriptions.checkingAccess)

    var tab by mutableStateOf(Tab.HOME)
    val routes = mutableStateListOf<Route>()
    val route get() = routes.lastOrNull()
    var libraryState by mutableStateOf(LibrarySnapshot())
        private set
    val items get() = libraryState.files
    var currentFolder by mutableStateOf<String?>(null)
    var opened by mutableStateOf(storedIds("recents"))
        private set
    private var conversionIds by mutableStateOf(storedIds("conversions"))
    /** The results of earlier conversions, the newest first. Pages that became pictures are one result. */
    val conversions: List<List<LibraryFile>>
        get() {
            val files = items.associateBy { it.id }
            val folders = libraryState.folders.mapTo(hashSetOf()) { it.id }
            return conversionIds.mapNotNull { id -> files[id]?.let(::listOf) ?: if (id in folders) filesIn(id).ifEmpty { null } else null }
        }

    /** Pictures of the pages of one file, in the order of those pages. */
    private fun filesIn(folder: String) = items.filter { it.kind == FileKind.IMAGE && libraryState.placement(it.id).folderId == folder }.sortedBy { it.file.name }
    fun folderOf(files: List<LibraryFile>) = files.firstOrNull()?.let { libraryState.placement(it.id).folderId }?.let { id -> libraryState.folders.firstOrNull { it.id == id } }
    val recent: List<LibraryFile>
        get() {
            val indexed = items.associateBy { it.id }
            return (opened.mapNotNull(indexed::get) + items.filter { it.id !in opened }).take(5)
        }
    var error by mutableStateOf<String?>(null)
    var saveConfirmation by mutableStateOf(0L)
    var saveConfirmationMessage = ""
        private set
    val busy: String?
        get() = workMessage ?: "Preparing shared files…".takeIf {
            phase == SessionPhase.WORKSPACE && intakeJobs.isNotEmpty()
        }
    var scannerStarting by mutableStateOf(false)
    /** The camera page of Play services, until the window that is on screen opens it. */
    var scannerToOpen by mutableStateOf<IntentSender?>(null)
    var scannerMessage by mutableStateOf<String?>(null)
    var pendingMode: SourceMode? = null
    var awaitingExportDestination = false
    var printRequest by mutableStateOf<PrintRequest?>(null)
    var printHistory by mutableStateOf(printStore.load())
        private set
    private var printPoll: Job? = null
    /** When the app was left, or null while it is on screen. */
    private var leftAt: Long? = null

    init {
        restoreScreens()
        // Runs when the window leaves the screen, which is the last moment before Android may remove the app from memory.
        state.setSavedStateProvider("screens") {
            saveScreens()
            Bundle.EMPTY
        }
        viewModelScope.launch {
            snapshotFlow { phase to subscriptions.checkingAccess }.collect { (phase, _) ->
                if (phase == SessionPhase.WORKSPACE) takeUpWork()
                deliverResults()
                if (phase == SessionPhase.WORKSPACE) deliverNextShare()
            }
        }
        viewModelScope.launch {
            var hadAccess = hasPremiumAccess
            snapshotFlow { hasPremiumAccess }.collect { hasAccess ->
                // Unsaved work stays where it is, behind the offer, until access returns or the person leaves it.
                if (hadAccess && !hasAccess) {
                    if (routes.none { it.unsaved }) openSavedFiles() else showingSavedFiles = false
                }
                hadAccess = hasAccess
            }
        }
        val storedPrintIds = printHistory.map { it.id }.toSet()
        viewModelScope.launch {
            val reserved = withContext(Dispatchers.IO) {
                printStore.cleanOrphans(storedPrintIds)
                val reserved = screens.reservedFiles()
                library.clearOldTransfers(reserved)
                try { library.deleteExpired(trashCountsFrom()) } catch (failure: FileProblem) { reportFailure("Emptying Recently Deleted", failure) }
                reserved
            }
            readLibrary()?.let {
                libraryState = it
                dropPrintsWithoutFile()
            }
            withContext(Dispatchers.IO) { inbox.ready(reserved) }.forEach(::queueShare)
            inboxRestored = true
            deliverNextShare()
        }
    }

    /** What is in My Files. Null when it can’t be read: the app says so and goes on with what it knew before. */
    private suspend fun readLibrary(): LibrarySnapshot? = try {
        val (current, reset) = withContext(Dispatchers.IO) { library.snapshot() to library.takeReset() }
        if (reset) error = "The list behind My Files was damaged. All your files are still here. " +
            "Folders, favorites and deletions were reset, so deleted files are back in My Files."
        current
    } catch (failure: FileProblem) {
        reportFailure("Reading My Files", failure)
        error = explain(failure)
        null
    }

    private fun restoreScreens() {
        val saved = screens.load(window) ?: return
        tab = saved.tab
        currentFolder = saved.folder
        showingSavedFiles = saved.filesOnly
        error = saved.message
        routes.addAll(saved.routes)
        setAside = saved.setAside
        (saved.routes + saved.setAside).mapNotNull { (it as? Route.ImageOrder)?.draft?.shareId ?: (it as? Route.Merge)?.draft?.shareId }.forEach {
            knownShareIds.add(it)
            inbox.claim(it)
        }
    }

    private fun saveScreens() {
        try {
            // Read only if Android removes the app before the work is finished.
            val unfinished = workMessage?.let { "The app was closed before this was finished: ${it.removeSuffix("…")}. Please start it again." }
            screens.save(window, SavedScreens(tab, currentFolder, showingSavedFiles, routes.toList(), setAside, unfinished ?: error))
        } catch (failure: java.io.IOException) {
            // Without free storage the screens only last as long as the app stays in memory.
            android.util.Log.w("PDFPrinter", "Couldn’t store the open screens", failure)
        }
    }

    /** Another window of the app may have saved files or printed since this one was last on screen. */
    fun reloadSavedState() {
        if (job != null) return
        opened = storedIds("recents")
        conversionIds = storedIds("conversions")
        readingPositions.clear()
        readingPositions.putAll(storedPositions())
        printHistory = printStore.load()
        networkDevices = connections.load()
        viewModelScope.launch {
            val current = readLibrary()
            if (job == null && current != null) libraryState = current
        }
    }

    fun finishOnboarding() {
        prefs.edit().putBoolean("onboarding_finished", true).apply()
        onboardingFinished = true
    }

    fun unlockPreview() {
        if (previewBilling) {
            accessPrefs.edit().putBoolean("preview_unlocked", true).apply()
            previewUnlocked = true
        }
    }

    fun openSavedFiles() {
        clearScreens()
        showingSavedFiles = true
        tab = Tab.FILES
    }

    fun closeSavedFiles() {
        clearScreens()
        showingSavedFiles = false
    }

    /** Closes the open screens. Unfinished work on them is only set aside. */
    private fun clearScreens() {
        if (routes.any { it.unsaved }) {
            setAside = setAside + routes
            routes.clear()
        }
        while (routes.isNotEmpty()) pop()
    }

    /** Work on a file that was deleted for good has nothing left to go on with, and neither have the screens above it. */
    private fun dropWorkWithoutFile() { setAside = setAside.takeWhile { it.pdf?.isFile != false } }

    val workIsSetAside get() = setAside.isNotEmpty()
    fun discardWork() {
        val dropped = setAside
        setAside = emptyList()
        dropped.forEach(::release)
    }

    private fun takeUpWork() {
        dropWorkWithoutFile()
        // Whatever is being read right now stays in front.
        routes.addAll(0, setAside)
        setAside = emptyList()
    }

    /** Work that was set aside finds its file by its place, which a new name would change. */
    private fun mayRename(file: File): Boolean {
        if (setAside.none { it.uses(file) }) return true
        error = "“${file.nameWithoutExtension}” is part of your unfinished work. Finish or discard that work first, then rename the file."
        return false
    }

    fun push(route: Route) {
        if (hasPremiumAccess || (phase == SessionPhase.FILES_ONLY && route.availableInMyFiles())) {
            if (route is Route.PreparePrint) scannerMessage = null
            routes.add(route)
        }
    }

    private fun detail(document: OpenDocument, reduction: PdfSizeReduction? = null, officeNotes: List<String> = emptyList()): Route.Detail {
        val page = (readingPositions[document.id] ?: 0).coerceIn(0, (document.pages - 1).coerceAtLeast(0))
        return Route.Detail(document, reduction, officeNotes, PdfReaderState(page))
    }

    internal fun rememberPdfPage(document: OpenDocument, page: Int) {
        val id = document.id ?: return
        if (document.kind != FileKind.PDF || page !in 0 until document.pages || (readingPositions[id] ?: 0) == page) return
        readingPositions.remove(id)
        if (page > 0) readingPositions[id] = page
        if (readingPositions.size > 75) readingPositions.remove(readingPositions.keys.first())
        prefs.edit().putString("pdf_reading_positions", JSONObject(readingPositions).toString()).apply()
    }

    internal fun openFindResult(match: PdfSearchMatch) {
        val find = route as? Route.Find ?: return
        val detail = routes.getOrNull(routes.lastIndex - 1) as? Route.Detail ?: return
        if (find.document.file == detail.document.file && match.page in 0 until detail.document.pages) {
            detail.reader.requestedPage = match.page
            detail.reader.found = match
            detail.reader.search = find.session
            pop()
        }
    }

    fun pop() {
        if (routes.isEmpty()) return
        release(routes.removeAt(routes.lastIndex))
        deliverNextShare()
    }

    /** Lets go of what only this closed screen needed. */
    private fun release(removed: Route) {
        // Another app may still be reading a scan that was shared, so that one is left to the daily cleanup.
        val staged = if (removed is Route.Detail) emptyList() else removed.workingFiles()
        removed.pdf?.takeIf { file -> (routes + setAside).none { it.pdf == file } }?.let(engine::forgetPassword)
        if (staged.isNotEmpty()) viewModelScope.launch(Dispatchers.IO) { staged.forEach { it.deleteRecursively() } }
    }

    fun cancel() { (job ?: intakeJobs.firstOrNull())?.cancel() }

    fun dismissError() {
        error = null
        deliverNextShare()
    }

    fun receiveSharedFiles(uris: List<Uri>) {
        val intake = viewModelScope.launch(start = CoroutineStart.LAZY) {
            var staged: SharedBatch? = null
            try {
                val batch = withContext(Dispatchers.IO) { inbox.stage(uris).also { staged = it } }
                queueShare(batch)
            } catch (_: CancellationException) {
                withContext(NonCancellable + Dispatchers.IO) { staged?.directory?.deleteRecursively() }
                queuedShares.removeAll { it.id == staged?.id }
            } catch (failure: FileProblem) {
                error = failure.message
            } catch (failure: Exception) {
                reportFailure("Opening shared files", failure)
                error = failure.asProblem("Couldn’t read the shared files. Share them again from the original app.").message
            } finally {
                coroutineContext[Job]?.let(intakeJobs::remove)
                deliverNextShare()
            }
        }
        intakeJobs.add(intake)
        intake.start()
    }

    private fun queueShare(batch: SharedBatch) {
        if (knownShareIds.add(batch.id)) queuedShares.add(batch)
    }

    fun resumeSharedFiles() = deliverNextShare()

    fun receiveSharedText(text: String, subject: String?) {
        if (text.isBlank()) return
        val address = sharedWebAddress(text)
        sharedTool = if (address != null) Route.WebPrint(WebPrintSession(address, page = address))
            else Route.CreateTextPdf(TextPdfDraft(text.take(100_000), subject?.take(155)?.takeIf(String::isNotBlank) ?: "Shared text", paper = paper))
        deliverNextShare()
    }

    /** Opens what was shared in front of the open screen, which stays as it is behind it. It only waits for something that is about to end. */
    private fun deliverNextShare() {
        if (!inboxRestored || phase != SessionPhase.WORKSPACE || job != null || pendingMode != null || awaitingExportDestination ||
            intakeJobs.isNotEmpty() || error != null) return

        sharedTool?.let { tool ->
            sharedTool = null
            push(tool)
            return
        }
        if (queuedShares.isEmpty()) return
        val batch = queuedShares.removeAt(0)
        perform("Opening shared files…", {
            var keep = false
            try {
                val existing = library.filesInBatch(batch.id).firstOrNull()
                if (existing != null) return@perform prepare(existing.file, existing.kind, SourceMode.OPEN, existing)
                val first = batch.files.first()
                val kind = fileKind(first) ?: throw FileProblem("Share a PDF, photo, or Office document.")
                if (batch.files.size == 1) {
                    val saved = library.add(batch.files, batch.id).single()
                    return@perform prepare(saved.file, kind, SourceMode.OPEN, saved)
                }
                keep = true
                if (kind == FileKind.PDF) Outcome.SharedMerge(batch)
                else Outcome.Ordered(batch.files.map { ImageInput(it, it.name) }, SourceMode.IMAGES_TO_PDF, batch.directory, batch.id)
            } finally {
                if (!keep) batch.directory.deleteRecursively()
            }
        }, ::complete)
    }

    fun consumeUris(uris: List<Uri>) {
        val mode = pendingMode ?: return
        pendingMode = null
        if (uris.isEmpty()) {
            deliverNextShare()
            return
        }
        whenReady {
            if (mode == SourceMode.PRINT_JOB_FILES) appendToPrintPacket(openPrintPacket()) { library.importUris(uris, it) }
            else {
                val folder = (route as? Route.Sources)?.destinationFolder
                perform("Preparing files…", { prepareImported(uris, mode, folder) }, ::complete)
            }
        }
    }

    /**
     * Android can remove the app from memory while a picker or the scanner is open. Its result then reaches a new
     * model: the subscription may still be loading, and the screen that asked for the files has to be opened again.
     * A result can also arrive while other work is running. It waits for that work, because it only arrives once.
     */
    private fun whenReady(action: () -> Unit) {
        waitingResults.add(WaitingResult(needsAccess = true) { if (hasPremiumAccess) action() })
        deliverResults()
    }

    private fun deliverResults() {
        while (job == null) {
            val next = waitingResults.firstOrNull { !it.needsAccess || !subscriptions.checkingAccess } ?: return
            waitingResults.remove(next)
            next.deliver()
        }
    }

    private fun openPrintPacket(): PrintPacket {
        if (currentPrintPacket == null) startPrintJob()
        return checkNotNull(currentPrintPacket)
    }

    /** The pages are saved before anything else, whatever happened to the subscription while the camera was open. */
    fun acceptScan(uri: Uri, forPrintJob: Boolean = currentPrintPacket != null) {
        waitingResults.add(WaitingResult(needsAccess = false) {
            perform("Saving scan…", {
                keepScan { folder ->
                    val pdf = library.importUris(listOf(uri), folder).first()
                    File(folder, datedName("Scan") + ".pdf").also {
                        if (!pdf.renameTo(it)) throw FileProblem("Couldn’t prepare this scan.")
                    }
                }
            }) { scan ->
                waitingResults.add(0, WaitingResult(needsAccess = true) {
                    if (forPrintJob && hasPremiumAccess) {
                        rememberOpened(scan.id)
                        appendToPrintPacket(openPrintPacket()) { folder -> listOf(scan.file.copyTo(File(folder, scan.file.name))) }
                    } else {
                        if (hasPremiumAccess && route !is Route.Scan) push(Route.Scan)
                        openScan(scan)
                    }
                })
            }
        })
        deliverResults()
    }

    /** Puts a finished scan in My Files. Without room for it there, the scan stays open so that it can be saved later. */
    private suspend fun keepScan(scan: suspend (File) -> File): OpenDocument {
        val folder = library.draftFolder()
        var keep = false
        try {
            val pdf = scan(folder)
            val pages = engine.check(pdf, FileKind.PDF)
            return try {
                val saved = library.add(listOf(pdf)).single()
                OpenDocument(saved.file, FileKind.PDF, pages, saved.id)
            } catch (_: java.io.IOException) {
                keep = true
                OpenDocument(pdf, FileKind.PDF, pages)
            }
        } finally { if (!keep) folder.deleteRecursively() }
    }

    private fun openScan(scan: OpenDocument) {
        rememberOpened(scan.id)
        if (scan.id == null) error = "Couldn’t save this scan to My Files. Free some storage on your phone, then select Save PDF."
        if (!hasPremiumAccess && !showingSavedFiles) openSavedFiles()
        routes.add(detail(scan).copy(saved = SavedFile.SCAN))
    }

    fun deleteScan(scan: Route.Detail) {
        val id = scan.document.id ?: return
        perform("Deleting scan…", { library.trash(setOf(id)) }) { if (route === scan) pop() }
    }

    fun useSaved(files: List<LibraryFile>, mode: SourceMode) {
        if (files.isEmpty()) return
        if (!hasPremiumAccess && mode != SourceMode.OPEN) return
        if (route is Route.SavedSource) {
            // Finish applying the picker result before any waiting share is delivered.
            routes.removeAt(routes.lastIndex)
        }
        if (mode == SourceMode.MERGE) {
            (route as? Route.Merge)?.draft?.add(files.map { it.file })
            return
        }
        if (mode == SourceMode.ADD_IMAGES) {
            (route as? Route.ImageOrder)?.draft?.add(files.map { ImageInput(it.file, it.file.name) })
            return
        }
        if (mode == SourceMode.PRINT_JOB_FILES) {
            val packet = currentPrintPacket ?: return
            appendToPrintPacket(packet) { folder ->
                files.mapIndexed { index, item -> item.file.copyTo(File(File(folder, index.toString()), item.file.name)) }
            }
            return
        }
        if (mode == SourceMode.PRINT_PHOTOS) {
            push(Route.PreparePrint(PrintSetup(files.map { it.file }, files.size, "Print photos", paper = paper)))
            return
        }
        if (mode.multiple) {
            push(Route.ImageOrder(ImagePdfDraft(files.map { ImageInput(it.file, it.file.name) }, mode, null, null, paper = paper)))
            return
        }
        val item = files.first()
        perform(mode.working, { prepare(item.file, item.kind, mode, item) }, ::complete)
    }

    fun convertImages(draft: ImagePdfDraft) {
        val images = draft.images
        usePaper(draft.options.paper)
        if (draft.mode == SourceMode.SCAN_PHOTOS) {
            val scanName = draft.outputName
            val scanOptions = draft.options
            perform("Creating PDF…", { keepScan { folder -> engine.imagesToPdf(images.map { it.file }, File(folder, "$scanName.pdf"), scanOptions) } }) {
                pop()
                openScan(it)
            }
            return
        }
        val shareId = draft.shareId
        val name = draft.outputName
        val options = draft.options
        perform("Creating PDF…", {
            val scratch = library.scratch()
            val result = File(scratch, name + ".pdf")
            try {
                engine.imagesToPdf(images.map { it.file }, result, options)
                val count = engine.check(result, FileKind.PDF)
                val stored = if (shareId == null) library.add(listOf(result)).single()
                else library.add(listOf(result), shareId).single()
                OpenDocument(stored.file, FileKind.PDF, count, stored.id)
            } finally { scratch.deleteRecursively() }
        }) { document ->
            pop()
            rememberConversion(listOfNotNull(document.id))
            openSaved(document, SavedFile.NEW)
        }
    }

    fun saveScan(document: OpenDocument) {
        perform("Saving PDF…", {
            val saved = library.add(listOf(document.file)).first()
            document.copy(file = saved.file, id = saved.id)
        }) { saved ->
            val current = route as? Route.Detail
            if (current?.document == document) {
                routes[routes.lastIndex] = current.copy(document = saved, saved = current.saved ?: SavedFile.NEW)
                rememberPdfPage(saved, current.reader.page)
            }
            rememberOpened(saved.id)
        }
    }

    fun open(item: LibraryFile) {
        if (item.kind == FileKind.EDITABLE) {
            rememberOpened(item.id)
            push(Route.EditableResult(item))
        } else useSaved(listOf(item), SourceMode.OPEN)
    }

    /** The file in My Files that has another text than this [draft] and would be replaced by it. */
    fun replacedBy(draft: TextPdfDraft): LibraryFile? =
        draft.made?.takeIf { made -> draft.changed && draft.madeAs == draft.fileName && items.any { it.id == made.id && it.file == made.file } }

    /** With another text than before, the file from before is only replaced if people said so in [replace]. */
    fun createTextPdf(draft: TextPdfDraft, replace: Boolean = false) {
        val earlier = draft.made?.takeIf { draft.madeAs == draft.fileName && (replace || !draft.changed) }
        val title = draft.fileName
        val text = draft.text
        val paper = draft.paper
        val labels = draft.labels
        if (title.isBlank()) return
        if (!labels) usePaper(paper)
        perform(if (labels) "Preparing labels…" else "Creating PDF…", {
            val scratch = library.scratch()
            try {
                val output = File(scratch, title + ".pdf")
                val pageCount = engine.createTextPdf(output, text, paper, labels)
                // Somebody who prints a text again wants one file, not one for every try.
                val saved = earlier?.let { library.update(it, output) } ?: library.add(listOf(output)).single()
                saved to OpenDocument(saved.file, saved.kind, pageCount, saved.id)
            } finally { scratch.deleteRecursively() }
        }) { (saved, document) ->
            draft.markSaved(saved, title)
            if (draft.print || labels) {
                rememberOpened(document.id)
                push(Route.PreparePrint(PrintSetup(listOf(document.file), document.pages, document.title)))
                confirmSaved("Saved to My Files as “${document.file.name}”")
            } else openSaved(document, SavedFile.NEW)
        }
    }

    fun officeToPdf(item: LibraryFile, title: String, fit: SheetFit = SheetFit.READABLE, paper: PdfPaper = this.paper) {
        usePaper(paper)
        perform("Converting to PDF…", {
            val scratch = library.scratch()
            try {
                val name = cleanName(title, 155).ifEmpty { throw FileProblem("Enter a PDF file name.") }
                val output = File(scratch, name + ".pdf")
                val conversion = engine.officeToPdf(item.file, output, paper, fit)
                val saved = library.add(listOf(output)).single()
                Outcome.OfficePdf(OpenDocument(saved.file, saved.kind, conversion.pages, saved.id), conversion.notes)
            } finally { scratch.deleteRecursively() }
        }, ::complete)
    }

    fun unlockAsOwner(document: OpenDocument) {
        val item = documentsFile(document) ?: return
        push(Route.UnlockPdf(item, owner = true))
    }

    fun unlockPdf(prompt: Route.UnlockPdf, password: String) {
        prompt.passwordError = null
        perform("Unlocking PDF…", {
            val access = try { engine.pdfAccess(prompt.item.file, password) } catch (_: PdfPasswordRequired) { null }
            // The tool that asked for the password goes on with the open file.
            val next = if (access == null || prompt.owner || prompt.sealed != null || prompt.forPrint || prompt.mode == SourceMode.OPEN) null else {
                engine.rememberPassword(prompt.item.file, password)
                prepare(prompt.item.file, prompt.item.kind, prompt.mode, prompt.item)
            }
            access to next
        }) { (access, next) ->
            if (route !== prompt) return@perform
            if (access == null || (prompt.owner && !access.owner)) {
                prompt.passwordError = if (prompt.owner) "Enter the PDF’s owner password." else "That password didn’t match. Try again."
                return@perform
            }
            val item = prompt.item
            if (prompt.forPrint && !access.canPrint) {
                prompt.passwordError = "This password doesn’t allow full-quality printing. Use the owner password."
                return@perform
            }
            engine.rememberPassword(item.file, password)
            routes.removeAt(routes.lastIndex)
            rememberOpened(item.id)
            val before = prompt.sealed?.let { screens.open(it, access) }.orEmpty()
            if (before.isNotEmpty()) {
                routes.addAll(before)
            } else if (prompt.forPrint) {
                push(Route.PreparePrint(PrintSetup(listOf(item.file), access.pages, item.title, protectedInput = true)))
            } else if (next != null) {
                complete(next)
            } else {
                val document = OpenDocument(item.file, FileKind.PDF, access.pages, item.id, access)
                val current = route as? Route.Detail
                if (prompt.owner && current?.document?.file == item.file) {
                    routes[routes.lastIndex] = current.copy(document = document)
                } else push(detail(document))
            }
        }
    }

    private fun documentsFile(document: OpenDocument): LibraryFile? = document.id?.let { id ->
        items.firstOrNull { it.id == id }
    }

    fun protectPdf(document: OpenDocument, password: String) {
        perform("Protecting PDF…", {
            val folder = library.scratch()
            try {
                val target = File(folder, "Protected.pdf")
                engine.saveProtectedCopy(document.file, target, password)
                openWith(library.addCopy(target, document.id, document.title, FileChange.PROTECTED), password)
            } finally { folder.deleteRecursively() }
        }) { saved ->
            openCopy(saved, document, if (document.security == null) SavedFile.PROTECTED else SavedFile.NEW_PASSWORD, page = pageBeingRead(document))
        }
    }

    fun redactPdf(document: OpenDocument, session: RedactionSession) {
        val marks = session.marks
        perform("Creating redacted PDF…", {
            val folder = library.scratch()
            try {
                val target = File(folder, "Redacted.pdf")
                engine.saveRedactedCopy(document.file, target, marks)
                val password = engine.passwordFor(document.file)
                val saved = library.addCopy(target, document.id, document.title, FileChange.REDACTED)
                if (document.security?.protected == true && !password.isNullOrEmpty()) openWith(saved, password)
                else OpenDocument(saved.file, FileKind.PDF, document.pages, saved.id)
            } finally { folder.deleteRecursively() }
        }) { saved ->
            openCopy(saved, document, page = session.page)
        }
    }

    /** Opens a copy with the password it was just given, so that nobody has to type it again at once. */
    private fun openWith(saved: LibraryFile, password: String): OpenDocument {
        val access = engine.pdfAccess(saved.file, password)
        engine.rememberPassword(saved.file, password)
        return OpenDocument(saved.file, FileKind.PDF, access.pages, saved.id, access)
    }

    /** Says which of the file’s rules stops a tool. */
    private fun allowed(document: OpenDocument, use: PdfUse): Boolean {
        error = document.security?.refusal(use) ?: return true
        return false
    }

    /** The page of a PDF that is being read. Every tool starts there. */
    private fun pageBeingRead(document: OpenDocument): Int =
        (routes.lastOrNull { it is Route.Detail && it.document.file == document.file } as? Route.Detail)?.reader?.run { requestedPage ?: page }
            ?.coerceIn(0, (document.pages - 1).coerceAtLeast(0)) ?: 0

    fun edit(document: OpenDocument) {
        val page = pageBeingRead(document)
        if (allowed(document, PdfUse.EDIT)) perform("Opening editor…", { engine.readEdits(document.file) }) { edit ->
            push(Route.Edit(document, EditorState(edit).apply { select(page) }))
        }
    }

    fun redact(document: OpenDocument) = push(Route.RedactPdf(document, RedactionSession().apply { page = pageBeingRead(document) }))

    /** [at] is a place on the page where people tapped to change what stands there. */
    fun editContent(document: OpenDocument, page: Int = pageBeingRead(document), at: PagePoint? = null) {
        if (allowed(document, PdfUse.CONTENT)) perform("Opening content editor…", { PdfContentSession(library.draftFolder()) }) {
            push(Route.ContentEdit(document, it.starting(page, at)))
        }
    }

    /** Goes from Edit PDF to the text that is printed on the page. What was done so far is saved first, so that one copy has all of it. */
    fun saveEditAndChangeText(document: OpenDocument, session: EditorState, at: PagePoint?) {
        if (!allowed(document, PdfUse.CONTENT)) return
        val pages = session.pages
        val page = session.currentIndex
        perform("Saving edited copy…", { saveEditedCopy(document, pages) to PdfContentSession(library.draftFolder()) }) { (saved, content) ->
            openCopy(saved, document, page = page)
            push(Route.ContentEdit(saved, content.starting(page, at)))
        }
    }

    private fun PdfContentSession.starting(page: Int, at: PagePoint?) = also { it.page = page; it.wanted = at }

    internal fun replaceContentImage(session: PdfContentSession, location: ContentLocation, uri: Uri) {
        perform("Preparing replacement image…", {
            val work = File(session.scratch, java.util.UUID.randomUUID().toString())
            try {
                val source = library.importUris(listOf(uri), work).single()
                if (fileKind(source) != FileKind.IMAGE) throw FileProblem("Choose a supported image.")
                engine.check(source, FileKind.IMAGE)
                source
            } catch (failure: Exception) {
                work.deleteRecursively()
                throw failure
            }
        }) { session.set(location, ContentChange.ReplaceImage(it)) }
    }

    internal suspend fun contentPreview(document: OpenDocument, session: PdfContentSession, page: Int,
                                        changes: Map<ContentLocation, ContentChange>): ContentPreview = withContext(Dispatchers.IO) {
        if (changes.isEmpty()) ContentPreview(engine.thumbnail(document.file, page, 1500))
        else {
            val temporary = File.createTempFile("content-preview-", ".pdf", session.scratch)
            try {
                val pressed = mutableSetOf<ContentLocation>()
                engine.saveContentChanges(document.file, temporary, changes) { location, _ -> pressed.add(location) }
                ContentPreview(engine.thumbnail(temporary, page, 1500), pressed)
            } finally { temporary.delete() }
        }
    }

    /** Puts a changed copy in My Files. The copy of a protected PDF has the same protection, and stays open without asking for the password again. */
    private suspend fun keepCopy(original: OpenDocument, copy: File, change: FileChange, pages: Int = original.pages): OpenDocument {
        val saved = library.addCopy(copy, original.id, original.title, change)
        engine.passwordFor(original.file)?.let { engine.rememberPassword(saved.file, it) }
        return OpenDocument(saved.file, FileKind.PDF, pages, saved.id, original.security?.copy(pages = pages))
    }

    fun saveContent(document: OpenDocument, session: PdfContentSession) {
        val changes = session.changes
        perform("Saving edited PDF…", {
            val scratch = library.scratch()
            try {
                val output = File(scratch, "Edited.pdf")
                keepCopy(document, engine.saveContentChanges(document.file, output, changes), FileChange.EDITED)
            } finally { scratch.deleteRecursively() }
        }) { saved ->
            openCopy(saved, document, page = session.page)
        }
    }

    fun fill(document: OpenDocument) {
        if (allowed(document, PdfUse.FILL)) perform("Opening Fill & Sign…", { engine.readFill(document.file) }) {
            openFill(document, it.apply { page = pageBeingRead(document) })
        }
    }

    private fun openFill(document: OpenDocument, session: FillSession) {
        if (session.canPlaceMarks || session.fields.isNotEmpty()) push(Route.Fill(document, session))
        else error = "This PDF has no form fields, and its owner doesn’t allow adding text or a signature."
    }

    fun find(document: OpenDocument) {
        if (!allowed(document, PdfUse.FIND)) return
        val reader = (route as? Route.Detail)?.reader
        reader?.found = null
        push(Route.Find(document, reader?.search ?: PdfFindSession()))
    }

    fun markup(document: OpenDocument) {
        if (allowed(document, PdfUse.MARKUP)) perform("Opening markup…", {
            val scratch = library.draftFolder()
            try { engine.openMarkup(document.file, scratch) }
            catch (failure: Exception) { scratch.deleteRecursively(); throw failure }
        }) { session -> push(Route.Markup(document, session.apply { page = pageBeingRead(document) })) }
    }

    fun saveMarkup(document: OpenDocument, session: MarkupSession) {
        val marks = session.marks
        perform("Saving marked-up copy…", {
            val scratch = library.scratch()
            try {
                val output = File(scratch, "Marked Up.pdf")
                keepCopy(document, engine.saveMarkup(document.file, output, marks), FileChange.MARKED_UP)
            } finally { scratch.deleteRecursively() }
        }) { saved ->
            openCopy(saved, document, page = session.page)
        }
    }

    suspend fun findText(document: OpenDocument, progress: (String) -> Unit): PdfTextIndex {
        val key = document.file.let { it.path + ":" + it.length() + ":" + it.lastModified() }
        if (document.security == null) searchCache.get(key)?.let { return it }
        val index = withContext(Dispatchers.IO) {
            engine.indexPdf(document.file) { page, total ->
                withContext(Dispatchers.Main) { progress("Recognizing scan · Page $page of $total") }
            }
        }
        if (document.security == null) searchCache.put(key, index)
        return index
    }

    fun saveSearchable(document: OpenDocument, index: PdfTextIndex) {
        perform("Saving searchable PDF…", {
            val scratch = library.scratch()
            try {
                val output = File(scratch, "Searchable.pdf")
                keepCopy(document, engine.makeSearchable(document.file, output, index), FileChange.SEARCHABLE)
            } finally { scratch.deleteRecursively() }
        }) { saved ->
            openCopy(saved, document, page = pageBeingRead(document))
        }
    }

    fun lockAnswers(document: OpenDocument, session: FillSession, lock: Boolean) {
        if (allowed(document, PdfUse.CONTENT)) session.lock = lock
    }

    fun saveFill(document: OpenDocument, session: FillSession) {
        val fields = session.changes
        val marks = session.marks
        val lock = session.lock
        perform("Saving filled copy…", {
            val scratch = library.scratch()
            try {
                val output = File(scratch, "Filled.pdf")
                keepCopy(document, engine.saveFill(document.file, output, fields, marks, lock), FileChange.FILLED)
            } finally { scratch.deleteRecursively() }
        }) { saved ->
            openCopy(saved, document, page = session.page)
        }
    }

    fun exportEditable(document: OpenDocument, format: ExportFormat) {
        perform("Converting to ${format.label}…", {
            val scratch = library.scratch()
            try {
                val output = File(scratch, cleanName(document.title, 160) + "." + format.extension)
                val recognized = engine.exportEditable(document.file, output, format) { progress = it }
                Route.EditableResult(library.add(listOf(output)).single(), recognized, saved = SavedFile.COPY, made = true)
            } finally { scratch.deleteRecursively() }
        }) { result ->
            rememberConversion(listOf(result.item.id))
            rememberOpened(result.item.id)
            if (route is Route.EditableFormats) pop()
            push(result)
        }
    }

    fun convert(document: OpenDocument) {
        if (document.kind == FileKind.IMAGE) {
            push(Route.ImageOrder(ImagePdfDraft(listOf(ImageInput(document.file, document.file.name)), SourceMode.IMAGES_TO_PDF, null, null, paper = paper)))
        } else if (allowed(document, PdfUse.CONVERT)) {
            perform("Exporting pages…", { exportImages(document.file) }, ::complete)
        }
    }

    fun saveEdit(document: OpenDocument, session: EditorState) {
        val pages = session.pages
        perform("Saving edited copy…", { saveEditedCopy(document, pages) }) { saved ->
            openCopy(saved, document, page = session.currentIndex)
        }
    }

    private suspend fun saveEditedCopy(document: OpenDocument, pages: List<EditablePage>): OpenDocument {
        val scratch = library.scratch()
        return try {
            keepCopy(document, engine.saveEdit(document.file, pages, File(scratch, "Edited.pdf")), FileChange.EDITED, pages.size)
        } finally { scratch.deleteRecursively() }
    }

    fun chooseTool(mode: SourceMode) {
        if (mode == SourceMode.MERGE) push(Route.Merge(PdfMergeDraft()))
        else push(Route.Sources(mode))
    }

    fun merge(draft: PdfMergeDraft) {
        val inputs = draft.files
        perform("Merging PDFs…", {
            val scratch = library.scratch()
            try {
                val result = engine.mergePdfs(inputs, File(scratch, datedName("Merged PDF") + ".pdf"))
                val count = engine.check(result, FileKind.PDF)
                val shareId = draft.shareId
                val saved = if (shareId == null) library.add(listOf(result)).single()
                else library.add(listOf(result), shareId).single()
                OpenDocument(saved.file, FileKind.PDF, count, saved.id)
            } finally { scratch.deleteRecursively() }
        }) { document ->
            pop()
            openSaved(document, SavedFile.MERGED)
        }
    }

    fun selectPages(document: OpenDocument) { if (allowed(document, PdfUse.EXTRACT)) push(Route.Extract(document)) }

    fun chooseFormat(document: OpenDocument) { if (allowed(document, PdfUse.CONVERT)) push(Route.EditableFormats(document)) }

    fun extract(document: OpenDocument, pages: Set<Int>) {
        perform("Extracting pages…", {
            val scratch = library.scratch()
            try {
                val result = engine.extractPages(document.file, pages, File(scratch, "Extracted.pdf"))
                keepCopy(document, result, FileChange.EXTRACTED, pages.size)
            } finally { scratch.deleteRecursively() }
        }) { result ->
            pop()
            openSaved(result, SavedFile.COPY)
        }
    }

    fun compress(document: OpenDocument) { if (allowed(document, PdfUse.COMPRESS)) push(Route.Compress(document)) }

    fun saveSmallerCopy(document: OpenDocument, choice: CompressionChoice, evenIfLittle: Boolean = false) {
        val level = choice.level
        perform("Compressing PDF…", {
            val scratch = library.scratch()
            try {
                val output = File(scratch, "Compressed.pdf")
                var limit: CompressionLimit? = null
                val reduction = engine.compressPdf(document.file, output, level) { limit = it }
                val copy = if (reduction == null || (reduction.little && !evenIfLittle)) null else keepCopy(document, output, FileChange.COMPRESSED)
                Triple(copy, reduction, limit)
            } finally { scratch.deleteRecursively() }
        }) { (copy, reduction, limit) ->
            if (copy != null) openCopy(copy, document, reduction = reduction, page = pageBeingRead(document))
            else if (reduction != null) choice.little = reduction
            else choice.stopped(level, limit)
        }
    }

    fun rename(item: LibraryFile, name: String) {
        if (mayRename(item.file)) perform("Renaming file…", { library.rename(item.id, name) }) {}
    }

    /** Gives the file on the screen another name and keeps it open. */
    fun renameOpen(id: String, file: File, name: String) {
        if (!mayRename(file)) return
        val password = engine.passwordFor(file)
        perform("Renaming file…", { library.rename(id, name) }) {
            val renamed = items.firstOrNull { it.id == id } ?: return@perform
            if (password != null) {
                engine.forgetPassword(file)
                engine.rememberPassword(renamed.file, password)
            }
            routes.forEachIndexed { index, route ->
                if (route is Route.Detail && route.document.id == id) routes[index] = route.copy(document = route.document.copy(file = renamed.file))
                if (route is Route.EditableResult && route.item.id == id) routes[index] = route.copy(item = renamed)
            }
        }
    }

    fun hideSaved() {
        when (val shown = route) {
            is Route.Detail -> routes[routes.lastIndex] = shown.copy(saved = null, reduction = null)
            is Route.EditableResult -> routes[routes.lastIndex] = shown.copy(saved = null)
            else -> Unit
        }
    }

    fun openLibraryImporter() = push(Route.Sources(SourceMode.OPEN, currentFolder))

    fun createFolder(name: String, move: Set<String> = emptySet()) =
        perform("Creating folder…", { library.createFolder(name, move) }) {}

    fun renameFolder(folder: LibraryFolder, name: String) =
        perform("Renaming folder…", { library.renameFolder(folder.id, name) }) {}

    fun removeFolder(folder: LibraryFolder) = perform("Removing folder…", { library.deleteFolder(folder.id) }) {
        if (currentFolder == folder.id) currentFolder = null
    }

    fun moveFiles(ids: Set<String>, folder: String?) = perform("Moving files…", { library.move(ids, folder) }) {}
    fun favoriteFiles(ids: Set<String>, favorite: Boolean) =
        perform("Updating favorites…", { library.favorite(ids, favorite) }) {}
    fun trashFiles(ids: Set<String>) = perform("Moving to Recently Deleted…", { library.trash(ids) }) {}
    fun restoreFiles(ids: Set<String>) = perform("Restoring files…", { library.restore(ids) }) {
        // A folder can be removed while its files are in Recently Deleted.
        val places = ids.map { id -> libraryState.folders.firstOrNull { it.id == libraryState.placement(id).folderId }?.name }.distinct()
        confirmSaved(when {
            places.size > 1 -> "Restored to where they were"
            places.single() == null -> "Restored to My Files"
            else -> "Restored to “${places.single()}”"
        })
    }
    fun permanentlyDeleteFiles(ids: Set<String>) = perform("Deleting permanently…", { library.emptyTrash(ids) }) {
        dropWorkWithoutFile()
        dropPrintsWithoutFile()
    }

    /** Whoever deletes a file for good does not expect a copy of it in Print History. The job itself stays in the list. */
    private fun dropPrintsWithoutFile() {
        val present = (items + libraryState.recentlyDeleted).mapTo(hashSetOf()) { it.id }
        val gone = printHistory.filter { entry -> entry.archived && entry.sources.any { it !in present } }
        if (gone.isEmpty()) return
        updatePrintHistory(printHistory.map { if (it in gone) it.copy(archived = false) else it })
        viewModelScope.launch(Dispatchers.IO) { gone.forEach { printStore.remove(it.id) } }
    }

    fun saveToFiles(file: File, destination: Uri) {
        perform("Saving a copy…", {
            try {
                library.exportFile(file, destination)
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (failure: Exception) { throw notSaved(failure, "Couldn’t save this copy. Choose a writable location and try again.") }
        }) {
            confirmSaved("Copy saved to Files")
        }
    }

    /** Puts a copy of everything in My Files into a new folder in a [place] that people chose. */
    fun saveAllFiles(place: Uri) {
        val name = datedName("PDF Printer")
        perform("Saving your files…", {
            try {
                getApplication<Application>().contentResolver.saveAll(library.snapshot(), place, name) { done, all -> progress = Progress("File", done, all) }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (failure: Exception) { throw notSaved(failure, "Couldn’t save your files there. Choose another folder and try again.") }
        }) { count -> confirmSaved((if (count == 1) "1 file" else "$count files") + " saved to “$name”") }
    }

    /** Copies pictures into the gallery of the phone, into an album called like their folder. */
    fun saveToGallery(pictures: List<LibraryFile>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val album = folderOf(pictures)?.name ?: "PDF Printer"
        perform("Saving to your gallery…", {
            getApplication<Application>().contentResolver.saveToGallery(pictures.map { it.file }, album) { done, all -> progress = Progress("Picture", done, all) }
        }) { confirmSaved((if (pictures.size == 1) "1 picture" else "${pictures.size} pictures") + " saved to your gallery, in “$album”") }
    }

    private fun notSaved(failure: Exception, words: String) = FileProblem(if (failure.isFullStorage())
        "There isn’t enough free space in the place you chose. Free some space there or choose another place." else words, failure)

    fun print(document: OpenDocument) {
        val refusal = document.security?.printRefusal
        if (refusal != null) error = refusal else print(document.file)
    }

    fun print(document: File) {
        if (!hasPremiumAccess) return
        perform("Opening print preview…", { prepareSetup(listOf(document)) }) { push(Route.PreparePrint(it)) }
    }

    internal val currentPrintPacket get() = (route as? Route.PreparePrint)?.setup?.packet

    fun startPrintJob() {
        if (!hasPremiumAccess) return
        push(Route.PreparePrint(PrintSetup(emptyList(), 0, "Print job").apply { packet = PrintPacket() }))
    }

    private fun appendToPrintPacket(packet: PrintPacket, sources: suspend (File) -> List<File>) {
        perform("Adding pages…", {
            val scratch = library.draftFolder()
            try {
                val pages = sources(scratch).flatMapIndexed { index, source ->
                    val pdf = when (fileKind(source)) {
                        FileKind.PDF -> source
                        FileKind.IMAGE, FileKind.EDITABLE -> {
                            val folder = File(scratch, "converted-$index").apply { mkdir() }
                            val output = File(folder, source.nameWithoutExtension + ".pdf")
                            if (fileKind(source) == FileKind.IMAGE) engine.imagesToPdf(listOf(source), output, ImagePdfOptions(paper))
                            else engine.officeToPdf(source, output, paper)
                            output
                        }
                        null -> throw FileProblem(unreadable(source))
                    }
                    val access = try { engine.pdfAccess(pdf) } catch (_: PdfPasswordRequired) {
                        throw FileProblem(printsAlone(pdf))
                    }
                    if (access.protected || access.signed || !access.canPrint) throw FileProblem(printsAlone(pdf))
                    (0 until access.pages).map { PrintPacketPage(pdf, it) }
                }
                pages to scratch
            } catch (failure: Exception) {
                scratch.deleteRecursively()
                throw failure
            }
        }) { (pages, scratch) ->
            if (hasPremiumAccess && currentPrintPacket === packet) packet.add(pages, scratch)
            else viewModelScope.launch(Dispatchers.IO) { scratch.deleteRecursively() }
        }
    }

    /** What lands on one sheet of paper. */
    internal suspend fun printPreview(setup: PrintSetup, options: PrintLayout, selection: List<Int>, sheet: Int = 0,
                                      packetPages: List<PrintPacketPage>? = null) = withContext(Dispatchers.IO) {
        val photos = setup.photoList
        val folder = library.scratch()
        try {
            val output = File(folder, "preview-print.pdf")
            if (packetPages == null) engine.composePrintPdf(photos.map { it.file }.ifEmpty { setup.sources }, output, options, selection,
                sheet, photos.map { it.settings })
            else engine.composePrintPacket(packetPages, output, options, folder)
            engine.printSheet(output)
        } finally { folder.deleteRecursively() }
    }

    fun sendPrint(setup: PrintSetup, selection: List<Int>) {
        if (!hasPremiumAccess) return
        val options = setup.options
        options.paper?.let(::usePaper)
        val packetPages = setup.packet?.pages?.let { pages -> selection.map(pages::get) }
        val photos = setup.photoList
        perform("Preparing print job…", {
            val scratch = library.scratch()
            try {
                val name = cleanName(setup.title, 155).ifEmpty { "Document" }
                val output = File(scratch, name + ".pdf")
                if (packetPages == null) engine.composePrintPdf(photos.map { it.file }.ifEmpty { setup.sources }, output, options, selection,
                    photos = photos.map { it.settings })
                else engine.composePrintPacket(packetPages, output, options, scratch)
                val info = engine.printDocumentInfo(output)
                val id = if (setup.protectedInput) java.util.UUID.randomUUID().toString() else printStore.archive(output)
                val printed = (packetPages?.map { it.file } ?: photos.map { it.file }.ifEmpty { setup.sources }).toSet()
                PrintRequest(output, info.pages, setup.title, id, info.mediaSize(), archived = !setup.protectedInput,
                    sources = items.filter { it.file in printed }.map { it.id })
            } catch (failure: Exception) {
                scratch.deleteRecursively()
                throw failure
            }
        }) { printRequest = it }
    }

    internal fun savePrintPacket(setup: PrintSetup, selection: List<Int>) {
        if (!hasPremiumAccess) return
        val packet = setup.packet ?: return
        val pages = packet.pages
        val selected = selection.map(pages::get)
        val options = setup.options
        perform("Saving print PDF…", {
            val scratch = library.scratch()
            try {
                val name = cleanName(setup.title, 145).ifEmpty { "Document" }
                val output = File(scratch, if (name == "Print job") "$name.pdf" else "$name Print.pdf")
                engine.composePrintPacket(selected, output, options, scratch)
                library.add(listOf(output)).single()
            } finally { scratch.deleteRecursively() }
        }) {
            packet.markSaved()
            confirmSaved("Print PDF saved to My Files")
        }
    }

    private fun prepareSetup(sources: List<File>, scratch: File? = null): PrintSetup {
        val first = sources.first()
        val photos = fileKind(first) == FileKind.IMAGE
        val access = if (photos) null else engine.pdfAccess(first)
        if (access?.canPrint == false) throw FileProblem("This PDF doesn’t allow full-quality printing.")
        val pages = access?.pages ?: sources.size
        val title = if (sources.size == 1) first.nameWithoutExtension else "Print photos"
        return PrintSetup(sources, pages, title, scratch, protectedInput = access?.protected == true, paper = paper).apply {
            if (access != null && !access.protected && !access.signed) {
                packet = PrintPacket((0 until access.pages).map { PrintPacketPage(first, it) })
            }
        }
    }

    fun trackPrint(request: PrintRequest, job: PrintJob) {
        val id = request.archiveId ?: return
        val entry = PrintHistoryEntry(id, job.id.toString(), request.title,
            request.pageCount, System.currentTimeMillis(), job.info.state, archived = request.archived, sources = request.sources)
        updatePrintHistory((listOf(entry) + printHistory).take(30))
        startPrintPolling()
    }

    fun trackWebPrint(title: String, job: PrintJob, address: String?) {
        val entry = PrintHistoryEntry(java.util.UUID.randomUUID().toString(), job.id.toString(), title,
            0, System.currentTimeMillis(), job.info.state, address, archived = false)
        updatePrintHistory((listOf(entry) + printHistory).take(30))
        startPrintPolling()
    }

    fun resumePrintPolling() {
        startPrintPolling()
    }

    private fun startPrintPolling() {
        if (printPoll?.isActive == true) return
        printPoll = viewModelScope.launch {
            while (printHistory.any { !it.finished || it.failed }) {
                val states = withContext(Dispatchers.IO) {
                    runCatching { printer?.printJobs?.associate { it.id.toString() to it.info.state } }.getOrNull()
                }
                if (states != null) updatePrintHistory(refreshPrintHistory(printHistory, states, System.currentTimeMillis()))
                delay(nextPrintCheck(active = printHistory.any { !it.finished }, failedIsListed = printHistory.any { it.failed && states?.containsKey(it.systemId) == true },
                    away = leftAt?.let { SystemClock.elapsedRealtime() - it }) ?: break)
            }
        }
    }

    /** Work that goes on without its window. */
    private var background: LongWork? = null

    fun leaveScreen() {
        leftAt = SystemClock.elapsedRealtime()
        val message = workMessage ?: return
        background = LongWork(message, { progress }, ::cancel).also { WorkService.begin(getApplication(), it) }
    }

    fun returnToScreen() {
        leftAt = null
        endBackgroundWork()
        WorkService.forgetResult(getApplication())
    }

    private fun endBackgroundWork() {
        background?.let(WorkService::end)
        background = null
    }

    /** The result has to be there again if Android removes the app before anybody has seen it. */
    private fun finishUnseen(message: String) {
        saveScreens()
        val failed = error
        if (failed == null) WorkService.tell(getApplication(), "Finished: " + message.removeSuffix("…").replaceFirstChar(Char::lowercase), "Tap to see the result.")
        else WorkService.tell(getApplication(), "Couldn’t complete this action", failed)
    }

    /** A printer often finishes while people are in another app already. [nextPrintCheck] says how long the app looks for that. */
    fun pausePrintPolling() {
        if (printHistory.all { it.finished }) printPoll?.cancel()
    }

    fun discardPrint(request: PrintRequest) {
        viewModelScope.launch(Dispatchers.IO) {
            request.discard()
            if (request.archived) request.archiveId?.let(printStore::remove)
        }
    }

    fun reprint(entry: PrintHistoryEntry) {
        if (!entry.archived && entry.webAddress != null) {
            push(Route.WebPrint(WebPrintSession(entry.webAddress)))
            return
        }
        perform("Preparing reprint…", {
            val source = printStore.source(entry.id)
            if (!source.isFile) throw FileProblem("The reprint copy is unavailable. Open the original to print again.")
            preparePrint(source, entry.title).copy(sources = entry.sources)
        }) { printRequest = it }
    }

    fun managePrint(entry: PrintHistoryEntry, restart: Boolean) {
        perform(if (restart) "Restarting print job…" else "Canceling print job…", {
            val job = printer?.printJobs?.firstOrNull { it.id.toString() == entry.systemId }
                ?: throw FileProblem("Android can no longer manage this print job.")
            if (restart) {
                if (!job.isFailed) throw FileProblem("Android can only restart a failed job.")
                job.restart()
            } else {
                if (!(job.isQueued || job.isStarted || job.isBlocked)) throw FileProblem("This print job is no longer active.")
                job.cancel()
            }
            job.info.state
        }) { state ->
            updatePrintHistory(printHistory.map { if (it.id == entry.id) it.copy(status = state) else it })
            startPrintPolling()
        }
    }

    fun clearPrintHistory() { updatePrintHistory(emptyList()) }

    private fun updatePrintHistory(entries: List<PrintHistoryEntry>) {
        if (entries == printHistory) return
        val removed = printHistory.filter { previous -> entries.none { it.id == previous.id } }
        printHistory = entries
        printStore.save(entries)
        if (removed.isNotEmpty()) viewModelScope.launch(Dispatchers.IO) { removed.forEach { printStore.remove(it.id) } }
    }

    internal fun connectNetworkDevice(manager: NsdManager, found: NearbyPrinter) {
        connectNetworkDevice(found.kind) {
            kotlinx.coroutines.withTimeoutOrNull(12_000) { resolveNearbyPrinter(manager, found) }
                ?: throw FileProblem("Couldn’t reach this device. Try again on the same Wi-Fi.")
        }
    }

    fun connectNetworkDevice(kind: NetworkDeviceKind, input: String) {
        val address = deviceAddress(input, kind) ?: return
        connectNetworkDevice(kind) { address }
    }

    private fun connectNetworkDevice(kind: NetworkDeviceKind, resolver: suspend () -> java.net.URI) {
        perform("Connecting to " + kind.label.lowercase() + "…", {
            val address = resolver()
            val reading = readNetworkDevice(kind, address)
            val title = when (reading) {
                is DeviceReading.Printer -> reading.status.title
                is DeviceReading.Scanner -> reading.options.title
            }
            newDevice(kind, title, address) to reading
        }) { (device, reading) ->
            val existing = networkDevices.firstOrNull { it.kind == device.kind && it.address == device.address }
            val saved = if (existing == null) device else device.copy(id = existing.id)
            networkDevices = (listOf(saved) + networkDevices.filterNot { it.id == saved.id }).take(30)
            connections.save(networkDevices)
            push(Route.NetworkDevice(saved, reading))
        }
    }

    fun refreshNetworkDevice(device: SavedNetworkDevice) {
        perform("Reading " + device.kind.label.lowercase() + "…", {
            readNetworkDevice(device.kind, java.net.URI(device.address))
        }) { reading ->
            val detail = Route.NetworkDevice(device, reading)
            if (route is Route.NetworkDevice) routes[routes.lastIndex] = detail else push(detail)
        }
    }

    fun forgetNetworkDevice(device: SavedNetworkDevice) {
        networkDevices = networkDevices.filterNot { it.id == device.id }
        connections.save(networkDevices)
        if ((route as? Route.NetworkDevice)?.device?.id == device.id) pop()
    }

    private fun readNetworkDevice(kind: NetworkDeviceKind, address: java.net.URI): DeviceReading = reachingDevice {
        if (kind == NetworkDeviceKind.PRINTER) DeviceReading.Printer(printerStatus(address))
        else DeviceReading.Scanner(scannerOptions(address))
    }

    internal fun scanNetworkDevice(device: SavedNetworkDevice, options: ScanSource, feeder: Boolean) {
        perform("Scanning from " + device.name + "…", "Scanning from a network scanner", {
            keepScan { scratch ->
                val files = reachingDevice { scanFromDevice(java.net.URI(device.address), options, feeder, scratch) }
                val pdf = File(scratch, datedName("Scan") + ".pdf")
                if (files.all { fileKind(it) == FileKind.IMAGE }) engine.imagesToPdf(files, pdf, ImagePdfOptions(paper))
                else if (files.size == 1 && fileKind(files.single()) == FileKind.PDF) files.single().copyTo(pdf)
                else if (files.all { fileKind(it) == FileKind.PDF }) engine.mergePdfs(files, pdf)
                else throw FileProblem("The scanner returned a mix of unsupported page types.")
                pdf
            }
        }, ::openScan)
    }

    fun previewPrinter() {
        perform("Opening printer picker…", {
            val scratch = library.scratch()
            try {
                val sample = File(scratch, "Test page.pdf")
                writeTestPage(sample, paper)
                PrintRequest(sample, 1, "PDF Printer test page", archiveId = null, engine.printDocumentInfo(sample).mediaSize())
            } catch (failure: Exception) {
                scratch.deleteRecursively()
                throw failure
            }
        }) { printRequest = it }
    }

    private sealed interface Outcome {
        data class Locked(val item: LibraryFile, val mode: SourceMode) : Outcome
        data class Refused(val document: OpenDocument, val reason: String) : Outcome
        data class Open(val document: OpenDocument, val editor: EditSource?) : Outcome
        data class Exports(val files: List<LibraryFile>, val folder: String? = null) : Outcome
        data class Ordered(
            val files: List<ImageInput>, val mode: SourceMode, val staged: File? = null, val shareId: String? = null
        ) : Outcome
        data class SharedMerge(val batch: SharedBatch) : Outcome
        data class MergeFiles(val files: List<File>, val staged: File, val leftOut: List<File>) : Outcome
        data class AppendImages(val files: List<ImageInput>, val staged: File) : Outcome
        data class ChooseFormat(val document: OpenDocument) : Outcome
        data class OfficeFile(val item: LibraryFile, val mode: SourceMode) : Outcome
        data class OfficePdf(val document: OpenDocument, val notes: List<String>) : Outcome
        data class FillDocument(val document: OpenDocument, val session: FillSession) : Outcome
        data class ChoosePages(val document: OpenDocument) : Outcome
        data class ChooseCompression(val document: OpenDocument) : Outcome
        data class SetupPrint(val setup: PrintSetup) : Outcome
    }

    private suspend fun prepareImported(uris: List<Uri>, mode: SourceMode, folder: String?): Outcome {
        val scratch = library.draftFolder()
        var keep = false
        try {
            val sources = library.importUris(uris, scratch)
            val kinds = sources.map { file ->
                val kind = fileKind(file) ?: throw FileProblem(unreadable(file))
                if (!mode.accepts(kind)) throw FileProblem("This file type doesn’t match the selected tool.")
                kind
            }
            if (sources.size == 1 && kinds.single() == FileKind.PDF && !mode.multiple) {
                val protected = try { engine.pdfAccess(sources.single()).protected } catch (_: PdfPasswordRequired) { true }
                if (protected) return prepare(sources.single(), FileKind.PDF, mode, null, folder)
            }
            val leftOut = mutableListOf<File>()
            sources.zip(kinds).forEach { (file, kind) ->
                if (mode.multiple && kind == FileKind.PDF) {
                    val protected = try { engine.pdfAccess(file).protected } catch (_: PdfPasswordRequired) { true }
                    if (protected && mode == SourceMode.MERGE && sources.size > 1) { leftOut += file; return@forEach }
                    if (protected) throw FileProblem(if (mode == SourceMode.MERGE) protectedInMerge(listOf(file)) else printsAlone(file))
                }
                engine.check(file, kind)
            }
            if (mode == SourceMode.PRINT_PHOTOS || mode == SourceMode.PRINT && kinds.first() != FileKind.EDITABLE) {
                val setup = prepareSetup(sources, scratch)
                keep = true
                return Outcome.SetupPrint(setup)
            }
            if (leftOut.size == sources.size) throw FileProblem(protectedInMerge(leftOut))
            if (mode.multiple) {
                keep = true
                if (mode == SourceMode.MERGE) return Outcome.MergeFiles(sources - leftOut.toSet(), scratch, leftOut)
                if (mode == SourceMode.ADD_IMAGES) return Outcome.AppendImages(sources.map { ImageInput(it, it.name) }, scratch)
                return Outcome.Ordered(sources.map { ImageInput(it, it.name) }, mode, scratch)
            }
            return prepare(sources.first(), kinds.first(), mode, null, folder)
        } finally {
            if (!keep) scratch.deleteRecursively()
        }
    }

    private suspend fun prepare(file: File, kind: FileKind, mode: SourceMode, item: LibraryFile?, folder: String? = null): Outcome {
        suspend fun stored() = item ?: library.add(listOf(file), destinationFolder = folder).single().also { engine.knowAlso(it.file, file) }
        if (kind == FileKind.EDITABLE) {
            engine.check(file, kind)
            val stored = stored()
            return Outcome.OfficeFile(stored, mode)
        }
        var signed = false
        if (kind == FileKind.PDF) {
            val access = try { engine.pdfAccess(file) } catch (_: PdfPasswordRequired) { null }
            signed = access?.signed == true
            if (access == null || access.protected) {
                val stored = stored()
                if (access == null || (mode == SourceMode.PRINT && !access.canPrint)) return Outcome.Locked(stored, mode)
                return prepareProtected(OpenDocument(stored.file, kind, access.pages, stored.id, access), access, mode)
            }
        }
        when (mode) {
            SourceMode.PDF_TO_IMAGES -> return exportImages(file)
            SourceMode.PRINT -> return Outcome.SetupPrint(prepareSetup(listOf(file)))
            else -> Unit
        }
        val count = engine.check(file, kind)
        val edit = if (mode == SourceMode.EDIT) engine.readEdits(file) else null
        val stored = stored()
        val document = OpenDocument(stored.file, kind, count, stored.id, signed = signed)
        if (mode == SourceMode.EXTRACT) return Outcome.ChoosePages(document)
        if (mode == SourceMode.COMPRESS) return Outcome.ChooseCompression(document)
        if (mode == SourceMode.EXPORT_EDITABLE) return Outcome.ChooseFormat(document)
        if (mode == SourceMode.FILL) return Outcome.FillDocument(document, engine.readFill(stored.file))
        return Outcome.Open(document, editor = edit)
    }

    /** A PDF that opened, but whose owner may have ruled out some tools. */
    private suspend fun prepareProtected(document: OpenDocument, access: PdfAccess, mode: SourceMode): Outcome {
        mode.use?.let(access::refusal)?.let { return Outcome.Refused(document, it) }
        return when (mode) {
            SourceMode.PRINT -> Outcome.SetupPrint(PrintSetup(listOf(document.file), access.pages, document.title, protectedInput = true))
            SourceMode.FILL -> Outcome.FillDocument(document, engine.readFill(document.file))
            SourceMode.EDIT -> Outcome.Open(document, engine.readEdits(document.file))
            SourceMode.EXTRACT -> Outcome.ChoosePages(document)
            SourceMode.EXPORT_EDITABLE -> Outcome.ChooseFormat(document)
            SourceMode.PDF_TO_IMAGES -> exportImages(document.file)
            SourceMode.COMPRESS -> Outcome.ChooseCompression(document)
            else -> Outcome.Open(document, editor = null)
        }
    }

    private suspend fun exportImages(file: File): Outcome.Exports {
        val scratch = library.scratch()
        return try {
            val pictures = engine.pdfToImages(file, scratch) { page, all -> progress = Progress("Page", page, all) }
            if (pictures.size == 1) Outcome.Exports(library.add(pictures))
            else library.addFolder(file.nameWithoutExtension, pictures).let { Outcome.Exports(it, library.snapshot().placement(it.first().id).folderId) }
        } finally { scratch.deleteRecursively() }
    }

    private suspend fun preparePrint(file: File, title: String = file.nameWithoutExtension): PrintRequest {
        val scratch = library.scratch()
        return try {
            val name = cleanName(title, 160).ifEmpty { "Document" }
            val output = File(scratch, "$name.pdf")
            if (fileKind(file) == FileKind.PDF) file.copyTo(output)
            else engine.imagesToPdf(listOf(file), output, ImagePdfOptions(paper))
            val info = engine.printDocumentInfo(output)
            PrintRequest(output, info.pages, title, printStore.archive(output), info.mediaSize())
        } catch (failure: Exception) {
            scratch.deleteRecursively()
            throw failure
        }
    }

    private fun complete(outcome: Outcome) {
        when (outcome) {
            is Outcome.Locked -> push(Route.UnlockPdf(outcome.item, outcome.mode))
            is Outcome.Refused -> {
                rememberOpened(outcome.document.id)
                push(detail(outcome.document))
                error = outcome.reason
            }
            is Outcome.Open -> {
                rememberOpened(outcome.document.id)
                val edit = outcome.editor
                if (edit != null) push(Route.Edit(outcome.document, EditorState(edit)))
                else push(detail(outcome.document))
            }
            is Outcome.Exports -> {
                rememberConversion(outcome.folder?.let(::listOf) ?: outcome.files.map { it.id })
                push(Route.Exported(outcome.files))
            }
            is Outcome.Ordered -> push(Route.ImageOrder(ImagePdfDraft(outcome.files, outcome.mode, outcome.shareId, outcome.staged, paper = paper)))
            is Outcome.AppendImages -> (route as? Route.ImageOrder ?: Route.ImageOrder(ImagePdfDraft(emptyList(), SourceMode.IMAGES_TO_PDF, null, null, paper = paper))
                .also(::push)).draft.add(outcome.files, outcome.staged)
            is Outcome.ChooseFormat -> push(Route.EditableFormats(outcome.document))
            is Outcome.OfficeFile -> {
                rememberOpened(outcome.item.id)
                push(Route.EditableResult(outcome.item, sourceMode = outcome.mode))
            }
            is Outcome.OfficePdf -> {
                outcome.document.id?.let { rememberConversion(listOf(it)) }
                openSaved(outcome.document, SavedFile.COPY, officeNotes = outcome.notes)
            }
            is Outcome.FillDocument -> openFill(outcome.document, outcome.session)
            is Outcome.SharedMerge -> push(Route.Merge(PdfMergeDraft(outcome.batch.id, outcome.batch.files).apply {
                staged.add(outcome.batch.directory)
            }))
            is Outcome.MergeFiles -> {
                (route as? Route.Merge ?: Route.Merge(PdfMergeDraft()).also(::push)).draft.add(outcome.files, outcome.staged)
                if (outcome.leftOut.isNotEmpty()) error = protectedInMerge(outcome.leftOut) +
                    if (outcome.files.size == 1) " The other PDF was added." else " The other ${outcome.files.size} PDFs were added."
            }
            is Outcome.ChoosePages -> push(Route.Extract(outcome.document))
            is Outcome.ChooseCompression -> push(Route.Compress(outcome.document))
            is Outcome.SetupPrint -> push(Route.PreparePrint(outcome.setup))
        }
    }

    /** The end of every tool that makes a PDF: opens it and says where it is. */
    private fun openSaved(document: OpenDocument, saved: SavedFile, reduction: PdfSizeReduction? = null, officeNotes: List<String> = emptyList(), page: Int = 0) {
        rememberOpened(document.id)
        rememberPdfPage(document, page)
        push(detail(document, reduction, officeNotes).copy(saved = saved))
    }

    /**
     * Opens a changed copy in place of the tool that made it and of the version it was made from. Otherwise Back would lead
     * through every older version. A scan that is not saved yet stays, because it exists nowhere else.
     */
    private fun openCopy(copy: OpenDocument, of: OpenDocument, saved: SavedFile = SavedFile.COPY, reduction: PdfSizeReduction? = null, page: Int = 0) {
        while (true) {
            val top = route ?: break
            if (top.pdf != of.file || (top is Route.Detail && top.unsaved)) break
            release(routes.removeAt(routes.lastIndex))
        }
        openSaved(copy, saved, reduction, page = page)
    }

    /** For a file that stays in the background, because the next step is already open. */
    private fun confirmSaved(message: String) {
        saveConfirmationMessage = message
        saveConfirmation++
    }

    private fun rememberOpened(id: String?) {
        if (id == null) return
        opened = (listOf(id) + opened.filter { it != id }).take(25)
        prefs.edit().putString("recents", opened.joinToString(",")).apply()
    }

    private fun rememberConversion(ids: List<String>) {
        if (ids.isEmpty()) return
        conversionIds = (ids + conversionIds).distinct().take(60)
        prefs.edit().putString("conversions", conversionIds.joinToString(",")).apply()
    }

    /** The first start of a version that empties Recently Deleted by itself. */
    private fun trashCountsFrom(): Long = prefs.getLong("trash_counts_from", 0L).takeIf { it > 0 }
        ?: System.currentTimeMillis().also { prefs.edit().putLong("trash_counts_from", it).apply() }

    private var notifyChoice by mutableStateOf(prefs.getBoolean("asked_to_notify", false))
    /** Android shows its question once or twice at most. After that a button for it would do nothing. */
    var askedToNotify
        get() = notifyChoice
        set(value) { notifyChoice = value; prefs.edit().putBoolean("asked_to_notify", value).apply() }

    /** The window was closed for good, so there is nothing to come back to. */
    fun forgetScreens() = screens.forget(window)

    override fun onCleared() {
        endBackgroundWork()
        subscriptions.close()
        inbox.release()
        engine.forgetPasswords()
        super.onCleared()
    }

    private fun <T> perform(message: String, work: suspend () -> T, completed: (T) -> Unit) = perform(message, message, work, completed)

    /** [action] is what the developers learn when it fails. A [message] with a name in it needs one without. */
    private fun <T> perform(message: String, action: String, work: suspend () -> T, completed: (T) -> Unit) {
        if (job != null) return
        workMessage = message
        progress = null
        job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            var canceled = false
            try {
                val (result, refreshed) = withContext(Dispatchers.IO) { work() to library.snapshot() }
                libraryState = refreshed
                workMessage = null
                completed(result)
            } catch (_: CancellationException) {
                canceled = true
                // Canceled operations leave the current screen available for another selection. The file may already be saved.
                withContext(NonCancellable) { readLibrary()?.let { libraryState = it } }
            } catch (failure: Exception) {
                // A refusal with nothing behind it is an answer and not a failure.
                if (failure !is FileProblem || failure.cause != null) reportFailure(action, failure)
                error = explain(failure)
            } catch (failure: OutOfMemoryError) {
                reportFailure(action, failure)
                error = explain(failure)
            } finally {
                workMessage = null
                job = null
                val unseen = background != null
                endBackgroundWork()
                if (unseen) if (canceled) saveScreens() else finishUnseen(message)
                deliverResults()
                deliverNextShare()
            }
        }
        job?.start()
    }
}
