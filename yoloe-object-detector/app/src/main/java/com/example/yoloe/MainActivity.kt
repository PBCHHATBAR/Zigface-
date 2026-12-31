package com.example.yoloe

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.paddle.ocr.EngineConfig
import com.paddle.ocr.PaddleOCR
import com.paddle.ocr.PaddleOCRConfig
import com.paddle.ocr.util.OpenCVUtils
import kotlinx.coroutines.launch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var overlay: DetectionOverlayView
    private lateinit var cameraExecutor: ExecutorService
    private var cameraProvider: ProcessCameraProvider? = null
    private var detector: YoloeNcnn? = null
    private var paddleOcr: PaddleOCR? = null
    private var cameraStarted = false

    private lateinit var ocrPanel: LinearLayout
    private lateinit var ocrButton: Button
    private lateinit var ocrStatus: TextView
    private lateinit var ocrText: EditText
    private val captureOcrRequested = AtomicBoolean(false)
    private val ocrBusy = AtomicBoolean(false)

    private val cameraPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera() else overlay.setStatus("Camera permission is required for testing.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraExecutor = Executors.newSingleThreadExecutor()
        detector = YoloeNcnn(this).also { it.initialize() }

        val root = FrameLayout(this)
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }
        overlay = DetectionOverlayView(this).apply { visibility = View.GONE }
        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        createOcrPanel(root)
        setContentView(root)

        YoloePromptTabs.install(
            activity = this,
            root = root,
            detectorProvider = { detector },
            onTrainingSelected = { stopCamera() },
            onTestingSelected = { requestCameraAndStart() }
        )
        initializeOcr()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun createOcrPanel(root: FrameLayout) {
        fun rounded(color: Int, radius: Int = 18) = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }
        ocrPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(12))
            background = rounded(Color.rgb(18, 27, 43), 22)
            elevation = dp(10).toFloat()
            visibility = View.GONE
        }
        val heading = TextView(this).apply {
            text = "TEXT RECOGNITION"
            setTextColor(Color.rgb(110, 231, 183))
            textSize = 11f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            letterSpacing = 0.08f
        }
        ocrStatus = TextView(this).apply {
            text = "Preparing offline OCR…"
            setTextColor(Color.rgb(207, 218, 231))
            textSize = 12f
            setPadding(0, dp(4), 0, dp(8))
        }
        ocrButton = Button(this).apply {
            text = "Scan detected region"
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(18, 137, 165), 14)
            isEnabled = false
            setOnClickListener {
                if (ocrBusy.get()) return@setOnClickListener
                captureOcrRequested.set(true)
                ocrButton.isEnabled = false
                ocrStatus.text = "Capturing the detected object / ID-card region…"
            }
        }
        ocrText = EditText(this).apply {
            hint = "Recognized text appears here. You can edit it before copying."
            setHintTextColor(Color.rgb(151, 165, 184))
            setTextColor(Color.WHITE)
            textSize = 14f
            minLines = 2
            maxLines = 4
            gravity = Gravity.TOP or Gravity.START
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(Color.rgb(37, 50, 71), 12)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val copyButton = Button(this).apply {
            text = "Copy text"
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(48, 65, 88), 14)
            setOnClickListener {
                val value = ocrText.text.toString()
                if (value.isBlank()) {
                    Toast.makeText(this@MainActivity, "There is no recognized text to copy.", Toast.LENGTH_SHORT).show()
                } else {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("PaddleOCR text", value))
                    Toast.makeText(this@MainActivity, "Text copied. Open the form and paste.", Toast.LENGTH_SHORT).show()
                }
            }
        }
        ocrPanel.addView(heading)
        ocrPanel.addView(ocrStatus)
        ocrPanel.addView(ocrButton, LinearLayout.LayoutParams(-1, dp(48)))
        val editorParams = LinearLayout.LayoutParams(-1, dp(96))
        editorParams.topMargin = dp(9)
        ocrPanel.addView(ocrText, editorParams)
        val copyParams = LinearLayout.LayoutParams(-1, dp(44))
        copyParams.topMargin = dp(7)
        ocrPanel.addView(copyButton, copyParams)

        val params = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        params.setMargins(dp(10), 0, dp(10), dp(76))
        root.addView(ocrPanel, params)
    }

    private fun initializeOcr() {
        lifecycleScope.launch {
            try {
                ocrStatus.text = "Loading PaddleOCR detection and recognition models…"
                if (!OpenCVUtils.init(this@MainActivity)) {
                    throw IllegalStateException("OpenCV native runtime could not be loaded")
                }
                val engine = PaddleOCR.create(
                    context = this@MainActivity,
                    config = PaddleOCRConfig(
                        detLimitSideLen = 1280,
                        detLimitType = "max",
                        detMaxSideLimit = 1280,
                        recScoreThresh = 0.0f,
                        recBatchSize = 1
                    ),
                    engineConfig = EngineConfig(numThreads = 3)
                )
                paddleOcr = engine
                ocrStatus.text = "PaddleOCR ready • offline processing"
                ocrButton.isEnabled = true
            } catch (error: Exception) {
                ocrStatus.text = "OCR model load failed: ${error.message ?: "unknown error"}"
                ocrButton.isEnabled = false
            }
        }
    }

    private fun requestCameraAndStart() {
        previewView.visibility = View.VISIBLE
        overlay.visibility = View.VISIBLE
        ocrPanel.visibility = View.VISIBLE
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startCamera() {
        if (cameraStarted) return
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            cameraProvider = provider
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(cameraExecutor) { frame ->
                var ocrBitmap: Bitmap? = null
                try {
                    val frameWidth = frame.width
                    val frameHeight = frame.height
                    val frameRotation = frame.imageInfo.rotationDegrees
                    val results = detector?.detect(frame).orEmpty()
                    if (captureOcrRequested.compareAndSet(true, false)) {
                        try {
                            val source = imageProxyToBitmap(frame)
                            ocrBitmap = cropDetectedRegion(source, results, frameRotation)
                        } catch (error: Exception) {
                            runOnUiThread {
                                ocrStatus.text = "Could not capture image: ${error.message ?: "conversion error"}"
                                ocrButton.isEnabled = true
                            }
                        }
                    }
                    overlay.post {
                        overlay.setFrameGeometry(frameWidth, frameHeight, frameRotation)
                        overlay.setDetections(results)
                        overlay.setStatus(if (results.isEmpty()) "Searching…" else "${results.size} object(s)")
                    }
                } catch (_: Exception) {
                    overlay.post { overlay.setStatus("Inference error") }
                } finally {
                    frame.close()
                }
                ocrBitmap?.let { bitmap ->
                    runOnUiThread { runOcr(bitmap) }
                }
            }
            try {
                provider.unbindAll()
                provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis
                )
                cameraStarted = true
            } catch (error: Exception) {
                overlay.setStatus("Camera start failed: ${error.message ?: "unknown error"}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** Converts only the requested still frame from CameraX YUV_420_888 to RGB. */
    private fun imageProxyToBitmap(image: ImageProxy): Bitmap {
        val width = image.width
        val height = image.height
        val planes = image.planes
        require(planes.size >= 3) { "Camera frame is not YUV_420_888" }
        val yBuffer = planes[0].buffer.duplicate()
        val uBuffer = planes[1].buffer.duplicate()
        val vBuffer = planes[2].buffer.duplicate()
        val yBase = yBuffer.position()
        val uBase = uBuffer.position()
        val vBase = vBuffer.position()
        val yRowStride = planes[0].rowStride
        val uRowStride = planes[1].rowStride
        val vRowStride = planes[2].rowStride
        val yPixelStride = planes[0].pixelStride
        val uPixelStride = planes[1].pixelStride
        val vPixelStride = planes[2].pixelStride
        val pixels = IntArray(width * height)

        for (row in 0 until height) {
            val yRow = yBase + row * yRowStride
            val uRow = uBase + (row shr 1) * uRowStride
            val vRow = vBase + (row shr 1) * vRowStride
            for (col in 0 until width) {
                val yValue = (yBuffer.get(yRow + col * yPixelStride).toInt() and 0xff) - 16
                val uValue = (uBuffer.get(uRow + (col shr 1) * uPixelStride).toInt() and 0xff) - 128
                val vValue = (vBuffer.get(vRow + (col shr 1) * vPixelStride).toInt() and 0xff) - 128
                val y1192 = maxOf(0, yValue) * 1192
                val red = ((y1192 + 1634 * vValue) shr 10).coerceIn(0, 255)
                val green = ((y1192 - 833 * vValue - 400 * uValue) shr 10).coerceIn(0, 255)
                val blue = ((y1192 + 2066 * uValue) shr 10).coerceIn(0, 255)
                pixels[row * width + col] = Color.rgb(red, green, blue)
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /**
     * YOLOE coordinates are normalized in the unrotated source frame. Rotate the
     * bitmap and apply the same coordinate transform used by DetectionOverlayView.
     * The highest-scoring card/ID detection is preferred; otherwise use the best box.
     */
    private fun cropDetectedRegion(
        source: Bitmap,
        detections: List<YoloeDetection>,
        rotation: Int
    ): Bitmap {
        val upright = if (rotation == 0) {
            source
        } else {
            val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
                .also { source.recycle() }
        }
        val selected = detections.maxByOrNull { detection ->
            val label = detection.label.lowercase()
            val documentPriority = if (
                listOf(
                    "card", "idcard", "aadhaar", "aadhar", "identity",
                    "passport", "document", "voter", "pan", "license", "licence"
                ).any(label::contains)
            ) 1f else 0f
            documentPriority + detection.confidence
        }
        if (selected == null) return upright

        val coords = when (rotation) {
            90 -> floatArrayOf(1f - selected.y2, selected.x1, 1f - selected.y1, selected.x2)
            180 -> floatArrayOf(1f - selected.x2, 1f - selected.y2, 1f - selected.x1, 1f - selected.y1)
            270 -> floatArrayOf(selected.y1, 1f - selected.x2, selected.y2, 1f - selected.x1)
            else -> floatArrayOf(selected.x1, selected.y1, selected.x2, selected.y2)
        }
        val marginX = (upright.width * 0.015f).toInt()
        val marginY = (upright.height * 0.015f).toInt()
        val left = ((coords[0] * upright.width).toInt() - marginX).coerceIn(0, upright.width - 1)
        val top = ((coords[1] * upright.height).toInt() - marginY).coerceIn(0, upright.height - 1)
        val right = ((coords[2] * upright.width).toInt() + marginX).coerceIn(left + 1, upright.width)
        val bottom = ((coords[3] * upright.height).toInt() + marginY).coerceIn(top + 1, upright.height)
        if (left == 0 && top == 0 && right == upright.width && bottom == upright.height) return upright
        return Bitmap.createBitmap(upright, left, top, right - left, bottom - top).also {
            upright.recycle()
        }
    }

    private fun runOcr(bitmap: Bitmap) {
        val engine = paddleOcr
        if (engine == null) {
            bitmap.recycle()
            ocrStatus.text = "OCR is not ready. Check model loading."
            ocrButton.isEnabled = true
            return
        }
        if (!ocrBusy.compareAndSet(false, true)) {
            bitmap.recycle()
            ocrButton.isEnabled = true
            return
        }
        ocrStatus.text = "Recognizing text on this detected region…"
        lifecycleScope.launch {
            try {
                val result = engine.recognize(bitmap)
                val recognized = result.results
                    .map { it.text.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString("\n")
                ocrText.setText(recognized)
                ocrStatus.text = if (recognized.isBlank()) {
                    "No readable text found. Move closer, improve lighting, and try again."
                } else {
                    "${result.lineCount} text line(s) • ${result.totalTimeMs} ms • edit or copy below"
                }
            } catch (error: Exception) {
                ocrStatus.text = "OCR failed: ${error.message ?: "unknown error"}"
            } finally {
                bitmap.recycle()
                ocrBusy.set(false)
                ocrButton.isEnabled = paddleOcr != null
            }
        }
    }

    private fun stopCamera() {
        captureOcrRequested.set(false)
        cameraProvider?.unbindAll()
        cameraStarted = false
        previewView.visibility = View.GONE
        overlay.visibility = View.GONE
        ocrPanel.visibility = View.GONE
    }

    override fun onDestroy() {
        stopCamera()
        cameraExecutor.shutdown()
        detector?.close()
        detector = null
        val ocr = paddleOcr
        paddleOcr = null
        if (ocr != null) {
            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { ocr.release() }
        }
        super.onDestroy()
    }
}
