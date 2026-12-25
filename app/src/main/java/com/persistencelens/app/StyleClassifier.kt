package com.persistencelens.app

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import java.nio.FloatBuffer

/**
 * Tells "sexy" (revealing, but not explicit) and "hentai" (drawn) pictures apart from ordinary ones. Used by
 * strict mode only. The model is GantMan's nsfw_mobilenet_v2_140_224 with the classes drawings, hentai,
 * neutral, porn and sexy. Its "porn" class isn't used: it was sure about an ordinary screen.
 */
class StyleClassifier(context: Context) {
    class Result(val sexy: Float, val hentai: Float) {
        fun max(other: Result) = Result(maxOf(sexy, other.sexy), maxOf(hentai, other.hentai))
    }

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(2)
        options.addConfigEntry("session.intra_op.allow_spinning", "0")
        env.createSession(context.assets.open("classes.onnx").use { it.readBytes() }, options)
    }

    /** The strongest signs in the whole screen and in three overlapping squares along its longer side. */
    fun classify(bitmap: Bitmap): Result {
        var best = classifyOnce(bitmap)
        val side = minOf(bitmap.width, bitmap.height)
        val spare = maxOf(bitmap.width, bitmap.height) - side
        if (spare < side / 5) return best
        for (i in 0 until SQUARES) {
            val offset = spare * i / (SQUARES - 1)
            val square = if (bitmap.width > bitmap.height) Bitmap.createBitmap(bitmap, offset, 0, side, side)
            else Bitmap.createBitmap(bitmap, 0, offset, side, side)
            val r = try { classifyOnce(square) } finally { square.recycle() }
            best = best.max(r)
        }
        return best
    }

    fun classifyOnce(bitmap: Bitmap): Result {
        val scaled = Bitmap.createScaledBitmap(bitmap, SIZE, SIZE, true)
        val pixels = IntArray(SIZE * SIZE)
        scaled.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        if (scaled !== bitmap) scaled.recycle()
        val input = FloatArray(3 * pixels.size)
        for ((i, p) in pixels.withIndex()) {
            input[i] = ((p shr 16) and 0xFF) / 255f
            input[pixels.size + i] = ((p shr 8) and 0xFF) / 255f
            input[2 * pixels.size + i] = (p and 0xFF) / 255f
        }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong())).use { tensor ->
            session.run(mapOf("image" to tensor)).use { result ->
                @Suppress("UNCHECKED_CAST")
                val scores = (result[0].value as Array<FloatArray>)[0]
                return Result(sexy = scores[4], hentai = scores[1])
            }
        }
    }

    fun close() = session.close()

    private companion object {
        const val SIZE = 224
        const val SQUARES = 3
    }
}
