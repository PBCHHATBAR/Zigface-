package com.zigface.rustface

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.util.Size
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max

class MainActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var overlay: FaceOverlayView
    private lateinit var status: TextView
    private lateinit var cameraExecutor: ExecutorService
    private var lensFacing = CameraSelector.LENS_FACING_FRONT
    private var cameraProvider: ProcessCameraProvider? = null

    companion object {
        private const val CAMERA_PERMISSION = 41

        init {
            System.loadLibrary("rust_face")
        }

        @JvmStatic external fun nativeInit(modelPath: String): Boolean
        @JvmStatic external fun nativeDetect(
            yPlane: ByteBuffer,
            uPlane: ByteBuffer,
            vPlane: ByteBuffer,
            width: Int,
            height: Int,
            yRowStride: Int,
            uvRowStride: Int,
            uvPixelStride: Int,
            rotationDegrees: Int
        ): FloatArray
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraExecutor = Executors.newSingleThreadExecutor()
        buildUi()

        val modelFile = File(filesDir, "face_detector.onnx")
        try {
            if (!modelFile.exists() || modelFile.length() == 0L) {
                assets.open("face_detector.onnx").use { input ->
                    modelFile.outputStream().use { output -> input.copyTo(output) }
                }
            }
            val ready = nativeInit(modelFile.absolutePath)
            status.text = if (ready) {
                "Rust BlazeFace ready · ARM64"
            } else {
                "Could not load face model"
            }
        } catch (error: Exception) {
            status.text = "Model setup failed: ${error.message ?: "unknown error"}"
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION)
        }
    }

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
        }
        overlay = FaceOverlayView(this)
        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(dp(12), dp(9), dp(12), dp(9))
            setBackgroundColor(0xAA111827.toInt())
            text = "Starting Rust detector…"
        }
        val switchButton = Button(this).apply {
            text = "Switch camera"
            setOnClickListener {
                lensFacing = if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
                    CameraSelector.LENS_FACING_BACK
                } else {
                    CameraSelector.LENS_FACING_FRONT
                }
                startCamera()
            }
        }

        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        root.addView(status, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply { topMargin = dp(28) })
        root.addView(switchButton, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = dp(22) })
        setContentView(root)
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                val selector = CameraSelector.Builder()
                    .requireLensFacing(lensFacing)
                    .build()

                val preview = Preview.Builder()
                    .setTargetResolution(Size(640, 480))
                    .build()
                    .also { it.setSurfaceProvider(previewView.surfaceProvider) }

                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(640, 480))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(cameraExecutor) { image -> analyzeFrame(image) }

                provider.unbindAll()
                provider.bindToLifecycle(this, selector, preview, analysis)
                status.text = if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
                    "Front camera · Rust ARM64"
                } else {
                    "Back camera · Rust ARM64"
                }
            } catch (error: Exception) {
                status.text = "Camera error: ${error.message ?: "unavailable"}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyzeFrame(image: ImageProxy) {
        try {
            val planes = image.planes
            if (planes.size < 3) return
            val rotation = image.imageInfo.rotationDegrees
            val startNs = System.nanoTime()
            val result = nativeDetect(
                planes[0].buffer.duplicate(),
                planes[1].buffer.duplicate(),
                planes[2].buffer.duplicate(),
                image.width,
                image.height,
                planes[0].rowStride,
                planes[1].rowStride,
                planes[1].pixelStride,
                rotation
            )
            val jniTotalMs = (System.nanoTime() - startNs) / 1_000_000f
            val frameWidth = if (rotation == 90 || rotation == 270) image.height else image.width
            val frameHeight = if (rotation == 90 || rotation == 270) image.width else image.height

            val inferMs = result.getOrNull(0) ?: 0f
            val rustMs = result.getOrNull(1) ?: 0f
            val count = (result.getOrNull(2)?.toInt() ?: 0).coerceIn(0, 10)
            val faces = FloatArray(count * 5)
            for (i in 0 until count) {
                val src = 3 + i * 5
                val dst = i * 5
                if (src + 4 < result.size) {
                    for (j in 0..4) faces[dst + j] = result[src + j]
                }
            }

            runOnUiThread {
                overlay.updateFaces(faces, frameWidth, frameHeight)
                status.text = String.format(
                    java.util.Locale.US,
                    "%d face(s) · AI %.2f ms · Rust %.2f ms · JNI %.2f ms",
                    count, inferMs, rustMs, jniTotalMs
                )
            }
        } catch (error: Exception) {
            runOnUiThread { status.text = "Frame error: ${error.message ?: "unknown"}" }
        } finally {
            image.close()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_PERMISSION &&
            grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else if (requestCode == CAMERA_PERMISSION) {
            status.text = "Camera permission is required"
        }
    }

    override fun onDestroy() {
        cameraProvider?.unbindAll()
        cameraExecutor.shutdown()
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

private class FaceOverlayView(context: android.content.Context) : View(context) {
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.GREEN
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 28f
        style = Paint.Style.FILL
    }
    private var faces = FloatArray(0)
    private var sourceWidth = 1
    private var sourceHeight = 1

    fun updateFaces(data: FloatArray, frameWidth: Int, frameHeight: Int) {
        faces = data
        sourceWidth = frameWidth.coerceAtLeast(1)
        sourceHeight = frameHeight.coerceAtLeast(1)
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val scale = max(width.toFloat() / sourceWidth, height.toFloat() / sourceHeight)
        val offsetX = (width - sourceWidth * scale) * 0.5f
        val offsetY = (height - sourceHeight * scale) * 0.5f
        var index = 0
        while (index + 4 < faces.size) {
            val left = offsetX + faces[index].coerceIn(0f, 1f) * sourceWidth * scale
            val top = offsetY + faces[index + 1].coerceIn(0f, 1f) * sourceHeight * scale
            val right = offsetX + faces[index + 2].coerceIn(0f, 1f) * sourceWidth * scale
            val bottom = offsetY + faces[index + 3].coerceIn(0f, 1f) * sourceHeight * scale
            val score = faces[index + 4]
            if (right > left && bottom > top) {
                canvas.drawRoundRect(RectF(left, top, right, bottom), 12f, 12f, boxPaint)
                canvas.drawText(
                    String.format(java.util.Locale.US, "%.0f%%", score * 100f),
                    left,
                    (top - 8f).coerceAtLeast(28f),
                    textPaint
                )
            }
            index += 5
        }
    }
}
