package com.widgetpreneur.pdfprinter

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream

/** Something that went wrong with a file, in words for the person who chose it. */
open class FileProblem(message: String, cause: Throwable? = null) : IOException(message, cause)

class StorageFull(cause: Throwable? = null) : FileProblem("Your phone’s storage is full. Free some space and try again.", cause)

private fun Throwable.causes() = generateSequence(this) { it.cause }.take(8)

/** Whether there was no room left to write a file. */
internal fun Throwable.isFullStorage() = causes().any { it is StorageFull || it is ErrnoException && it.errno in setOf(OsConstants.ENOSPC, OsConstants.EDQUOT) }

/** [words] for the person who chose the file, unless the phone was full. That has nothing to do with the file. */
internal fun Throwable.asProblem(words: String): FileProblem = if (isFullStorage()) StorageFull(this) else FileProblem(words, this)

/** What to say about a failure, so that people know what they can do about it. */
internal fun explain(failure: Throwable): String = when {
    failure is FileProblem -> failure.message.orEmpty()
    failure.isFullStorage() -> StorageFull().message.orEmpty()
    // What the failed work held is free again, so the app and everything that is open can carry on.
    failure is OutOfMemoryError -> "Your phone doesn’t have enough free memory for this. Try again with fewer or smaller files."
    failure is SecurityException -> "The app is not allowed to open this file any more. Choose it again."
    failure is FileNotFoundException -> "This file can’t be found any more. It may have been moved or deleted."
    failure is IOException -> "Couldn’t read this file to the end. It may be damaged, or stored in a place that can’t be reached right now."
    else -> "The app can’t do this with this file. It may be damaged, or use something the app doesn’t support."
}

/** Tells the developers what kind of error stopped [action]. Messages stay on the phone, because they can contain the name of a file. */
internal fun reportFailure(action: String, failure: Throwable) {
    Log.w("PDFPrinter", action, failure)
    Analytics.event("action_failed", failureReport(action, failure))
}

internal fun failureReport(action: String, failure: Throwable): Map<String, String> {
    val origin = failure.causes().last()
    return mapOf(
        "action" to action.removeSuffix("…"),
        "error" to failure.causes().joinToString(" < ") { it.javaClass.name },
        "reason" to if (failure.isFullStorage()) "storage_full" else if (failure is OutOfMemoryError) "memory" else "other",
        "place" to origin.stackTrace.take(3).joinToString(" < ") { "${it.className}.${it.methodName}:${it.lineNumber}" },
    )
}

/** Java only tells that a folder couldn’t be made, and not why. */
internal fun File.makeDirectory() {
    if (isDirectory) return
    parentFile?.makeDirectory()
    try { Os.mkdir(path, 448) } catch (failure: ErrnoException) {
        if (!isDirectory) throw failure.asProblem("Couldn’t open local storage.") // Someone else may have made it just now.
    }
}

/** Android’s own writers say nothing when a file can’t be written, and leave it cut off. This tells what stopped them. */
internal fun File.writeBy(writer: (OutputStream) -> Unit) = outputStream().use { file ->
    var stopped: IOException? = null
    val watched = object : OutputStream() {
        private fun pass(write: () -> Unit) = try { write() } catch (failure: IOException) { stopped = stopped ?: failure; throw failure }
        override fun write(value: Int) = pass { file.write(value) }
        override fun write(bytes: ByteArray, offset: Int, count: Int) = pass { file.write(bytes, offset, count) }
        override fun flush() = pass { file.flush() }
    }
    try { writer(watched) } catch (failure: Exception) { throw stopped ?: failure }
    stopped?.let { throw it }
}
