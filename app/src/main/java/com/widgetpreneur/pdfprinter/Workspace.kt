package com.widgetpreneur.pdfprinter

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.HideSource
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import java.io.File
import kotlinx.coroutines.delay

@Composable
internal fun PdfPrinterApp(
    model: WorkspaceModel, browse: (SourceMode) -> Unit, photos: (SourceMode) -> Unit,
    scan: () -> Unit, printSettings: () -> Unit, share: (List<File>) -> Unit, saveToFiles: (File) -> Unit, saveAll: () -> Unit,
    openExternal: (File) -> Unit, purchase: (BillingPeriod) -> Unit, manageSubscription: () -> Unit, askToNotify: (() -> Unit)?,
) {
    val activity = LocalActivity.current
    // Back would close the window, and the work that waits for a plan with it. The app only steps into the background instead.
    BackHandler(model.workWaits && (model.phase == SessionPhase.OFFER || model.phase == SessionPhase.FILES_ONLY)) { activity?.moveTaskToBack(true) }
    val background = if (model.phase == SessionPhase.OFFER) Modifier.entryBackground()
        else Modifier.background(MaterialTheme.colorScheme.background)
    Box(Modifier.fillMaxSize().then(background).oneTapPerPage(model.phase),
        contentAlignment = Alignment.TopCenter) {
        when (model.phase) {
            SessionPhase.ONBOARDING -> OnboardingScreen(onFinish = model::finishOnboarding)
            SessionPhase.CHECKING_SUBSCRIPTION -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    CircularProgressIndicator(Modifier.size(30.dp))
                    Text("Checking subscription…")
                    TextButton(onClick = model::openSavedFiles) { Text("Open My Files") }
                }
            }
            SessionPhase.OFFER -> Box(Modifier.safeDrawingPadding().widthIn(max = 580.dp)) {
                OfferScreen(model, purchase, manageSubscription, printSettings)
            }
            SessionPhase.WORKSPACE -> Workspace(model, browse, photos, scan, printSettings, share, saveToFiles, saveAll,
                openExternal, manageSubscription)
            SessionPhase.FILES_ONLY -> Workspace(model, browse, photos, scan, printSettings, share, saveToFiles, saveAll,
                openExternal, manageSubscription, filesOnly = true)
        }
    }
    model.subscriptions.message?.let { message ->
        AppDialog("Google Play subscription", model.subscriptions::dismissMessage,
            confirmButton = { TextButton(onClick = model.subscriptions::dismissMessage) { Text("OK") } }) { Text(message) }
    }
    model.busy?.let { message ->
        // A stray touch beside the dialog must not cancel minutes of work. Back and Cancel still do.
        AlertDialog(onDismissRequest = model::cancel, properties = DialogProperties(dismissOnClickOutside = false), title = { Text(message) },
            text = {
                var takesLong by remember(message) { mutableStateOf(false) }
                LaunchedEffect(message) { delay(3_000); takesLong = true }
                val progress = model.progress
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    if (progress == null) CircularProgressIndicator(Modifier.size(28.dp))
                    else {
                        LinearProgressIndicator({ (progress.done - 1f) / progress.all }, Modifier.fillMaxWidth())
                        Text(progress.words)
                    }
                    if (takesLong) {
                        Text("You can use other apps meanwhile.")
                        if (askToNotify != null) TextButton(onClick = askToNotify, contentPadding = PaddingValues(0.dp)) { Text("Tell me when it’s done") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = model::cancel) { Text("Cancel") } })
    }
    model.error?.let { message ->
        AppDialog("Couldn’t complete this action", model::dismissError,
            confirmButton = { TextButton(onClick = model::dismissError) { Text("OK") } }) { Text(message) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Workspace(
    model: WorkspaceModel, browse: (SourceMode) -> Unit, photos: (SourceMode) -> Unit,
    scan: () -> Unit, printSettings: () -> Unit, share: (List<File>) -> Unit, saveToFiles: (File) -> Unit, saveAll: () -> Unit,
    openExternal: (File) -> Unit, manageSubscription: () -> Unit, filesOnly: Boolean = false,
) {
    val route = model.route?.takeIf { !filesOnly || it.availableInMyFiles() }
    val snackbarHost = remember { SnackbarHostState() }
    LaunchedEffect(model.saveConfirmation) {
        if (model.saveConfirmation > 0L) {
            snackbarHost.showSnackbar(model.saveConfirmationMessage)
            model.saveConfirmation = 0L
        }
    }
    var confirmBack by rememberSaveable { mutableStateOf(false) }
    val tabStates = rememberSaveableStateHolder()
    fun back() {
        if (route?.unsaved == true) confirmBack = true else model.pop()
    }
    BackHandler(route != null) { back() }
    val tabs = route == null && !filesOnly
    val low = lowWindow()
    fun choose(tab: Tab) { Analytics.tap("navigation", tab.name.lowercase()); model.tab = tab }
    val steps = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHost) },
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            val title = route?.title() ?: if (filesOnly) Tab.FILES.title else model.tab.title.takeUnless { model.tab == Tab.HOME }
            if (title != null) {
                TopAppBar(
                    title = { Text(title, maxLines = if (low) 1 else 2, overflow = TextOverflow.Ellipsis) },
                    expandedHeight = if (low) maxOf(48.dp, with(LocalDensity.current) { MaterialTheme.typography.titleLarge.lineHeight.toDp() }) else TopAppBarDefaults.TopAppBarExpandedHeight,
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    navigationIcon = {
                        // The same way as Android's own Back, so that a list inside a screen closes first.
                        if (route != null) IconButton(onClick = { steps?.onBackPressed() }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back")
                        }
                    },
                    actions = {
                        if (!filesOnly && route == null && model.tab == Tab.FILES) IconButton(
                            onClick = model::openLibraryImporter
                        ) { Icon(Icons.Rounded.Add, "Import") }
                        if (route is Route.Detail) DocumentActions(route.document, model, saveToFiles, filesOnly)
                    }
                )
            }
        },
        bottomBar = {
            if (tabs && !low) NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                Tab.entries.forEach { tab ->
                    NavigationBarItem(selected = model.tab == tab, onClick = { choose(tab) }, icon = { Icon(tab.icon, null) }, label = { Text(tab.title) },
                        colors = NavigationBarItemDefaults.colors(
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ))
                }
            }
        }
    ) { padding ->
        Row(Modifier.padding(padding).fillMaxSize()) {
            // Sideways the height is what is missing, so the tabs stand at the side.
            if (tabs && low) NavigationRail(containerColor = MaterialTheme.colorScheme.background, windowInsets = WindowInsets(0)) {
                Tab.entries.forEach { tab ->
                    NavigationRailItem(selected = model.tab == tab, onClick = { choose(tab) }, icon = { Icon(tab.icon, null) }, label = { Text(tab.title) },
                        colors = NavigationRailItemDefaults.colors(
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ))
                }
            }
            Box(Modifier.weight(1f).wrapContentWidth().widthIn(max = 820.dp).fillMaxSize()) {
                when (route) {
                    null -> {
                        val tab = if (filesOnly) Tab.FILES else model.tab
                        // Keeps the search, filter and scroll position while a file from the list is open.
                        tabStates.SaveableStateProvider(tab.name) {
                            when (tab) {
                                Tab.HOME -> Home(model, scan, { browse(SourceMode.PRINT) }, manageSubscription, seeAll = {
                                    tabStates.removeState(Tab.FILES.name)
                                    model.currentFolder = null
                                    model.tab = Tab.FILES
                                })
                                Tab.FILES -> FilesScreen(model, share, saveToFiles, saveAll, filesOnly)
                                Tab.TOOLS -> ToolsTab(model::chooseTool,
                                    create = { model.push(Route.CreateTextPdf(TextPdfDraft(paper = model.paper))) },
                                    web = { model.push(Route.WebPrint()) },
                                    history = { model.push(Route.ConversionHistory) })
                            }
                        }
                    }
                    is Route.Sources -> SourceScreen(
                        mode = route.mode,
                        saved = { model.push(Route.SavedSource(route.mode)) },
                        browse = { browse(route.mode) },
                        photos = { photos(route.mode) },
                        scan = { model.startPrintJob(); scan() }, setup = { model.push(Route.Printer) },
                        history = { model.push(Route.PrintHistory) },
                        printPhotos = { model.push(Route.Sources(SourceMode.PRINT_PHOTOS)) },
                        printText = { model.push(Route.CreateTextPdf(TextPdfDraft(initialName = "Print text", print = true, paper = model.paper))) },
                        printLabels = { model.push(Route.CreateTextPdf(TextPdfDraft(initialName = "Labels", print = true, labels = true))) },
                        printWeb = { model.push(Route.WebPrint()) }, startPrintJob = model::startPrintJob,
                    )
                    is Route.SavedSource -> SavedSourceScreen(route.mode, model.items) { model.useSaved(it, route.mode) }
                    is Route.ImageOrder -> ConversionSetupScreen(route.draft, model.engine,
                        addPhotos = { photos(SourceMode.ADD_IMAGES) }, browse = { browse(SourceMode.ADD_IMAGES) },
                        myFiles = { model.push(Route.SavedSource(SourceMode.ADD_IMAGES)) }) { model.convertImages(route.draft) }
                    is Route.Merge -> MergePdfScreen(
                        route.draft,
                        saved = { model.push(Route.SavedSource(SourceMode.MERGE)) },
                        browse = { browse(SourceMode.MERGE) },
                        merge = { model.merge(route.draft) }
                    )
                    is Route.Extract -> ExtractPagesScreen(route.document, model.engine) { model.extract(route.document, it) }
                    is Route.Compress -> CompressScreen(route.document, route.choice) { model.saveSmallerCopy(route.document, route.choice, it) }
                    is Route.Detail -> DocumentScreen(route.document, model, share, route.reader, route.officeNotes, filesOnly) {
                        route.saved?.let { saved ->
                            route.document.id?.let { id ->
                                SavedCard(saved, route.document.file, id, model, Modifier.padding(horizontal = 13.dp, vertical = 6.dp), route.reduction,
                                    deleteScan = if (saved == SavedFile.SCAN) ({ model.deleteScan(route) }) else null)
                            }
                        }
                    }
                    is Route.UnlockPdf -> UnlockPdfScreen(route) { model.unlockPdf(route, it) }
                    is Route.ProtectPdf -> ProtectPdfScreen(route) { model.protectPdf(route.document, it) }
                    is Route.RedactPdf -> RedactPdfScreen(route.document, route.session, model.engine) { model.redactPdf(route.document, route.session) }
                    is Route.Edit -> EditorScreen(route.document, route.session, model)
                    is Route.ContentEdit -> ContentEditorScreen(route.document, route.session, model)
                    is Route.Fill -> FillSignScreen(route.document, route.session, model)
                    is Route.Markup -> MarkupScreen(route.document, route.session, model)
                    is Route.Find -> FindPdfScreen(route.document, route.session, model)
                    is Route.EditableFormats -> EditableFormatScreen(route.document) { model.exportEditable(route.document, it) }
                    is Route.EditableResult -> EditableResultScreen(route.item, route.recognizedPages, route.sourceMode, model.paper,
                        saved = { route.saved?.let { SavedCard(it, route.item.file, route.item.id, model) } },
                        share = { share(listOf(route.item.file)) }, save = { saveToFiles(route.item.file) },
                        open = { openExternal(route.item.file) }, allowConversion = !filesOnly, made = route.made,
                        convert = { title, fit, paper -> model.officeToPdf(route.item, title, fit, paper) })
                    is Route.Exported -> ExportResults(route.files, model.folderOf(route.files)?.name, model::open, share, model::saveToGallery)
                    Route.Scan -> ScanScreen(model.scannerStarting, model.scannerMessage, scan, photos, browse)
                    Route.Printer -> PrinterConnectionScreen(model.printHistory.size, printSettings, model::previewPrinter,
                        history = { model.push(Route.PrintHistory) }, devices = { model.push(Route.NetworkDevices) })
                    Route.NetworkDevices -> PrinterDevicesScreen(model)
                    is Route.NetworkDevice -> PrinterDeviceScreen(route.device, route.reading, model)
                    Route.PrintHistory -> PrintHistoryScreen(model.printHistory, model::reprint, model::managePrint, model::clearPrintHistory)
                    is Route.PreparePrint -> {
                        val packet = route.setup.packet
                        if (packet == null) PrintSetupScreen(route.setup, model)
                        else key(packet) {
                            PrintPacketScreen(route.setup, packet, model, scan,
                                saved = { model.push(Route.SavedSource(SourceMode.PRINT_JOB_FILES)) },
                                browse = { browse(SourceMode.PRINT_JOB_FILES) }, photos = { photos(SourceMode.PRINT_JOB_FILES) })
                        }
                    }
                    is Route.CreateTextPdf -> CreateTextPdfScreen(route.draft, { model.replacedBy(route.draft) }) { model.createTextPdf(route.draft, it) }
                    // A page that is shared while another one is open gets a view of its own.
                    is Route.WebPrint -> key(route.session) { WebPrintScreen(route.session, model) }
                    Route.ConversionHistory -> ConversionHistoryScreen(model.conversions, { model.folderOf(it)?.name }, model::open) { model.push(Route.Exported(it)) }
                }
            }
        }
    }
    if (confirmBack) {
        AlertDialog(onDismissRequest = { confirmBack = false }, title = { Text("Discard unsaved changes?") },
            confirmButton = { TextButton(onClick = { confirmBack = false; model.pop() }) { Text("Discard changes") } },
            dismissButton = { TextButton(onClick = { confirmBack = false }) { Text("Keep editing") } })
    }
}

