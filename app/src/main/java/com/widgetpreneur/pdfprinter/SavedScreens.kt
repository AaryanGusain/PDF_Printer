package com.widgetpreneur.pdfprinter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import android.util.Log
import androidx.compose.ui.geometry.Offset
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.util.IdentityHashMap
import java.util.UUID
import java.util.WeakHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * What was on screen in one window: the tab behind the open screens, and the screens with the unfinished work on them.
 * Screens that were set aside wait for a plan and are not on screen.
 */
internal class SavedScreens(val tab: Tab, val folder: String?, val filesOnly: Boolean, val routes: List<Route>, val setAside: List<Route>,
                            /** What people still have to be told, for example that some work was not finished. */
                            val message: String? = null)

/** The rest of the open screens once a protected PDF is unlocked again. Only this phone’s secure storage can read it. */
internal class SealedScreens(val content: String, val unsaved: Boolean, val files: List<File>)

/**
 * Android removes apps from memory while they are in the background. Every window writes its open screens here before that
 * can happen, and reads them back when it returns.
 *
 * Passwords are never written. A PDF that was opened with one asks for it again, and the work on it is stored encrypted,
 * because form entries and comments repeat what the PDF says.
 */
internal class ScreenStore(context: Context, private val engine: PdfEngine) {
    private val root = File(context.filesDir, "screens")
    private val encoded = WeakHashMap<Bitmap, String>()

    private fun stored(window: String) = AtomicFile(File(root, "$window.json"))

    fun save(window: String, screens: SavedScreens) {
        val pictures = JSONArray()
        val routes = write(screens.routes, pictures)
        val setAside = write(screens.setAside, pictures)
        val content = json("version" to VERSION, "tab" to screens.tab.name, "folder" to screens.folder, "filesOnly" to screens.filesOnly,
            "routes" to routes, "setAside" to setAside, "message" to screens.message, "pictures" to pictures,
            "files" to (screens.routes + screens.setAside).flatMap { it.workingFiles() }.map { it.path }.toJson())
        if (!root.isDirectory && !root.mkdirs()) throw IOException("Couldn’t open local storage.")
        val file = stored(window)
        val output = file.startWrite()
        try {
            output.write(content.toString().toByteArray())
            file.finishWrite(output)
        } catch (failure: IOException) {
            file.failWrite(output)
            throw failure
        }
    }

    fun load(window: String): SavedScreens? {
        val content = read(stored(window)) ?: return null
        return try {
            val reader = ScreenReader(content.getJSONArray("pictures"))
            SavedScreens(Tab.valueOf(content.getString("tab")), content.text("folder"), content.getBoolean("filesOnly"),
                reader.routes(content.getJSONArray("routes")), content.optJSONArray("setAside")?.let(reader::routes).orEmpty(),
                content.text("message"))
        } catch (_: JSONException) { null } // Written by another version of the app.
        catch (_: IllegalArgumentException) { null }
    }

    /** The screens behind an unlocked PDF, with what the password just entered allows. */
    fun open(sealed: SealedScreens, access: PdfAccess): List<Route> = try {
        val content = JSONObject(ScreenSeal.open(sealed.content))
        ScreenReader(content.getJSONArray("pictures"), access).routes(content.getJSONArray("routes"))
    } catch (_: GeneralSecurityException) { emptyList() } // The phone’s secure storage was reset.

    fun forget(window: String) = stored(window).delete()

    /** Files that a window which is not open right now needs again. Windows that nobody returned to are given up after a week. */
    fun reservedFiles(): Set<File> {
        val cutoff = System.currentTimeMillis() - 7 * 24 * 60 * 60 * 1000L
        return root.listFiles().orEmpty().filter { it.extension == "json" }.flatMapTo(hashSetOf()) { file ->
            if (file.lastModified() < cutoff) {
                file.delete()
                emptyList()
            } else read(AtomicFile(file))?.optJSONArray("files")?.strings().orEmpty().map(::File)
        }
    }

    private fun read(file: AtomicFile): JSONObject? = try {
        JSONObject(String(file.readFully())).takeIf { it.optInt("version") == VERSION }
    } catch (_: IOException) { null }
    catch (_: JSONException) { null }

