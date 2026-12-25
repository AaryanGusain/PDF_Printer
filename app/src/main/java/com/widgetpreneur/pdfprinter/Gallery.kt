package com.widgetpreneur.pdfprinter

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.File
import kotlin.coroutines.coroutineContext

/** Copies pictures into an [album] of the gallery. It shows them once all are there. If one can’t be saved, none is. */
@RequiresApi(Build.VERSION_CODES.Q)
internal suspend fun ContentResolver.saveToGallery(pictures: List<File>, album: String, progress: (Int, Int) -> Unit) {
    val saved = mutableListOf<Uri>()
    try {
        pictures.forEachIndexed { index, picture ->
            coroutineContext.ensureActive()
            progress(index + 1, pictures.size)
            val place = insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, picture.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType(picture))
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + album)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }) ?: throw FileProblem("Couldn’t save to your gallery.")
            saved += place
            (openOutputStream(place, "w") ?: throw FileProblem("Couldn’t save to your gallery.")).use { output -> picture.inputStream().use { it.copyTo(output) } }
        }
        val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        for (place in saved) update(place, ready, null, null)
    } catch (failure: Throwable) {
        for (place in saved) try { delete(place, null, null) } catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
        throw if (failure is Exception && failure !is CancellationException) failure.asProblem("Couldn’t save to your gallery.") else failure
    }
}