private fun passwordTool(document: OpenDocument) = if (document.security == null) "Protect with password" else "Change password"

/** A tool has the same name here, in the menus and in the Tools tab. */
private fun Route.title(): String = when (this) {
    is Route.Sources -> mode.title
    is Route.SavedSource -> "My Files"
    is Route.ImageOrder -> draft.mode.title
    is Route.Merge -> SourceMode.MERGE.title
    is Route.Extract -> SourceMode.EXTRACT.title
    is Route.Compress -> SourceMode.COMPRESS.title
    is Route.Detail -> if (document.id == null) "Review scan" else document.title
    is Route.Edit -> SourceMode.EDIT.title
    is Route.ContentEdit -> "Edit existing content"
    is Route.UnlockPdf -> if (owner) "Owner access" else "Unlock protected PDF"
    is Route.ProtectPdf -> passwordTool(document)
    is Route.RedactPdf -> "Redact PDF"
    is Route.Fill -> SourceMode.FILL.title
    is Route.Markup -> "Mark up"
    is Route.Find -> "Find in PDF"
    is Route.EditableFormats -> SourceMode.EXPORT_EDITABLE.title
    is Route.EditableResult -> when (sourceMode) {
        SourceMode.PRINT, SourceMode.OFFICE_TO_PDF -> "Convert to PDF"
        else -> "Editable document"
    }
    is Route.Exported -> "Exported Images"
    Route.Scan -> "Scan"
    Route.Printer -> "Set Up Printer"
    Route.NetworkDevices -> "Printers and scanners"
    is Route.NetworkDevice -> device.name
    Route.PrintHistory -> "Print History"
    is Route.PreparePrint -> "Prepare print"
    is Route.WebPrint -> "Web page"
    is Route.CreateTextPdf -> if (draft.labels) "Print labels" else if (draft.print) "Print text or email" else "Create a PDF"
    Route.ConversionHistory -> "Conversion History"
}