    private fun write(routes: List<Route>, pictures: JSONArray): JSONArray {
        val writer = ScreenWriter(pictures, encoded)
        val result = JSONArray()
        for ((index, route) in routes.withIndex()) {
            val locked = route.pdf?.takeIf { !engine.passwordFor(it).isNullOrEmpty() }
            if (locked == null) {
                writer.route(route)?.let(result::put)
                continue
            }
            val covered = routes.drop(index)
            val hidden = JSONArray()
            val inside = ScreenWriter(hidden, encoded)
            val content = json("routes" to covered.mapNotNull(inside::route).toJson(), "pictures" to hidden)
            val item = LibraryFile(checkNotNull(locked.parentFile).name, locked, FileKind.PDF)
            writer.route(Route.UnlockPdf(item, if (route is Route.PreparePrint) SourceMode.PRINT else SourceMode.OPEN).apply {
                sealed = seal(content)?.let { SealedScreens(it, covered.any { it.unsaved }, covered.flatMap { it.workingFiles() }) }
            })?.let(result::put)
            break
        }
        return result
    }

    /** Null on a phone whose secure storage doesn’t work. The work on a protected PDF is then not stored at all. */
    private fun seal(content: JSONObject): String? = try {
        ScreenSeal.close(content.toString())
    } catch (failure: GeneralSecurityException) {
        Log.w("PDFPrinter", "Secure storage is unavailable", failure)
        null
    } catch (failure: ProviderException) {
        Log.w("PDFPrinter", "Secure storage is unavailable", failure)
        null
    }

    private companion object { const val VERSION = 1 }
}

/** The PDF a screen shows or works on. */
internal val Route.pdf: File? get() = when (this) {
    is Route.Detail -> document.file
    is Route.Edit -> document.file
    is Route.ProtectPdf -> document.file
    is Route.RedactPdf -> document.file
    is Route.ContentEdit -> document.file
    is Route.Fill -> document.file
    is Route.Markup -> document.file
    is Route.Find -> document.file
    is Route.Extract -> document.file
    is Route.Compress -> document.file
    is Route.EditableFormats -> document.file
    is Route.PreparePrint -> setup.sources.firstOrNull()?.takeIf { setup.protectedInput }
    else -> null
}

/** Copies that belong to an open screen and to nothing else. */
internal fun Route.workingFiles(): List<File> = when (this) {
    is Route.Detail -> if (document.id == null) listOfNotNull(document.file.parentFile) else emptyList()
    is Route.ImageOrder -> draft.staged.toList()
    is Route.Merge -> draft.staged.toList()
    is Route.Markup -> listOfNotNull(session.scratch)
    is Route.ContentEdit -> listOf(session.scratch)
    is Route.PreparePrint -> listOfNotNull(setup.scratch) + setup.packet?.staged.orEmpty()
    is Route.UnlockPdf -> sealed?.files.orEmpty()
    else -> emptyList()
}

/** Encrypts with a key that stays in the phone’s secure storage. */
private object ScreenSeal {
    private const val STORE = "AndroidKeyStore"
    private const val NAME = "unfinished-work"
    private const val METHOD = "AES/GCM/NoPadding"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(NAME, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply {
            init(KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    fun close(text: String): String {
        val cipher = Cipher.getInstance(METHOD).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return cipher.iv.base64() + "." + cipher.doFinal(text.toByteArray()).base64()
    }

    fun open(text: String): String {
        val (start, content) = text.split('.').map { Base64.decode(it, Base64.NO_WRAP) }
        val cipher = Cipher.getInstance(METHOD).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, start)) }
        return String(cipher.doFinal(content))
    }
}

/** Writes screens as JSON. A picture is stored once, however often it was placed. */
private class ScreenWriter(private val pictures: JSONArray, private val encoded: MutableMap<Bitmap, String>) {
    private val numbers = IdentityHashMap<Bitmap, Int>()

