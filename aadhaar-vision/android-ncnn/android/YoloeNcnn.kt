package com.example.zigface

import android.content.Context
import android.util.Log
import androidx.camera.core.ImageProxy
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer

data class YoloeDetection(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val confidence: Float,
    val classId: Int,
    val label: String
)

/**
 * Offline YOLOE/NCNN detector. The model profile is static: labels and prompt
 * embeddings are baked into model.ncnn.bin at export time.
 *
 * CameraX plane buffers are passed directly to JNI; no YUV-to-ByteArray copy is
 * made in Kotlin. The Zig adapter handles each plane's row/pixel stride.
 */
class YoloeNcnn(private val context: Context) : AutoCloseable {
    companion object {
        private const val TAG = "YoloeNcnn"
        private const val INPUT_SIZE = 640
        private const val CONFIDENCE_THRESHOLD = 0.35f
        private const val IOU_THRESHOLD = 0.45f
        private const val ASSET_DIRECTORY = "yoloe"

        init {
            System.loadLibrary("yoloe_ncnn")
        }
    }

    private var handle: Long = 0L
    private var labels: List<String> = emptyList()\n    @Volatile private var activeClassIds: Set<Int>? = null

    private external fun nativeCreate(modelDirectory: String, useVulkan: Boolean, threads: Int): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeDetectYuv420(
        handle: Long,
        yBuffer: ByteBuffer, yRowStride: Int, yPixelStride: Int,
        uBuffer: ByteBuffer, uRowStride: Int, uPixelStride: Int,
        vBuffer: ByteBuffer, vRowStride: Int, vPixelStride: Int,
        width: Int, height: Int, classCount: Int, inputSize: Int,
        confidenceThreshold: Float, iouThreshold: Float
    ): FloatArray?

    val isReady: Boolean
        get() = handle != 0L && labels.isNotEmpty()

    val classLabels: List<String>
        get() = labels

    /** Copies the generated NCNN bundle from APK assets into app-private storage. */
    @Synchronized
    fun initialize(): Boolean {
        if (isReady) return true
        return try {
            val modelDirectory = File(context.filesDir, "yoloe-model")
            if (!modelDirectory.exists() && !modelDirectory.mkdirs()) {
                Log.e(TAG, "Cannot create model directory: $modelDirectory")
                return false
            }

            val modelFiles = listOf("model.ncnn.param", "model.ncnn.bin", "manifest.json")
            for (name in modelFiles) {
                val destination = File(modelDirectory, name)
                // Refresh the private model cache from APK assets on each initialization.
                // This prevents an app update from silently continuing to use a stale model.
                val assetName = "$ASSET_DIRECTORY/$name"
                context.assets.open(assetName).use { input ->
                    destination.outputStream().use { output -> input.copyTo(output) }
                }
                if (!destination.isFile || destination.length() == 0L) {
                    Log.e(TAG, "Missing or empty model file: $name")
                    return false
                }
            }

            val metadata = JSONObject(File(modelDirectory, "manifest.json").readText())
            val names = metadata.optJSONArray("labels") ?: return false
            labels = (0 until names.length()).mapNotNull { index ->
                names.optString(index).takeIf { it.isNotBlank() }
            }
            if (labels.isEmpty()) {
                Log.e(TAG, "Model manifest contains no class labels")
                return false
            }
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
            handle = nativeCreate(modelDirectory.absolutePath, false, threads)
            if (handle == 0L) {
                labels = emptyList()
                Log.e(TAG, "NCNN could not load the exported model bundle")
                return false
            }
            true
        } catch (error: Exception) {
            labels = emptyList()
            Log.e(TAG, "YOLOE initialization failed", error)
            false
        }
    }

    /** Runs one CameraX YUV_420_888 frame and returns normalized image boxes. */
    fun detect(image: ImageProxy): List<YoloeDetection> {
        if (!isReady || image.planes.size < 3) return emptyList()
        val planes = image.planes
        // slice() makes the native pointer begin at this buffer's current position.
        val y = planes[0].buffer.duplicate().slice()
        val u = planes[1].buffer.duplicate().slice()
        val v = planes[2].buffer.duplicate().slice()
        val raw = nativeDetectYuv420(
            handle,
            y, planes[0].rowStride, planes[0].pixelStride,
            u, planes[1].rowStride, planes[1].pixelStride,
            v, planes[2].rowStride, planes[2].pixelStride,
            image.width, image.height, labels.size, INPUT_SIZE,
            CONFIDENCE_THRESHOLD, IOU_THRESHOLD
        ) ?: return emptyList()

        if (raw.size % 6 != 0) {
            Log.w(TAG, "Native decoder returned malformed box array (${raw.size} floats)")
            return emptyList()
        }
        val selectedClassIds = activeClassIds
        return (raw.indices step 6).mapNotNull { offset ->
            val classId = raw[offset + 5].toInt()
            if (selectedClassIds != null && classId !in selectedClassIds) return@mapNotNull null
            YoloeDetection(
                x1 = raw[offset].coerceIn(0f, 1f),
                y1 = raw[offset + 1].coerceIn(0f, 1f),
                x2 = raw[offset + 2].coerceIn(0f, 1f),
                y2 = raw[offset + 3].coerceIn(0f, 1f),
                confidence = raw[offset + 4].coerceIn(0f, 1f),
                classId = classId,
                label = labels.getOrNull(classId) ?: "class-$classId"
            )
        }
    }

    /**
     * Selects one text label already embedded in this exported YOLOE model.
     * New labels require exporting a new prompt profile and rebuilding the APK.
     */
    fun setActiveTextPrompt(prompt: String): Boolean {
        val classId = labels.indexOfFirst { it.equals(prompt.trim(), ignoreCase = true) }
        if (classId < 0) return false
        activeClassIds = setOf(classId)
        return true
    }

    fun clearActivePrompt() {
        activeClassIds = null
    }

    @Synchronized
    override fun close() {
        val current = handle
        handle = 0L
        if (current != 0L) nativeDestroy(current)
        labels = emptyList()
    }
}