@Composable
private fun DocumentActions(document: OpenDocument, model: WorkspaceModel, saveToFiles: (File) -> Unit, filesOnly: Boolean) {
    fun look(use: PdfUse) = Modifier.refused(document.security?.refusal(use) != null)
    if (document.kind == FileKind.IMAGE) {
        if (!filesOnly) IconButton(onClick = { model.convert(document) }) {
            Icon(Icons.Rounded.Description, "Convert to PDF")
        }
    } else {
        IconButton(onClick = { model.find(document) }, look(PdfUse.FIND)) {
            Icon(Icons.Rounded.Search, "Find in PDF")
        }
    }

    var expanded by remember(document.file) { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.Rounded.MoreVert, if (document.kind == FileKind.PDF) "PDF actions" else "File actions")
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("Save to Files") },
                leadingIcon = { IconBox(Icons.Rounded.Save, 33.dp, ActionTone.VIOLET) }, onClick = {
                    expanded = false
                    saveToFiles(document.file)
                })
            if (!filesOnly && document.kind == FileKind.PDF) {
                if (document.security?.canPrepareSecureCopy != false) {
                    DropdownMenuItem(text = { Text(passwordTool(document)) },
                        leadingIcon = { IconBox(Icons.Rounded.Lock, 33.dp, ActionTone.VIOLET) }, onClick = {
                            expanded = false
                            model.push(Route.ProtectPdf(document))
                        })
                    DropdownMenuItem(text = { Text("Redact PDF") },
                        leadingIcon = { IconBox(Icons.Rounded.HideSource, 33.dp, ActionTone.ROSE) }, onClick = {
                            expanded = false
                            model.redact(document)
                        })
                } else {
                    DropdownMenuItem(text = { Text("Unlock as owner") }, onClick = {
                        expanded = false
                        model.unlockAsOwner(document)
                    })
                }
            }
            if (!filesOnly && document.kind == FileKind.PDF) {
                DropdownMenuItem(text = { Text("Edit existing content") }, modifier = look(PdfUse.CONTENT),
                    leadingIcon = { IconBox(Icons.Rounded.EditNote, 33.dp, ActionTone.APRICOT) }, onClick = {
                        expanded = false
                        model.editContent(document)
                    })
                DropdownMenuItem(text = { Text(SourceMode.EXPORT_EDITABLE.title) }, modifier = look(PdfUse.CONVERT),
                    leadingIcon = { IconBox(PdfTool.EXPORT_EDITABLE.icon, 33.dp, ActionTone.INDIGO) }, onClick = {
                        expanded = false
                        model.chooseFormat(document)
                    })
                DropdownMenuItem(text = { Text(SourceMode.EXTRACT.title) }, modifier = look(PdfUse.EXTRACT),
                    leadingIcon = { IconBox(PdfTool.EXTRACT.icon, 33.dp, PdfTool.EXTRACT.tone) }, onClick = {
                        expanded = false
                        model.selectPages(document)
                    })
                DropdownMenuItem(text = { Text(SourceMode.COMPRESS.title) }, modifier = look(PdfUse.COMPRESS),
                    leadingIcon = { IconBox(PdfTool.COMPRESS.icon, 33.dp, PdfTool.COMPRESS.tone) }, onClick = {
                        expanded = false
                        model.compress(document)
                    })
                DropdownMenuItem(text = { Text(SourceMode.PDF_TO_IMAGES.title) }, modifier = look(PdfUse.CONVERT),
                    leadingIcon = { IconBox(PdfTool.PDF_TO_IMAGES.icon, 33.dp, PdfTool.PDF_TO_IMAGES.tone) }, onClick = {
                        expanded = false
                        model.convert(document)
                    })
            }
        }
    }
}