    fun route(route: Route): JSONObject? = when (route) {
        is Route.Sources -> screen("sources", "mode" to route.mode.name, "folder" to route.destinationFolder)
        is Route.SavedSource -> screen("savedSource", "mode" to route.mode.name)
        is Route.ImageOrder -> route.draft.let { draft ->
            screen("images", "mode" to draft.mode.name, "share" to draft.shareId, "name" to draft.name, "paper" to draft.options.paper.name, "usual" to draft.paper.name,
                "margin" to draft.options.margin.name, "quality" to draft.options.quality.name, "staged" to draft.staged.paths(),
                "first" to draft.inputs.map(::input).toJson(), "images" to draft.images.map(::input).toJson())
        }
        is Route.Merge -> screen("merge", "share" to route.draft.shareId, "staged" to route.draft.staged.paths(),
            "first" to route.draft.initial.paths(), "files" to route.draft.files.paths())
        is Route.Extract -> screen("extract", "document" to document(route.document))
        is Route.Compress -> screen("compress", "document" to document(route.document), "level" to route.choice.level.name,
            "limit" to route.choice.limit?.name, "tried" to route.choice.tried?.name)
        is Route.Detail -> screen("detail", "document" to document(route.document), "page" to route.reader.page, "saved" to route.saved?.name,
            "before" to route.reduction?.before, "after" to route.reduction?.after, "notes" to route.officeNotes.toJson())
        is Route.Edit -> edit(route)
        is Route.UnlockPdf -> screen("unlock", "item" to item(route.item), "mode" to route.mode.name, "owner" to route.owner,
            "sealed" to route.sealed?.content, "unsaved" to route.sealed?.unsaved, "staged" to route.sealed?.files?.paths())
        is Route.ProtectPdf -> screen("protect", "document" to document(route.document))
        is Route.RedactPdf -> screen("redact", "document" to document(route.document), "page" to route.session.page,
            "boxes" to route.session.boxes.map { (page, box) -> region(box).put("page", page) }.toJson())
        is Route.ContentEdit -> content(route)
        is Route.Fill -> fill(route)
        is Route.Markup -> markup(route)
        is Route.Find -> screen("find", "document" to document(route.document), "query" to route.session.query,
            "selected" to route.session.selected)
        is Route.EditableFormats -> screen("formats", "document" to document(route.document))
        is Route.EditableResult -> screen("editable", "item" to item(route.item), "recognized" to route.recognizedPages,
            "mode" to route.sourceMode.name, "saved" to route.saved?.name, "made" to route.made)
        is Route.Exported -> screen("exported", "files" to route.files.map(::item).toJson())
        is Route.PreparePrint -> print(route.setup)
        is Route.CreateTextPdf -> route.draft.let {
            screen("text", "saved" to it.saved, "text" to it.text, "name" to it.name, "paper" to it.paper.name,
                "print" to it.print, "labels" to it.labels, "made" to it.made?.let(::item), "madeAs" to it.madeAs)
        }
        is Route.WebPrint -> screen("web", "address" to route.session.address, "page" to route.session.page)
        Route.Scan -> screen("scan")
        Route.Printer -> screen("printer")
        Route.NetworkDevices -> screen("devices")
        Route.PrintHistory -> screen("printHistory")
        Route.ConversionHistory -> screen("conversionHistory")
        // Shows what a printer reported a moment ago. The list of devices behind it asks the printer again.
        is Route.NetworkDevice -> null
    }

    private fun screen(type: String, vararg values: Pair<String, Any?>) = json("type" to type, *values)

    private fun document(document: OpenDocument) = json("path" to document.file.path, "kind" to document.kind.name, "pages" to document.pages,
        "id" to document.id, "signed" to document.signed, "access" to document.security?.let {
            json("pages" to it.pages, "protected" to it.protected, "owner" to it.owner, "print" to it.canPrint,
                "rights" to it.rights.map { right -> right.name }.toJson(), "signed" to it.signed)
        })

    private fun item(item: LibraryFile) = json("id" to item.id, "path" to item.file.path, "kind" to item.kind.name)
    private fun input(image: ImageInput) = json("path" to image.file.path, "title" to image.title)
    private fun point(point: PagePoint) = json("x" to point.x, "y" to point.y)
    private fun region(box: PageRegion) = json("left" to box.left, "top" to box.top, "right" to box.right, "bottom" to box.bottom)

    private fun picture(image: Bitmap?): Int? = image?.let {
        numbers.getOrPut(it) {
            pictures.put(encoded.getOrPut(it) {
                ByteArrayOutputStream().also { bytes -> it.compress(Bitmap.CompressFormat.PNG, 100, bytes) }.toByteArray().base64()
            })
            pictures.length() - 1
        }
    }

