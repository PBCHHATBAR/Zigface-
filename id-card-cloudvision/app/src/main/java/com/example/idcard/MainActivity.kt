package com.example.idcard

import android.Manifest
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.googlecode.tesseract.android.TessBaseAPI
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    companion object {
        init { System.loadLibrary("idfields") }
        private const val MAX_OCR_DIMENSION = 2500
    }

    private external fun parseOcrText(text: String): String

    private lateinit var previewView: PreviewView
    private lateinit var statusText: TextView
    private lateinit var captureButton: Button
    private lateinit var ocrText: TextView
    private val inputs = linkedMapOf<String, EditText>()
    private var imageCapture: ImageCapture? = null
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private var latinRecognizer: TextRecognizer? = null
    private var devanagariRecognizer: TextRecognizer? = null
    private var tesseract: TessBaseAPI? = null

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startCamera()
            } else if (::statusText.isInitialized) {
                statusText.text = "Camera permission is required to scan an ID card."
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFF101827.toInt()
        window.navigationBarColor = 0xFF101827.toInt()

        // Bundled ML Kit recognizers are ready offline; Tesseract is initialized lazily.
        latinRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        devanagariRecognizer = TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())

        buildScreen()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun buildScreen() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(0xFFF3F5F9.toInt())
            isFillViewport = true
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(28))
        }
        scroll.addView(column)
        setContentView(scroll)

        addText(column, "Zig ID Offline", 25f, 0xFF142033.toInt(), true)
        addText(
            column,
            "On-device identity-card OCR using ML Kit and Gujarati Tesseract. Images are not uploaded.",
            13f,
            0xFF64748B.toInt(),
            false,
            8
        )

        val cameraFrame = FrameLayout(this).apply { setBackgroundColor(0xFF0F172A.toInt()) }
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
        }
        cameraFrame.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        cameraFrame.addView(CardGuideView(this), FrameLayout.LayoutParams(-1, -1))
        column.addView(cameraFrame, LinearLayout.LayoutParams(-1, dp(235)).apply { topMargin = dp(16) })

        captureButton = Button(this).apply {
            text = "Capture and scan offline"
            isAllCaps = false
            textSize = 15f
            setTextColor(0xFFFFFFFF.toInt())
            backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF2563EB.toInt())
            setOnClickListener { captureAndExtract() }
        }
        column.addView(captureButton, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(12) })

        statusText = addText(column, "Starting camera…", 12f, 0xFF475569.toInt(), false, 10)
        addText(column, "REVIEW EXTRACTED DETAILS", 11f, 0xFF64748B.toInt(), true, 22)
        addText(
            column,
            "Fields are suggestions. Check every value against the physical card before using it.",
            12f,
            0xFF64748B.toInt(),
            false,
            4
        )

        inputs["documentType"] = addInput(column, "Document type", "Aadhaar / PAN / Voter ID / Driving licence")
        inputs["fullName"] = addInput(column, "Full name", "Name")
        inputs["idNumber"] = addInput(column, "ID number", "Identification number")
        inputs["dateOfBirth"] = addInput(column, "Date of birth", "DD/MM/YYYY")
        inputs["gender"] = addInput(column, "Gender", "Gender")
        inputs["address"] = addInput(column, "Address", "Address", multiline = true)

        addText(column, "RECOGNISED TEXT", 11f, 0xFF64748B.toInt(), true, 22)
        ocrText = TextView(this).apply {
            text = "Offline OCR output will appear here after a scan."
            textSize = 12f
            setTextColor(0xFF334155.toInt())
            setBackgroundColor(0xFFFFFFFF.toInt())
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        column.addView(ocrText, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun addText(
        parent: LinearLayout,
        value: String,
        size: Float,
        color: Int,
        bold: Boolean,
        topMargin: Int = 0
    ): TextView {
        val view = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        parent.addView(view, LinearLayout.LayoutParams(-1, -2).apply {
            if (topMargin > 0) this.topMargin = dp(topMargin)
        })
        return view
    }

    private fun addInput(
        parent: LinearLayout,
        label: String,
        hint: String,
        multiline: Boolean = false
    ): EditText {
        addText(parent, label, 12f, 0xFF334155.toInt(), true, 10)
        return EditText(this).apply {
            this.hint = hint
            textSize = 14f
            setTextColor(0xFF0F172A.toInt())
            setHintTextColor(0xFF94A3B8.toInt())
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundColor(0xFFFFFFFF.toInt())
            if (multiline) {
                minLines = 3
                maxLines = 5
                gravity = Gravity.TOP or Gravity.START
                inputType = InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            } else {
                setSingleLine(true)
            }
            parent.addView(this, LinearLayout.LayoutParams(-1, if (multiline) dp(104) else dp(48)).apply {
                topMargin = dp(4)
            })
        }
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val capture = ImageCapture.Builder()
                    .setTargetRotation(previewView.display.rotation)
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setJpegQuality(94)
                    .build()
                imageCapture = capture
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                statusText.text = "Ready — align the card inside the guide."
            } catch (error: Exception) {
                statusText.text = "Camera error: " + (error.message ?: "Unable to start camera")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun captureAndExtract() {
        val capture = imageCapture
        if (capture == null) {
            statusText.text = "Camera is not ready. Grant camera permission and retry."
            return
        }

        captureButton.isEnabled = false
        statusText.text = "Capturing card…"
        val photoFile = File(cacheDir, "id-card-" + System.nanoTime() + ".jpg")
        val options = ImageCapture.OutputFileOptions.Builder(photoFile).build()

        capture.takePicture(options, cameraExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                var bitmap: Bitmap? = null
                try {
                    runOnUiThread { statusText.text = "Running offline ML Kit OCR…" }
                    bitmap = decodeUprightBitmap(photoFile)

                    val mlKitText = recognizeWithMlKit(bitmap)
                    val firstPass = IdFieldExtractor.extract(mlKitText, parseNativeFields(mlKitText))

                    // Avoid the heavier Gujarati pass unless key fields are missing.
                    val needsGujarati = firstPass.fullName.isBlank() ||
                        firstPass.idNumber.isBlank() ||
                        (firstPass.documentType != "PAN" && firstPass.gender.isBlank())

                    var gujaratiText = ""
                    var gujaratiFailure = ""
                    if (needsGujarati) {
                        runOnUiThread { statusText.text = "Running Gujarati Tesseract fallback…" }
                        try {
                            gujaratiText = recognizeGujarati(bitmap)
                        } catch (error: Exception) {
                            gujaratiFailure = error.message ?: "Gujarati OCR unavailable"
                        }
                    }

                    val recognised = listOf(mlKitText, gujaratiText)
                        .filter { it.isNotBlank() }
                        .distinct()
                        .joinToString("\n\n")
                    val nativeFields = parseNativeFields(recognised)
                    val fields = IdFieldExtractor.extract(recognised, nativeFields)

                    runOnUiThread {
                        fillForm(fields)
                        ocrText.text = recognised.ifBlank { "No readable text found. Try closer focus and better lighting." }
                            .take(12000)
                        statusText.text = when {
                            recognised.isBlank() -> "No text found. Move closer, hold steady and retry."
                            gujaratiText.isNotBlank() -> "Offline OCR complete: ML Kit + Gujarati Tesseract. Verify all fields."
                            gujaratiFailure.isNotBlank() -> "ML Kit complete; Gujarati fallback issue: " + gujaratiFailure
                            else -> "Offline OCR complete: ML Kit. Verify all fields."
                        }
                        captureButton.isEnabled = true
                    }
                } catch (error: Exception) {
                    runOnUiThread {
                        statusText.text = error.message ?: "Scan failed. Please try again."
                        captureButton.isEnabled = true
                    }
                } finally {
                    bitmap?.recycle()
                    photoFile.delete()
                }
            }

            override fun onError(exception: ImageCaptureException) {
                runOnUiThread {
                    statusText.text = "Capture failed: " + (exception.message ?: "Camera error")
                    captureButton.isEnabled = true
                }
            }
        })
    }

    private fun recognizeWithMlKit(bitmap: Bitmap): String {
        val input = InputImage.fromBitmap(bitmap, 0)
        val latin = latinRecognizer?.let { Tasks.await(it.process(input)).text }.orEmpty()

        // Run the more expensive Devanagari model only when the Latin pass
        // has not isolated the key fields. This keeps English/PAN scans fast.
        val firstPass = IdFieldExtractor.extract(latin, parseNativeFields(latin))
        val needsDevanagari = firstPass.fullName.isBlank() ||
            firstPass.idNumber.isBlank() ||
            (firstPass.documentType != "PAN" && firstPass.gender.isBlank())

        val devanagari = if (needsDevanagari) {
            try {
                devanagariRecognizer?.let { Tasks.await(it.process(input)).text }.orEmpty()
            } catch (_: Exception) {
                ""
            }
        } else {
            ""
        }

        return listOf(latin, devanagari)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString("\n")
    }

    private fun recognizeGujarati(bitmap: Bitmap): String {
        val api = tesseract ?: createTesseract().also { tesseract = it }
        api.setImage(bitmap)
        return api.getUTF8Text()?.trim().orEmpty()
    }

    private fun createTesseract(): TessBaseAPI {
        val base = File(filesDir, "tesseract")
        val dataDir = File(base, "tessdata")
        if (!dataDir.exists() && !dataDir.mkdirs()) {
            throw IllegalStateException("Could not create private OCR data directory.")
        }
        val model = File(dataDir, "guj.traineddata")
        if (!model.exists() || model.length() < 500_000L) {
            assets.open("tessdata/guj.traineddata").use { input ->
                model.outputStream().use { output -> input.copyTo(output) }
            }
        }
        if (model.length() < 500_000L) {
            throw IllegalStateException("Gujarati OCR model is incomplete. Reinstall the app.")
        }

        val api = TessBaseAPI()
        if (!api.init(base.absolutePath, "guj")) {
            api.recycle()
            throw IllegalStateException("Could not initialise Gujarati Tesseract.")
        }
        return api
    }

    private fun parseNativeFields(text: String): IdFields {
        if (text.isBlank()) return IdFields()
        return try {
            val json = JSONObject(parseOcrText(text))
            fun value(key: String): String {
                val raw = json.optString(key, "")
                return if (raw == "null") "" else raw
            }
            IdFields(
                documentType = value("documentType").ifBlank { "UNKNOWN" },
                fullName = value("fullName"),
                idNumber = value("idNumber"),
                dateOfBirth = value("dateOfBirth"),
                gender = value("gender"),
                address = value("address")
            )
        } catch (_: Exception) {
            IdFields()
        }
    }

    private fun decodeUprightBitmap(file: File): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalStateException("Captured image could not be decoded.")
        }

        var sample = 1
        while (bounds.outWidth / sample > MAX_OCR_DIMENSION ||
            bounds.outHeight / sample > MAX_OCR_DIMENSION
        ) {
            sample *= 2
        }

        val decoded = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        ) ?: throw IllegalStateException("Could not decode captured image.")

        val exif = ExifInterface(file.absolutePath)
        val orientation = exif.getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
        val rotation = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (rotation == 0f) return decoded

        val matrix = android.graphics.Matrix().apply { postRotate(rotation) }
        val upright = Bitmap.createBitmap(
            decoded, 0, 0, decoded.width, decoded.height, matrix, true
        )
        if (upright !== decoded) decoded.recycle()
        return upright
    }

    private fun fillForm(fields: IdFields) {
        setField("documentType", fields.documentType)
        setField("fullName", fields.fullName)
        setField("idNumber", fields.idNumber)
        setField("dateOfBirth", fields.dateOfBirth)
        setField("gender", fields.gender)
        setField("address", fields.address)
    }

    private fun setField(key: String, value: String) {
        if (value.isNotBlank() && value != "null") inputs[key]?.setText(value)
    }

    override fun onDestroy() {
        latinRecognizer?.close()
        devanagariRecognizer?.close()
        tesseract?.recycle()
        cameraExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

private class CardGuideView(context: android.content.Context) : View(context) {
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * resources.displayMetrics.density
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val margin = 22f * resources.displayMetrics.density
        val width = measuredWidth - margin * 2
        val height = width / 1.586f
        val top = (measuredHeight - height) / 2f
        canvas.drawRoundRect(
            RectF(margin, top, measuredWidth - margin, top + height),
            16f * resources.displayMetrics.density,
            16f * resources.displayMetrics.density,
            guidePaint
        )
    }
}