@Composable
private fun Home(model: WorkspaceModel, scan: () -> Unit, printFile: () -> Unit, manageSubscription: () -> Unit, seeAll: () -> Unit) {
    val largeText = LocalDensity.current.fontScale >= 1.45f
    val scanDocument = { Analytics.tap("home", "scan"); scan() }
    val openFile = {
        Analytics.tap("home", "open_file")
        model.push(Route.Sources(SourceMode.OPEN))
    }
    val scanIcon = ImageVector.vectorResource(R.drawable.scan_camera)
    val scanAndOpen: @Composable () -> Unit = {
        ActionRow("Scan document", "Capture paper with your camera", scanIcon, tone = ActionTone.MINT, onClick = scanDocument)
        ActionRow("Open file", "Choose a document", Icons.Rounded.FolderOpen, tone = ActionTone.APRICOT, onClick = openFile)
    }
    // Large text leaves no room for the sentence below the tools, and it names the two buttons that a new library needs.
    val startFirst = largeText && model.recent.isEmpty()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(17.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            IconBox(Icons.Rounded.Description, 35.dp, ActionTone.VIOLET)
            Text("PDF Printer", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            val uriHandler = LocalUriHandler.current
            var helpOpen by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { helpOpen = true }) { Icon(Icons.AutoMirrored.Rounded.HelpOutline, "Help") }
                DropdownMenu(helpOpen, onDismissRequest = { helpOpen = false }) {
                    if (model.subscriptions.configured) DropdownMenuItem({ Text("Manage subscription") }, {
                        helpOpen = false
                        manageSubscription()
                    })
                    for ((label, url) in helpLinks) DropdownMenuItem({ Text(label) }, {
                        helpOpen = false
                        runCatching { uriHandler.openUri(url) }.onFailure { model.error = "Couldn’t open the browser." }
                    })
                }
            }
        }
        if (startFirst) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StartHint()
            scanAndOpen()
        }
        Box(Modifier.fillMaxWidth().heightIn(min = 164.dp).clip(RoundedCornerShape(25.dp))
            .background(Color(0xFF0B102E)).clickable(role = Role.Button, onClick = { Analytics.tap("home", "print_file"); printFile() }),
            contentAlignment = Alignment.CenterStart) {
            if (!largeText) {
                StudioArtwork(R.drawable.product_print_studio, Modifier.matchParentSize())
                Box(Modifier.matchParentSize().background(Brush.horizontalGradient(colorStops = arrayOf(
                    0f to Color(0xD90B102E), .41f to Color(0xC70B102E), .72f to Color.Transparent))))
            }
            Column(Modifier.fillMaxWidth(if (largeText) 1f else .59f).padding(17.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Print a file", color = Color.White, fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.headlineSmall)
                Text("Choose a document and preview the pages.", color = Color(0xFFE4EAFF), style = MaterialTheme.typography.bodyMedium)
                Box(Modifier.size(36.dp).background(Color(0xFFE7EDFF), CircleShape),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(20.dp), tint = Color(0xFF272A88))
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("Quick tools")
                TextButton(onClick = { model.push(Route.Sources(SourceMode.PRINT)) }) { Text("More print options") }
            }
            val editIcon = ImageVector.vectorResource(R.drawable.edit_document)
            val shortcuts = listOf(PdfTool.FILL, PdfTool.EDIT)
            if (largeText) {
                if (!startFirst) scanAndOpen()
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuickAction("Scan document", scanIcon, ActionTone.MINT, Modifier.weight(1f), scanDocument)
                    QuickAction("Open file", Icons.Rounded.FolderOpen, ActionTone.APRICOT, Modifier.weight(1f), openFile)
                }
            }
            if (largeText) {
                shortcuts.forEach { tool ->
                    ActionRow(tool.mode.title, tool.summary, if (tool == PdfTool.EDIT) editIcon else tool.icon, tone = tool.tone) { Analytics.tap("home", tool.name.lowercase()); model.chooseTool(tool.mode) }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    shortcuts.forEach { tool ->
                        QuickAction(tool.mode.title, if (tool == PdfTool.EDIT) editIcon else tool.icon, tool.tone, Modifier.weight(1f)) { Analytics.tap("home", tool.name.lowercase()); model.chooseTool(tool.mode) }
                    }
                }
            }
        }
        if (!startFirst) Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("Recent files")
                if (model.recent.isNotEmpty()) TextButton(onClick = seeAll) { Text("See all") }
            }
            if (model.recent.isEmpty()) StartHint()
            else model.recent.forEach { item -> FileRow(item, changes = model.libraryState.placement(item.id).changeLabel, previewEngine = model.engine, onOpen = { model.open(item) }) }
        }
    }
}

