package com.example.aadhaarscanner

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

/**
 * Single-card YOLO nano detector. OCR receives only the selected card crop.
 * The model class list is supplied with the TFLite asset by the CI export step.
 */
class YoloCardDetector(context: Context) : AutoCloseable {
    companion object {
        private const val MODEL_ASSET = "models/aadhaar_card_yolo.tflite"
        private const val LABELS_ASSET = "models/card_labels.json"
        private const val CONFIDENCE_THRESHOLD = 0.24f
    }

    private val names: List<String>
    private val cardClassIds: Set<Int>
    private val interpreter: Interpreter

    init {
        val metadata = JSONObject(context.assets.open(LABELS_ASSET).bufferedReader().use { it.readText() })
        val namesJson = metadata.getJSONArray("names")
        names = (0 until namesJson.length()).map { namesJson.getString(it) }
        val ids = metadata.getJSONArray("card_class_ids")
        cardClassIds = (0 until ids.length()).map { ids.getInt(it) }.toSet()
        require(names.isNotEmpty() && cardClassIds.isNotEmpty()) {
            "YOLO labels do not contain an ID-card/document class."
        }

        val modelFile = File(context.cacheDir, "id_card_yolo.tflite")
        if (!modelFile.exists() || modelFile.length() < 100_000L) {
            context.assets.open(MODEL_ASSET).use { input ->
                modelFile.outputStream().use { output -> input.copyTo(output) }
            }
        }
        interpreter = Interpreter(
            modelFile,
            Interpreter.Options().apply {
                setNumThreads(min(4, max(2, Runtime.getRuntime().availableProcessors())))
                setUseXNNPACK(true)
            }
        )
        val inputShape = interpreter.getInputTensor(0).shape()
        require(inputShape.size == 4 && inputShape[0] == 1 && inputShape[3] == 3) {
            "Unexpected YOLO input shape: " + inputShape.contentToString()
        }
        require(interpreter.getInputTensor(0).dataType() == DataType.FLOAT32) {
            "YOLO model input must be float32."
        }
    }

    fun detectAndCrop(source: Bitmap): Bitmap? {
        val selected = detectBounds(source) ?: return null
        val padX = selected.width() * 0.018f
        val padY = selected.height() * 0.018f
        val left = (selected.left - padX).roundToInt().coerceIn(0, source.width - 1)
        val top = (selected.top - padY).roundToInt().coerceIn(0, source.height - 1)
        val right = (selected.right + padX).roundToInt().coerceIn(left + 1, source.width)
        val bottom = (selected.bottom + padY).roundToInt().coerceIn(top + 1, source.height)
        return Bitmap.createBitmap(source, left, top, right - left, bottom - top)
    }

    @Synchronized
    fun detectBounds(source: Bitmap): RectF? {
        val inputShape = interpreter.getInputTensor(0).shape()
        val inputHeight = inputShape[1]
        val inputWidth = inputShape[2]
        val scale = min(inputWidth.toFloat() / source.width, inputHeight.toFloat() / source.height)
        val resizedWidth = max(1, (source.width * scale).roundToInt())
        val resizedHeight = max(1, (source.height * scale).roundToInt())
        val offsetX = (inputWidth - resizedWidth) / 2
        val offsetY = (inputHeight - resizedHeight) / 2

        val letterbox = Bitmap.createBitmap(inputWidth, inputHeight, Bitmap.Config.ARGB_8888)
        Canvas(letterbox).apply {
            drawColor(Color.rgb(114, 114, 114))
            drawBitmap(
                source,
                null,
                RectF(offsetX.toFloat(), offsetY.toFloat(),
                    (offsetX + resizedWidth).toFloat(), (offsetY + resizedHeight).toFloat()),
                Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            )
        }
        val pixels = IntArray(inputWidth * inputHeight)
        letterbox.getPixels(pixels, 0, inputWidth, 0, 0, inputWidth, inputHeight)
        letterbox.recycle()

        val input = ByteBuffer.allocateDirect(inputWidth * inputHeight * 3 * 4)
            .order(ByteOrder.nativeOrder())
        for (pixel in pixels) {
            input.putFloat(((pixel shr 16) and 0xFF) / 255f)
            input.putFloat(((pixel shr 8) and 0xFF) / 255f)
            input.putFloat((pixel and 0xFF) / 255f)
        }
        input.rewind()

        val shape = interpreter.getOutputTensor(0).shape()
        require(shape.size == 3 && shape[0] == 1) {
            "Unexpected YOLO output shape: " + shape.contentToString()
        }
        val outputSize = shape.fold(1) { total, dimension -> total * dimension }
        val output = ByteBuffer.allocateDirect(outputSize * 4).order(ByteOrder.nativeOrder())
        interpreter.run(input, output)
        output.rewind()
        val values = FloatArray(outputSize)
        output.asFloatBuffer().get(values)

        // YOLO detection exports commonly return [1, attributes, predictions]
        // or [1, predictions, attributes], with xywh followed by class scores.
        val channelsFirst = shape[1] == 4 + names.size || shape[1] == 5 + names.size
        val attributeCount = if (channelsFirst) shape[1] else shape[2]
        val predictionCount = if (channelsFirst) shape[2] else shape[1]
        val hasObjectness = attributeCount == 5 + names.size
        require(attributeCount == 4 + names.size || hasObjectness) {
            "YOLO output/class mismatch. Shape=" + shape.contentToString() +
                " labels=" + names.size
        }

        fun value(attribute: Int, prediction: Int): Float =
            if (channelsFirst) values[attribute * predictionCount + prediction]
            else values[prediction * attributeCount + attribute]

        var bestConfidence = CONFIDENCE_THRESHOLD
        var bestRect: RectF? = null
        val classStart = if (hasObjectness) 5 else 4
        for (prediction in 0 until predictionCount) {
            var classId = -1
            var classScore = 0f
            for (id in cardClassIds) {
                if (id !in names.indices) continue
                val score = value(classStart + id, prediction)
                if (score > classScore) {
                    classScore = score
                    classId = id
                }
            }
            if (classId < 0) continue
            val confidence = if (hasObjectness) value(4, prediction) * classScore else classScore
            if (confidence <= bestConfidence) continue

            var centerX = value(0, prediction)
            var centerY = value(1, prediction)
            var boxWidth = value(2, prediction)
            var boxHeight = value(3, prediction)
            if (max(max(centerX, centerY), max(boxWidth, boxHeight)) <= 1.5f) {
                centerX *= inputWidth
                centerY *= inputHeight
                boxWidth *= inputWidth
                boxHeight *= inputHeight
            }
            val rect = RectF(
                ((centerX - boxWidth / 2f - offsetX) / scale).coerceIn(0f, source.width.toFloat()),
                ((centerY - boxHeight / 2f - offsetY) / scale).coerceIn(0f, source.height.toFloat()),
                ((centerX + boxWidth / 2f - offsetX) / scale).coerceIn(0f, source.width.toFloat()),
                ((centerY + boxHeight / 2f - offsetY) / scale).coerceIn(0f, source.height.toFloat())
            )
            if (rect.width() < source.width * 0.12f || rect.height() < source.height * 0.06f) continue
            if (rect.width() / rect.height().coerceAtLeast(1f) !in 0.38f..2.7f) continue
            if (rect.width() * rect.height() < source.width * source.height * 0.035f) continue
            bestConfidence = confidence
            bestRect = rect
        }

        return bestRect
    }

    @Synchronized
    override fun close() {
        interpreter.close()
    }
}
