package com.example.idcard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import org.json.JSONObject
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Runs the bundled one-class YOLO nano card detector before Cloud Vision OCR. */
class YoloCardDetector(context: Context) : AutoCloseable {
    companion object {
        private const val MODEL_ASSET = "models/id_card_yolo.tflite"
        private const val LABELS_ASSET = "models/card_labels.json"
        private const val CONFIDENCE_THRESHOLD = 0.24f
    }
    private val interpreter: Interpreter
    init {
        val metadata = JSONObject(context.assets.open(LABELS_ASSET).bufferedReader().use { it.readText() })
        val names = metadata.getJSONArray("names")
        require(names.length() == 1 && names.getString(0).contains("card", ignoreCase = true)) {
            "YOLO model must have one ID-card class."
        }
        val modelFile = File(context.cacheDir, "id_card_yolo.tflite")
        if (!modelFile.exists() || modelFile.length() < 100_000L) {
            context.assets.open(MODEL_ASSET).use { input ->
                modelFile.outputStream().use { output -> input.copyTo(output) }
            }
        }
        interpreter = Interpreter(modelFile, Interpreter.Options().apply {
            setNumThreads(min(4, max(2, Runtime.getRuntime().availableProcessors())))
            setUseXNNPACK(true)
        })
        val input = interpreter.getInputTensor(0)
        require(input.shape().contentEquals(intArrayOf(1, 640, 640, 3)) &&
            input.dataType() == DataType.FLOAT32) { "Unexpected YOLO input tensor." }
    }

    fun detectAndCrop(source: Bitmap): Bitmap? {
        val inputShape = interpreter.getInputTensor(0).shape()
        val w = inputShape[2]
        val h = inputShape[1]
        val scale = min(w.toFloat() / source.width, h.toFloat() / source.height)
        val rw = max(1, (source.width * scale).roundToInt())
        val rh = max(1, (source.height * scale).roundToInt())
        val ox = (w - rw) / 2
        val oy = (h - rh) / 2
        val letterbox = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(letterbox).apply {
            drawColor(Color.rgb(114, 114, 114))
            drawBitmap(source, null, RectF(ox.toFloat(), oy.toFloat(), (ox + rw).toFloat(),
                (oy + rh).toFloat()), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        }
        val pixels = IntArray(w * h)
        letterbox.getPixels(pixels, 0, w, 0, 0, w, h)
        letterbox.recycle()
        val input = ByteBuffer.allocateDirect(w * h * 3 * 4).order(ByteOrder.nativeOrder())
        for (p in pixels) {
            input.putFloat(((p shr 16) and 255) / 255f)
            input.putFloat(((p shr 8) and 255) / 255f)
            input.putFloat((p and 255) / 255f)
        }
        input.rewind()
        val shape = interpreter.getOutputTensor(0).shape()
        require(shape.size == 3 && shape[0] == 1) { "Unexpected YOLO output." }
        val count = shape.fold(1) { a, b -> a * b }
        val output = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder())
        interpreter.run(input, output)
        output.rewind()
        val values = FloatArray(count)
        output.asFloatBuffer().get(values)
        val channelFirst = shape[1] == 5
        val attrs = if (channelFirst) shape[1] else shape[2]
        val predictions = if (channelFirst) shape[2] else shape[1]
        require(attrs == 5) { "Expected xywh + one card class." }
        fun v(a: Int, p: Int) = if (channelFirst) values[a * predictions + p] else values[p * attrs + a]
        var best = CONFIDENCE_THRESHOLD
        var selected: RectF? = null
        for (p in 0 until predictions) {
            val score = v(4, p)
            if (score <= best) continue
            var cx = v(0, p); var cy = v(1, p); var bw = v(2, p); var bh = v(3, p)
            if (max(max(cx, cy), max(bw, bh)) <= 1.5f) {
                cx *= w; cy *= h; bw *= w; bh *= h
            }
            val rect = RectF(
                ((cx - bw / 2 - ox) / scale).coerceIn(0f, source.width.toFloat()),
                ((cy - bh / 2 - oy) / scale).coerceIn(0f, source.height.toFloat()),
                ((cx + bw / 2 - ox) / scale).coerceIn(0f, source.width.toFloat()),
                ((cy + bh / 2 - oy) / scale).coerceIn(0f, source.height.toFloat())
            )
            if (rect.width() < source.width * .12f || rect.height() < source.height * .06f) continue
            if (rect.width() / rect.height().coerceAtLeast(1f) !in .38f..2.7f) continue
            best = score
            selected = rect
        }
        val rect = selected ?: return null
        val left = (rect.left - rect.width() * .02f).roundToInt().coerceIn(0, source.width - 1)
        val top = (rect.top - rect.height() * .02f).roundToInt().coerceIn(0, source.height - 1)
        val right = (rect.right + rect.width() * .02f).roundToInt().coerceIn(left + 1, source.width)
        val bottom = (rect.bottom + rect.height() * .02f).roundToInt().coerceIn(top + 1, source.height)
        return Bitmap.createBitmap(source, left, top, right - left, bottom - top)
    }
    override fun close() { interpreter.close() }
}