@Composable
private fun StartHint() = EmptyCard("No recent files", "Scan a document or open a file to get started.")

@Composable
private fun QuickAction(label: String, icon: ImageVector, tone: ActionTone, modifier: Modifier, action: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    val colors = tone.colors()
    Row(modifier.clip(shape).background(colors.container)
        .clickable(role = Role.Button, onClick = action).heightIn(min = 62.dp).padding(horizontal = 13.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(24.dp), tint = colors.ink)
        Text(label, fontWeight = FontWeight.Bold)
    }
}

private val filePreviewDispatcher = kotlinx.coroutines.Dispatchers.IO.limitedParallelism(2)

@Composable
fun FileRow(item: LibraryFile, onOpen: () -> Unit, favorite: Boolean = false, selected: Boolean? = null,
            detail: String? = null, changes: String? = null, previewEngine: PdfEngine? = null, menu: (@Composable (() -> Unit) -> Unit)? = null) {
    var expanded by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(15.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surface)
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
        verticalAlignment = Alignment.CenterVertically) {
        val activate = if (selected == null) Modifier.clickable(role = Role.Button, onClick = onOpen)
            else Modifier.toggleable(selected, role = Role.Checkbox, onValueChange = { onOpen() })
        Row(Modifier.weight(1f).then(activate).padding(11.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (selected != null) Checkbox(checked = selected, onCheckedChange = null)
            val thumbnail = if (previewEngine != null && item.kind == FileKind.PDF) {
                key(item.file, item.file.lastModified(), item.file.length()) {
                    loadPreview(item.file, dispatcher = filePreviewDispatcher) {
                        previewEngine.firstPageThumbnail(item.file)
                    }.image
                }
            } else null
            Box(if (previewEngine != null && item.kind == FileKind.PDF) Modifier.size(40.dp, 48.dp) else Modifier.size(37.dp), contentAlignment = Alignment.Center) {
                if (thumbnail != null) {
                    Image(thumbnail.asImageBitmap(), null, Modifier.fillMaxSize()
                        .clip(RoundedCornerShape(4.dp)).background(Color.White)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp)))
                } else {
                    IconBox(if (item.kind == FileKind.IMAGE) Icons.Rounded.Image else Icons.Rounded.Description, 37.dp,
                        when (item.kind) { FileKind.PDF -> ActionTone.ROSE; FileKind.IMAGE -> ActionTone.MINT; FileKind.EDITABLE -> ActionTone.INDIGO })
                }
            }
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val date = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM)
                    .format(java.util.Date(item.file.lastModified()))
                val format = ExportFormat.forFile(item.file)?.extension?.uppercase() ?: item.kind.label
                Text(listOfNotNull(format, changes, detail ?: date).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (favorite) Icon(Icons.Rounded.Star, "Favorite", modifier = Modifier.padding(end = 5.dp).size(18.dp),
            tint = MaterialTheme.colorScheme.primary)
        if (menu != null) Box {
            IconButton(onClick = { expanded = true }) { Icon(Icons.Rounded.MoreVert, "Actions for " + item.title) }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                menu { expanded = false }
            }
        }
    }
}

@Composable
fun SectionLabel(label: String) {
    Text(label, Modifier.semantics { heading() }, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
}

@Composable
fun EmptyCard(title: String, description: String) {
    val shape = RoundedCornerShape(17.dp)
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, shape)
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(title, fontWeight = FontWeight.SemiBold)
        Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun FlowColumn(body: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 13.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) { body() }
}

private val Tab.icon get() = when (this) {
    Tab.HOME -> Icons.Rounded.Home
    Tab.FILES -> Icons.Rounded.Folder
    Tab.TOOLS -> Icons.Rounded.Apps
}
