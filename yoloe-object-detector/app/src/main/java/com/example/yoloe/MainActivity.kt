package com.example.yoloe

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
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
    private lateinit var galleryOcrPicker: ActivityResultLauncher<String>
    private val captureOcrRequested = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val captureTimeout = Runnable {
        if (captureOcrRequested.compareAndSet(true, false)) {
            ocrStatus.text = "No camera frame arrived. Keep Live Testing open and try Scan again, or choose a photo."
            ocrButton.isEnabled = cameraStarted && paddleOcr != null
            ocrButton.text = "Scan detected region"
        }
    }
    private val ocrBusy = AtomicBoolean(false)

    private val cameraPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera() else overlay.setStatus("Camera permission is required for testing.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraExecutor = Executors.newSingleThreadExecutor()
        galleryOcrPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                try {
                    runOcr(decodeGalleryBitmap(uri), "Gallery image")
                } catch (error: Throwable) {
                    ocrStatus.text = "Could not open image: ${error.message ?: "unknown error"}"
                    ocrButton.isEnabled = cameraStarted && paddleOcr != null
                    ocrButton.text = "Scan detected region"
                }
            }
        }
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
        fun materialButton(title: String, color: Int, click: () -> Unit) =
            MaterialButton(this).apply {
                text = title
                isAllCaps = false
                textSize = 13f
                setTextColor(Color.WHITE)
                cornerRadius = dp(14)
                insetTop = 0
                insetBottom = 0
                minHeight = dp(48)
                backgroundTintList = android.content.res.ColorStateList.valueOf(color)
                setOnClickListener { click() }
            }
        ocrPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(15), dp(12), dp(15), dp(12))
            background = rounded(Color.rgb(15, 23, 42), 22)
            elevation = dp(12).toFloat()
            visibility = View.GONE
        }
        val topRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val heading = TextView(this).apply {
            text = "OCR  •  OFFLINE TEXT SCAN"
            setTextColor(Color.rgb(110, 231, 183)); textSize = 11f
            setTypeface(typeface, android.graphics.Typeface.BOLD); letterSpacing = 0.06f
        }
        topRow.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        val ready = TextView(this).apply {
            text = "PP-OCRv6"; textSize = 10f; setTextColor(Color.WHITE)
            setPadding(dp(9), dp(5), dp(9), dp(5)); background = rounded(Color.rgb(30, 91, 83), 30)
        }
        topRow.addView(ready)
        ocrStatus = TextView(this).apply {
            text = "Preparing OCR models…"; setTextColor(Color.rgb(203, 213, 225))
            textSize = 12f; setPadding(0, dp(4), 0, dp(8))
        }
        ocrButton = materialButton("Scan detected region", Color.rgb(13, 148, 136)) {
            if (ocrBusy.get()) return@materialButton
            if (!cameraStarted) {
                ocrStatus.text = "Camera is not running. Open Live Testing first, or choose a photo."
                return@materialButton
            }
            captureOcrRequested.set(true)
            mainHandler.removeCallbacks(captureTimeout)
            mainHandler.postDelayed(captureTimeout, 5000L)
            ocrButton.isEnabled = false
            ocrButton.text = "Capturing…"
            ocrStatus.text = "Request sent. Taking the next camera frame for OCR."
        }
        val photoButton = materialButton("Choose photo", Color.rgb(51, 65, 85)) {
            galleryOcrPicker.launch("image/*")
        }
        val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actionRow.addView(ocrButton, LinearLayout.LayoutParams(0, dp(48), 1f))
        actionRow.addView(View(this), LinearLayout.LayoutParams(dp(8), 1))
        actionRow.addView(photoButton, LinearLayout.LayoutParams(dp(116), dp(48)))
        ocrText = EditText(this).apply {
            hint = "Recognized text appears here. Review and edit before copying."
            setHintTextColor(Color.rgb(148, 163, 184)); setTextColor(Color.WHITE); textSize = 14f
            minLines = 2; maxLines = 4; gravity = Gravity.TOP or Gravity.START
            setPadding(dp(12), dp(10), dp(12), dp(10)); background = rounded(Color.rgb(30, 41, 59), 12)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val copyButton = materialButton("Copy recognized text", Color.rgb(51, 65, 85)) {
            val value = ocrText.text.toString()
            if (value.isBlank()) {
                Toast.makeText(this@MainActivity, "There is no recognized text to copy.", Toast.LENGTH_SHORT).show()
            } else {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("PaddleOCR text", value))
                Toast.makeText(this@MainActivity, "Text copied. Open the form and paste.", Toast.LENGTH_SHORT).show()
            }
        }
        ocrPanel.addView(topRow); ocrPanel.addView(ocrStatus); ocrPanel.addView(actionRow)
        val editorParams = LinearLayout.LayoutParams(-1, dp(82)); editorParams.topMargin = dp(8)
        ocrPanel.addView(ocrText, editorParams)
        val copyParams = LinearLayout.LayoutParams(-1, dp(42)); copyParams.topMargin = dp(7)
        ocrPanel.addView(copyButton, copyParams)
        val params = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        params.setMargins(dp(10), 0, dp(10), dp(76))
        root.addView(ocrPanel, params)
    }

    private fun initializeOcr() {
        lifecycleScope.launch {
            try {
                ocrStatus.text = "Checking offline OCR model files…"
                val requiredAssets = listOf("models/det/inference.onnx", "models/rec/inference.onnx", "models/rec/inference.yml")
                requiredAssets.forEach { asset ->
                    assets.open(asset).use { input -> require(input.read() >= 0) { "Empty OCR asset: $asset" } }
                }
                if (!OpenCVUtils.init(this@MainActivity)) throw IllegalStateException("OpenCV native runtime could not be loaded")
                ocrStatus.text = "Loading PP-OCRv6 tiny models…"
                val engine = PaddleOCR.create(
                    context = this@MainActivity,
                    config = PaddleOCRConfig(
                        detLimitSideLen = 960, detLimitType = "max", detMaxSideLimit = 1280,
                        detThresh = 0.25f, detBoxThresh = 0.45f, recScoreThresh = 0.0f, recBatchSize = 1
                    ),
                    engineConfig = EngineConfig(numThreads = 2),
                    detModelAssetPath = "models/det/inference.onnx",
                    recModelAssetPath = "models/rec/inference.onnx",
                    recConfigAssetPath = "models/rec/inference.yml"
                )
                paddleOcr = engine
                ocrStatus.text = "Ready • offline OCR models loaded"
                ocrButton.isEnabled = cameraStarted
                ocrButton.text = "Scan detected region"
            } catch (error: Throwable) {
                paddleOcr = null
                ocrStatus.text = "OCR unavailable: ${error.message ?: error.javaClass.simpleName}. Try reopening the app."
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
                val frameWidth = frame.width
                val frameHeight = frame.height
                val frameRotation = frame.imageInfo.rotationDegrees
                var detections: List<YoloeDetection> = emptyList()
                var detectorError: Throwable? = null
                try {
                    // OCR must not depend on successful YOLOE inference.
                    try {
                        detections = detector?.detect(frame).orEmpty()
                    } catch (error: Throwable) {
                        detectorError = error
                    }
                    if (captureOcrRequested.getAndSet(false)) {
                        mainHandler.removeCallbacks(captureTimeout)
                        try {
                            val source = imageProxyToBitmap(frame)
                            ocrBitmap = cropDetectedRegion(source, detections, frameRotation)
                        } catch (error: Throwable) {
                            runOnUiThread {
                                ocrStatus.text = "Frame capture failed: ${error.message ?: error.javaClass.simpleName}"
                                ocrButton.isEnabled = cameraStarted && paddleOcr != null
                                ocrButton.text = "Scan detected region"
                            }
                        }
                    }
                    overlay.post {
                        overlay.setFrameGeometry(frameWidth, frameHeight, frameRotation)
                        overlay.setDetections(detections)
                        overlay.setStatus(when {
                            detectorError != null -> "Detector error • OCR can scan full frame"
                            detections.isEmpty() -> "No object detected • OCR can scan full frame"
                            else -> "${detections.size} object(s) detected"
                        })
                    }
                } catch (error: Throwable) {
                    overlay.post { overlay.setStatus("Camera pipeline error: ${error.message ?: "unknown"}") }
                } finally {
                    frame.close()
                }
                ocrBitmap?.let { bitmap ->
                    val sourceLabel = if (detections.isEmpty()) "Camera frame • full image" else "YOLOE detected crop"
                    runOnUiThread { runOcr(bitmap, sourceLabel) }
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
                ocrButton.isEnabled = paddleOcr != null
                if (paddleOcr == null) {
                    ocrStatus.text = "Camera ready • waiting for OCR model initialization"
                } else {
                    ocrStatus.text = "Camera ready • offline OCR available"
                }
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
        // A prompt label can be correct while its box only covers a face/photo.
        // Use the full frame unless the candidate box resembles a complete landscape card.
        val boxWidth = (coords[2] - coords[0]).coerceAtLeast(0f)
        val boxHeight = (coords[3] - coords[1]).coerceAtLeast(0f)
        val boxArea = boxWidth * boxHeight
        val boxAspect = if (boxHeight > 0f) {
            boxWidth * upright.width / (boxHeight * upright.height)
        } else 0f
        val looksLikeWholeDocument = boxArea >= 0.08f && boxAspect in 1.15f..2.20f
        if (!looksLikeWholeDocument) return upright

        val marginX = (upright.width * 0.035f).toInt()
        val marginY = (upright.height * 0.035f).toInt()
        val left = ((coords[0] * upright.width).toInt() - marginX).coerceIn(0, upright.width - 1)
        val top = ((coords[1] * upright.height).toInt() - marginY).coerceIn(0, upright.height - 1)
        val right = ((coords[2] * upright.width).toInt() + marginX).coerceIn(left + 1, upright.width)
        val bottom = ((coords[3] * upright.height).toInt() + marginY).coerceIn(top + 1, upright.height)
        if (left == 0 && top == 0 && right == upright.width && bottom == upright.height) return upright
        return Bitmap.createBitmap(upright, left, top, right - left, bottom - top).also {
            upright.recycle()
        }
    }

    private fun decodeGalleryBitmap(uri: Uri): Bitmap {
        // Photo Picker URIs are provider-backed; ImageDecoder reads them directly.
        if (Build.VERSION.SDK_INT >= 28) {
            val source = ImageDecoder.createSource(contentResolver, uri)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val width = info.size.width
                val height = info.size.height
                val scale = maxOf(width, height).toFloat() / 1800f
                if (scale > 1f) {
                    decoder.setTargetSize(
                        (width / scale).toInt().coerceAtLeast(1),
                        (height / scale).toInt().coerceAtLeast(1)
                    )
                }
            }
        }

        // Legacy fallback uses a file descriptor rather than assuming a filesystem path.
        val descriptor = contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalStateException("Photo provider returned no readable file descriptor")
        descriptor.use { pfd ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFileDescriptor(pfd.fileDescriptor, null, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                throw IllegalStateException("Image format is not supported")
            }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1800) sample *= 2
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            return BitmapFactory.decodeFileDescriptor(pfd.fileDescriptor, null, options)
                ?: throw IllegalStateException("Image decoder returned no bitmap")
        }
    }

    private fun runOcr(bitmap: Bitmap, sourceLabel: String = "Detected region") {
        val engine = paddleOcr
        if (engine == null) {
            bitmap.recycle()
            ocrStatus.text = "OCR model is not ready. Check the model status above."
            ocrButton.isEnabled = cameraStarted && paddleOcr != null
            ocrButton.text = "Scan detected region"
            return
        }
        if (!ocrBusy.compareAndSet(false, true)) {
            bitmap.recycle()
            ocrStatus.text = "OCR is already processing an image…"
            return
        }
        ocrButton.isEnabled = false
        ocrStatus.text = "Recognizing $sourceLabel…"
        lifecycleScope.launch {
            try {
                val result = engine.recognize(bitmap)
                val recognized = result.results.map { it.text.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
                ocrText.setText(recognized)
                ocrStatus.text = if (recognized.isBlank()) {
                    "No text regions found • ${result.totalTimeMs} ms. Try a sharper, closer, well-lit image."
                } else {
                    "${result.lineCount} lines • ${result.detectionTimeMs} ms detect • ${result.recognitionTimeMs} ms recognize"
                }
            } catch (error: Throwable) {
                ocrStatus.text = "OCR failed: ${error.message ?: error.javaClass.simpleName}"
            } finally {
                bitmap.recycle()
                ocrBusy.set(false)
                ocrButton.isEnabled = cameraStarted && paddleOcr != null
                ocrButton.text = "Scan detected region"
            }
        }
    }

    private fun stopCamera() {
        captureOcrRequested.set(false)
        mainHandler.removeCallbacks(captureTimeout)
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