    private fun mark(mark: FillMark) = json("page" to mark.page, "x" to mark.x, "y" to mark.y, "width" to mark.width,
        "picture" to picture(mark.image), "label" to mark.label, "text" to mark.text)

    private fun signature(draft: SignatureDraft) = json("mode" to draft.mode.name, "typed" to draft.typed, "reuse" to draft.reuse,
        "picture" to picture(draft.selected), "crop" to region(draft.crop), "keepPaper" to draft.keepPaper,
        "strokes" to draft.strokes.map { line -> line.map { json("x" to it.x, "y" to it.y) }.toJson() }.toJson())

    private fun fill(route: Route.Fill): JSONObject = route.session.let { form ->
        screen("fill", "document" to document(route.document), "canPlace" to form.canPlaceMarks, "lock" to form.lock, "page" to form.page,
            "fields" to form.fields.map { field ->
                json("name" to field.name, "label" to field.label, "value" to field.value, "check" to field.check, "length" to field.maxLength,
                    "multiline" to field.multiline, "options" to field.options.map { listOf(it.first, it.second).toJson() }.toJson(),
                    "boxes" to field.boxes.map { json("page" to it.page, "place" to region(it.place), "option" to it.option) }.toJson())
            }.toJson(),
            "values" to JSONObject(form.values), "entries" to JSONObject(form.entries), "typed" to form.typed, "dialog" to form.dialog?.name,
            "editing" to form.editing, "signature" to signature(form.signature), "marks" to form.marks.map(::mark).toJson(),
            "pending" to form.pending?.let { json("picture" to picture(it.bitmap), "label" to it.label, "width" to it.width, "text" to it.text) })
    }

    private fun note(note: PdfNote) = json("id" to note.id, "text" to note.text, "left" to note.left, "bottom" to note.bottom,
        "width" to note.width, "height" to note.height, "angle" to note.angle, "style" to style(note.style))

    private fun style(style: TextBoxStyle) = json("size" to style.size, "ink" to style.ink.name, "fill" to style.fill.name)

    private fun page(page: EditablePage) = json("source" to page.source, "rotation" to page.rotation, "originalRotation" to page.originalRotation,
        "width" to page.width, "height" to page.height, "cropX" to page.cropX, "cropY" to page.cropY, "notes" to page.notes.map(::note).toJson())

    private fun edit(route: Route.Edit): JSONObject = route.session.let { editor ->
        screen("edit", "document" to document(route.document), "canAnnotate" to editor.canAnnotate, "canOrganize" to editor.canOrganize,
            "initial" to editor.initial.map(::page).toJson(), "pages" to editor.pages.map(::page).toJson(),
            "selected" to editor.selectedSource,
            "removed" to editor.removed.map { json("index" to it.index, "page" to page(it.page)) }.toJson(), "style" to style(editor.style),
            "typing" to editor.dialog?.let { json("text" to it.text, "note" to it.subject?.let(::note)) },
            "placing" to editor.placement?.let { json("text" to it.text, "note" to it.existing?.let(::note)) })
    }

    private fun mark(mark: PdfMarkup): JSONObject = when (mark) {
        is PdfMarkup.Highlight -> json("type" to "highlight", "regions" to mark.regions.map(::region).toJson(), "color" to mark.color.name)
        is PdfMarkup.Ink -> json("type" to "ink", "points" to mark.points.map(::point).toJson(), "color" to mark.color.name)
        is PdfMarkup.Comment -> json("type" to "comment", "anchor" to point(mark.anchor), "text" to mark.text)
    }.put("page", mark.page).put("id", mark.id)

    /** Undo keeps a list of marks for every step. Each mark is written once and the steps refer to it. */
    private fun markup(route: Route.Markup): JSONObject = route.session.let { session ->
        val history = session.history
        val all = (history.undo + history.redo + listOf(history.initial, history.marks)).flatten().distinct()
        val numbers = all.withIndex().associate { it.value to it.index }
        fun step(marks: List<PdfMarkup>) = marks.map(numbers::getValue).toJson()
        screen("markup", "document" to document(route.document), "base" to session.base.path, "scratch" to session.scratch?.path,
            "page" to session.page, "all" to all.map(::mark).toJson(), "initial" to step(history.initial), "marks" to step(history.marks),
            "undo" to history.undo.map(::step).toJson(), "redo" to history.redo.map(::step).toJson(),
            "comment" to session.editing?.let { json("mark" to mark(it.subject), "text" to it.text) })
    }

