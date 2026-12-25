package com.persistencelens.app

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

class TextOcr {

    private val recognizers: List<Pair<String, TextRecognizer>> = listOf(
        "latin" to TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS),
        "devanagari" to TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
    )

    @Volatile
    private var closed = false

    fun recognize(bitmap: Bitmap): String {
        if (closed || bitmap.isRecycled) return ""
        val image = InputImage.fromBitmap(bitmap, 0)
        val out = StringBuilder()
        for ((name, recognizer) in recognizers) {
            if (closed) break
            val t0 = SystemClock.elapsedRealtime()
            try {
                val text = Tasks.await(recognizer.process(image)).text
                out.append(text).append('\n')
                Log.d(TAG, "OCR pass '$name': ${SystemClock.elapsedRealtime() - t0} ms, ${text.length} chars")
            } catch (e: Exception) {
                Log.w(TAG, "OCR pass '$name' failed: ${e.message}")
            }
        }
        return out.toString()
    }

    fun close() {
        closed = true
        recognizers.forEach { (_, recognizer) ->
            try {
                recognizer.close()
            } catch (e: Exception) {
                Log.w(TAG, "Failed closing OCR recognizer: ${e.message}")
            }
        }
    }

    private companion object {
        const val TAG = "OcrMatrix"
    }
}