package com.example.yoloe

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var overlay: DetectionOverlayView
    private lateinit var cameraExecutor: ExecutorService
    private var cameraProvider: ProcessCameraProvider? = null
    private var detector: YoloeNcnn? = null
    private var cameraStarted = false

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
        setContentView(root)

        YoloePromptTabs.install(
            activity = this,
            root = root,
            detectorProvider = { detector },
            onTrainingSelected = { stopCamera() },
            onTestingSelected = { requestCameraAndStart() }
        )
    }

    private fun requestCameraAndStart() {
        previewView.visibility = View.VISIBLE
        overlay.visibility = View.VISIBLE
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
                try {
                    val frameWidth = frame.width
                    val frameHeight = frame.height
                    val frameRotation = frame.imageInfo.rotationDegrees
                    val results = detector?.detect(frame).orEmpty()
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

    private fun stopCamera() {
        cameraProvider?.unbindAll()
        cameraStarted = false
        previewView.visibility = View.GONE
        overlay.visibility = View.GONE
    }

    override fun onDestroy() {
        stopCamera()
        cameraExecutor.shutdown()
        detector?.close()
        detector = null
        super.onDestroy()
    }
}