    private fun content(route: Route.ContentEdit): JSONObject = route.session.let { session ->
        screen("content", "document" to document(route.document), "scratch" to session.scratch.path, "page" to session.page,
            "changes" to session.changes.map { (place, change) ->
                json("place" to contentPlace(place), "text" to (change as? ContentChange.Text)?.value,
                    "image" to (change as? ContentChange.ReplaceImage)?.image?.path)
            }.toJson(),
            "typing" to session.editing?.let { json("item" to contentItem(it.subject), "text" to it.text) },
            "picking" to session.pickingImage?.let(::contentItem))
    }

    private fun contentPlace(place: ContentLocation) = json("page" to place.page, "operator" to place.operator, "group" to place.group.toJson())

    private fun contentItem(item: PdfContentItem) = json("place" to contentPlace(item.location),
        "bounds" to region(item.bounds), "text" to (item as? PdfContentItem.Text)?.text)

    private fun print(setup: PrintSetup): JSONObject {
        fun page(page: PrintPacketPage) = json("path" to page.file.path, "page" to page.sourcePage, "id" to page.id.toString(),
            "signature" to page.signature?.let(::mark))
        val options = setup.options
        fun photo(photo: PrintPhoto) = json("path" to photo.file.path, "crop" to region(photo.settings.crop), "angle" to photo.settings.angle,
            "tone" to photo.settings.tone.name, "brightness" to photo.settings.brightness)
        return screen("print", "sources" to setup.sources.paths(), "pages" to setup.pages, "title" to setup.title, "range" to setup.range,
            "scratch" to setup.scratch?.path, "protected" to setup.protectedInput, "paper" to options.paper?.name,
            "orientation" to options.orientation.name, "fit" to options.fit.name, "perSheet" to options.perSheet, "margin" to options.margin.name,
            "photos" to setup.photoList.map(::photo).toJson(),
            "packet" to setup.packet?.let { packet ->
                json("saved" to packet.savedPages.map(::page).toJson(), "pages" to packet.pages.map(::page).toJson(),
                    "staged" to packet.staged.paths(), "pending" to picture(packet.pendingSignature),
                    "signature" to packet.signatureDraft?.let(::signature))
            })
    }
}

/** Reads what [ScreenWriter] wrote. [access] replaces the stored rights when a password was just entered. */
private class ScreenReader(pictures: JSONArray, private val access: PdfAccess? = null) {
    private val pictures by lazy {
        pictures.strings().map { text ->
            val bytes = Base64.decode(text, Base64.NO_WRAP)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw JSONException("A picture can’t be read.")
        }
    }

    /** Screens lie on top of each other. If the file of one is gone, the ones above it have nothing to show either. */
    fun routes(stored: JSONArray): List<Route> = stored.objects().map(::route).takeWhile { it != null }.filterNotNull()

