package com.widgetpreneur.pdfprinter

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognizer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

internal suspend fun TextRecognizer.readPage(bitmap: Bitmap, index: Int): Text =
    suspendCoroutine { continuation ->
        process(InputImage.fromBitmap(bitmap, 0)).addOnCompleteListener { task ->
            if (task.isSuccessful) continuation.resume(task.result)
            else continuation.resumeWithException(FileProblem("Couldn’t read page ${index + 1}. Try a clearer PDF."))
        }
    }