    private fun route(value: JSONObject): Route? = when (val type = value.getString("type")) {
        "sources" -> Route.Sources(SourceMode.valueOf(value.getString("mode")), value.text("folder"))
        "savedSource" -> Route.SavedSource(SourceMode.valueOf(value.getString("mode")))
        "images" -> Route.ImageOrder(ImagePdfDraft(value.inputs("first"), SourceMode.valueOf(value.getString("mode")), value.text("share"), null,
            value.inputs("images"), PdfPaper.valueOf(value.getString("usual"))).apply {
                staged += value.files("staged")
                name = value.getString("name")
                options = ImagePdfOptions(PdfPaper.valueOf(value.getString("paper")), PdfMargin.valueOf(value.getString("margin")),
                    ImagePdfQuality.valueOf(value.getString("quality")))
            })
        "merge" -> Route.Merge(PdfMergeDraft(value.text("share"), value.files("first"), value.files("files").filter(File::isFile)).apply {
            staged += value.files("staged")
        })
        "extract" -> document(value)?.let { Route.Extract(it) }
        "compress" -> document(value)?.let { document ->
            Route.Compress(document, CompressionChoice(PdfCompression.valueOf(value.getString("level")),
                value.text("limit")?.let(CompressionLimit::valueOf), value.text("tried")?.let(PdfCompression::valueOf)))
        }
        "detail" -> document(value)?.let { document ->
            val reduction = if (value.has("before")) PdfSizeReduction(value.getLong("before"), value.getLong("after")) else null
            Route.Detail(document, reduction, value.getJSONArray("notes").strings(),
                PdfReaderState(value.getInt("page").coerceIn(0, (document.pages - 1).coerceAtLeast(0))), value.text("saved")?.let(SavedFile::valueOf))
        }
        "edit" -> document(value)?.let { Route.Edit(it, editor(value)) }
        "unlock" -> item(value.getJSONObject("item"))?.let { item ->
            Route.UnlockPdf(item, SourceMode.valueOf(value.getString("mode")), value.getBoolean("owner")).apply {
                sealed = value.text("sealed")?.let { SealedScreens(it, value.getBoolean("unsaved"), value.files("staged")) }
            }
        }
        "protect" -> document(value)?.let { Route.ProtectPdf(it) }
        "redact" -> document(value)?.let { document ->
            Route.RedactPdf(document, RedactionSession().apply {
                value.getJSONArray("boxes").objects().forEach { add(it.getInt("page"), region(it)) }
                page = value.getInt("page")
            })
        }
        "content" -> document(value)?.let { Route.ContentEdit(it, content(value)) }
        "fill" -> document(value)?.let { Route.Fill(it, fill(value)) }
        "markup" -> document(value)?.let { document -> markup(value)?.let { Route.Markup(document, it) } }
        "find" -> document(value)?.let { document ->
            Route.Find(document, PdfFindSession().apply { query = value.getString("query"); selected = value.getInt("selected") })
        }
        "formats" -> document(value)?.let { Route.EditableFormats(it) }
        "editable" -> item(value.getJSONObject("item"))?.let {
            Route.EditableResult(it, if (value.has("recognized")) value.getInt("recognized") else null, SourceMode.valueOf(value.getString("mode")),
                value.text("saved")?.let(SavedFile::valueOf), value.optBoolean("made"))
        }
        "exported" -> Route.Exported(value.getJSONArray("files").objects().mapNotNull(::item))
        "print" -> print(value)
        "text" -> Route.CreateTextPdf(TextPdfDraft(value.getString("saved"), value.getString("name"), value.getBoolean("print"),
            value.getBoolean("labels")).apply {
                text = value.getString("text")
                paper = PdfPaper.valueOf(value.getString("paper"))
                made = value.optJSONObject("made")?.let(::item)
                madeAs = value.text("madeAs")
            })
        "web" -> Route.WebPrint(WebPrintSession(value.getString("address")).apply { page = value.text("page") })
        "scan" -> Route.Scan
        "printer" -> Route.Printer
        "devices" -> Route.NetworkDevices
        "printHistory" -> Route.PrintHistory
        "conversionHistory" -> Route.ConversionHistory
        else -> throw JSONException("Unknown screen $type")
    }

    private fun document(value: JSONObject): OpenDocument? = value.getJSONObject("document").let { stored ->
        val file = File(stored.getString("path")).takeIf(File::isFile) ?: return null
        val rights = stored.optJSONObject("access")?.let {
            access ?: PdfAccess(it.getInt("pages"), it.getBoolean("protected"), it.getBoolean("owner"), it.getBoolean("print"),
                it.getJSONArray("rights").strings().map(PdfRight::valueOf).toSet(), it.getBoolean("signed"))
        }
        OpenDocument(file, FileKind.valueOf(stored.getString("kind")), stored.getInt("pages"), stored.text("id"), rights, stored.getBoolean("signed"))
    }

    private fun item(value: JSONObject): LibraryFile? = File(value.getString("path")).takeIf(File::isFile)
        ?.let { LibraryFile(value.getString("id"), it, FileKind.valueOf(value.getString("kind"))) }

    private fun JSONObject.inputs(name: String) = getJSONArray(name).objects()
        .map { ImageInput(File(it.getString("path")), it.getString("title")) }.filter { it.file.isFile }

    private fun point(value: JSONObject) = PagePoint(value.float("x"), value.float("y"))
    private fun region(value: JSONObject) = PageRegion(value.float("left"), value.float("top"), value.float("right"), value.float("bottom"))
    private fun picture(value: JSONObject): Bitmap? = if (value.has("picture")) pictures[value.getInt("picture")] else null

    private fun mark(value: JSONObject) = FillMark(value.getInt("page"), value.float("x"), value.float("y"), value.float("width"),
        checkNotNull(picture(value)), value.getString("label"), value.text("text"))

    private fun signature(value: JSONObject) = SignatureDraft().apply {
        mode = SignatureMode.valueOf(value.getString("mode"))
        typed = value.getString("typed")
        reuse = value.getBoolean("reuse")
        selected = picture(value)
        crop = region(value.getJSONObject("crop"))
        keepPaper = value.getBoolean("keepPaper")
        strokes = value.getJSONArray("strokes").arrays().map { line -> line.objects().map { Offset(it.float("x"), it.float("y")) } }
    }

    private fun fill(value: JSONObject): FillSession {
        val fields = value.getJSONArray("fields").objects().map { field ->
            FillField(field.getString("name"), field.getString("label"), field.getString("value"), field.getBoolean("check"),
                field.getJSONArray("options").arrays().map { it.getString(0) to it.getString(1) }, field.getInt("length"),
                field.getBoolean("multiline"), field.getJSONArray("boxes").objects().map {
                    FieldBox(it.getInt("page"), region(it.getJSONObject("place")), it.text("option"))
                })
        }
        return FillSession(fields, value.getBoolean("canPlace")).apply {
            page = value.getInt("page")
            lock = value.optBoolean("lock")
            values = value.getJSONObject("values").toMap()
            entries = value.getJSONObject("entries").toMap()
            typed = value.getString("typed")
            dialog = value.text("dialog")?.let(FillDialog::valueOf)
            editing = value.text("editing")
            signature = signature(value.getJSONObject("signature"))
            marks = value.getJSONArray("marks").objects().map(::mark)
            pending = value.optJSONObject("pending")?.let { PendingMark(checkNotNull(picture(it)), it.getString("label"), it.float("width"), it.text("text")) }
        }
    }

    private fun note(value: JSONObject) = PdfNote(value.getString("id"), value.getString("text"), value.float("left"), value.float("bottom"),
        value.float("width"), value.float("height"), value.getInt("angle"), style(value.getJSONObject("style")))

    private fun style(value: JSONObject) = TextBoxStyle(value.float("size"), TextInk.valueOf(value.getString("ink")), TextFill.valueOf(value.getString("fill")))

    private fun page(value: JSONObject) = EditablePage(value.getInt("source"), value.getInt("rotation"), value.getInt("originalRotation"),
        value.float("width"), value.float("height"), value.float("cropX"), value.float("cropY"), value.getJSONArray("notes").objects().map(::note))

    private fun JSONObject.pages(name: String) = getJSONArray(name).objects().map(::page)

    private fun editor(value: JSONObject) = EditorState(EditSource(value.pages("initial"), value.getBoolean("canAnnotate"),
        value.getBoolean("canOrganize"))).apply {
            pages = value.pages("pages")
            selectedSource = value.getInt("selected")
            removed = value.getJSONArray("removed").objects().map { RemovedPage(it.getInt("index"), page(it.getJSONObject("page"))) }
            style = style(value.getJSONObject("style"))
            dialog = value.optJSONObject("typing")?.let { Draft(it.optJSONObject("note")?.let(::note), it.getString("text")) }
            placement = value.optJSONObject("placing")?.let { Placement(it.getString("text"), it.optJSONObject("note")?.let(::note)) }
        }

    private fun markupMark(value: JSONObject): PdfMarkup {
        val page = value.getInt("page")
        val id = value.getString("id")
        return when (value.getString("type")) {
            "highlight" -> PdfMarkup.Highlight(page, value.getJSONArray("regions").objects().map(::region), MarkupColor.valueOf(value.getString("color")), id)
            "ink" -> PdfMarkup.Ink(page, value.getJSONArray("points").objects().map(::point), MarkupColor.valueOf(value.getString("color")), id)
            else -> PdfMarkup.Comment(page, point(value.getJSONObject("anchor")), value.getString("text"), id)
        }
    }

    private fun markup(value: JSONObject): MarkupSession? {
        val base = File(value.getString("base")).takeIf(File::isFile) ?: return null
        val all = value.getJSONArray("all").objects().map(::markupMark)
        fun JSONArray.step() = (0 until length()).map { all[getInt(it)] }
        val history = MarkupHistory(value.getJSONArray("initial").step(), value.getJSONArray("undo").arrays().map { it.step() },
            value.getJSONArray("marks").step(), value.getJSONArray("redo").arrays().map { it.step() })
        return MarkupSession(history, base, value.text("scratch")?.let(::File)).apply {
            page = value.getInt("page")
            editing = value.optJSONObject("comment")?.let { Draft(markupMark(it.getJSONObject("mark")) as PdfMarkup.Comment, it.getString("text")) }
        }
    }

    private fun content(value: JSONObject) = PdfContentSession(File(value.getString("scratch"))).apply {
        page = value.getInt("page")
        for (change in value.getJSONArray("changes").objects()) set(contentPlace(change.getJSONObject("place")), when {
            change.has("text") -> ContentChange.Text(change.getString("text"))
            change.has("image") -> ContentChange.ReplaceImage(File(change.getString("image")))
            else -> ContentChange.RemoveImage
        })
        editing = value.optJSONObject("typing")?.let { Draft(contentItem(it.getJSONObject("item")), it.getString("text")) }
        pickingImage = value.optJSONObject("picking")?.let { contentItem(it) as PdfContentItem.Image }
    }

    private fun contentPlace(value: JSONObject) = value.getJSONArray("group").let { group ->
        ContentLocation(value.getInt("page"), value.getInt("operator"), (0 until group.length()).map(group::getInt))
    }

    private fun contentItem(value: JSONObject): PdfContentItem {
        val location = contentPlace(value.getJSONObject("place"))
        val bounds = region(value.getJSONObject("bounds"))
        return value.text("text")?.let { PdfContentItem.Text(location, bounds, it) } ?: PdfContentItem.Image(location, bounds)
    }

    private fun print(value: JSONObject): Route.PreparePrint? {
        val sources = value.files("sources")
        if (sources.any { !it.isFile }) return null
        fun JSONObject.packetPages(name: String) = getJSONArray(name).objects().map {
            PrintPacketPage(File(it.getString("path")), it.getInt("page"), UUID.fromString(it.getString("id")), it.optJSONObject("signature")?.let(::mark))
        }.filter { it.file.isFile }
        return Route.PreparePrint(PrintSetup(sources, value.getInt("pages"), value.getString("title"), value.text("scratch")?.let(::File),
            value.getBoolean("protected")).apply {
                range = value.getString("range")
                options = PrintLayout(value.text("paper")?.let(PdfPaper::valueOf), PrintRotation.valueOf(value.getString("orientation")),
                    PrintFit.valueOf(value.getString("fit")), value.getInt("perSheet"), PdfMargin.valueOf(value.getString("margin")))
                photoList = value.getJSONArray("photos").objects().map {
                    PrintPhoto(File(it.getString("path")), PhotoPrintSettings(region(it.getJSONObject("crop")), it.float("angle"),
                        PhotoTone.valueOf(it.getString("tone")), it.float("brightness")))
                }
                packet = value.optJSONObject("packet")?.let { stored ->
                    PrintPacket(stored.packetPages("saved"), stored.packetPages("pages")).apply {
                        staged += stored.files("staged")
                        pendingSignature = if (stored.has("pending")) pictures[stored.getInt("pending")] else null
                        signatureDraft = stored.optJSONObject("signature")?.let(::signature)
                    }
                }
            })
    }
}

private fun json(vararg values: Pair<String, Any?>) = JSONObject().apply {
    for ((name, value) in values) put(name, if (value is Float) value.toDouble() else value)
}
private fun Collection<Any>.toJson() = JSONArray(this)
private fun Collection<File>.paths() = map { it.path }.toJson()
private fun ByteArray.base64(): String = Base64.encodeToString(this, Base64.NO_WRAP)
private fun JSONObject.text(name: String): String? = if (has(name)) getString(name) else null
private fun JSONObject.float(name: String): Float = getDouble(name).toFloat()
private fun JSONObject.files(name: String): List<File> = getJSONArray(name).strings().map(::File)
private fun JSONObject.toMap(): Map<String, String> = keys().asSequence().associateWith(::getString)
private fun JSONArray.strings(): List<String> = (0 until length()).map(::getString)
private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map(::getJSONObject)
private fun JSONArray.arrays(): List<JSONArray> = (0 until length()).map(::getJSONArray)
