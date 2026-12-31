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
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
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
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    companion object {
        init { System.loadLibrary("idfields") }
        private const val MAX_IMAGE_DIMENSION = 2500
        private const val PREFS_NAME = "zig_id_scanner_settings"
        private const val MODE_OFFLINE = "offline"
        private const val MODE_ONLINE = "online"
    }

    private external fun parseOcrText(text: String): String

    private lateinit var previewView: PreviewView
    private lateinit var statusText: TextView
    private lateinit var captureButton: Button
    private lateinit var ocrText: TextView
    private lateinit var modeGroup: RadioGroup
    private lateinit var onlineOptions: LinearLayout
    private lateinit var backendUrlInput: EditText
    private lateinit var gatewayTokenInput: EditText
    private lateinit var onlineConsent: CheckBox
    private val inputs = linkedMapOf<String, EditText>()
    private var imageCapture: ImageCapture? = null
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private var latinRecognizer: TextRecognizer? = null
    private var devanagariRecognizer: TextRecognizer? = null
    private var cardDetector: YoloCardDetector? = null
    private var scanMode = MODE_OFFLINE

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera()
            else if (::statusText.isInitialized) {
                statusText.text = "Camera permission is required to scan an ID card."
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFF101827.toInt()
        window.navigationBarColor = 0xFF101827.toInt()
        latinRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        devanagariRecognizer = TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
        scanMode = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .getString("ocr_mode", MODE_OFFLINE) ?: MODE_OFFLINE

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

        addText(column, "Zig ID Scanner", 25f, 0xFF142033.toInt(), true)
        addText(
            column,
            "YOLO nano card detection followed by ML Kit or Google Cloud Vision OCR.",
            13f, 0xFF64748B.toInt(), false, 8
        )

        val cameraFrame = FrameLayout(this).apply { setBackgroundColor(0xFF0F172A.toInt()) }
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
        }
        cameraFrame.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        cameraFrame.addView(CardGuideView(this), FrameLayout.LayoutParams(-1, -1))
        column.addView(cameraFrame, LinearLayout.LayoutParams(-1, dp(235)).apply { topMargin = dp(16) })
        addText(
            column,
            "Hold one ID card fully in view. YOLO detects its boundary; OCR runs only on the detected crop.",
            12f, 0xFF64748B.toInt(), false, 8
        )

        addText(column, "OCR MODE", 11f, 0xFF64748B.toInt(), true, 18)
        modeGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val offline = RadioButton(this).apply {
            id = View.generateViewId()
            text = "Offline — ML Kit (English / Hindi)"
            textSize = 14f
        }
        val online = RadioButton(this).apply {
            id = View.generateViewId()
            text = "Online — Google Cloud Vision (Gujarati and other scripts)"
            textSize = 14f
        }
        modeGroup.addView(offline)
        modeGroup.addView(online)
        column.addView(modeGroup, LinearLayout.LayoutParams(-1, -2))
        modeGroup.check(if (scanMode == MODE_ONLINE) online.id else offline.id)

        onlineOptions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(0xFFE8EEF8.toInt())
            visibility = if (scanMode == MODE_ONLINE) View.VISIBLE else View.GONE
        }
        addText(
            onlineOptions,
            "Online mode uploads only the YOLO-cropped card image to your configured Google Cloud Vision gateway. Consent is required for each scan.",
            12f, 0xFF334155.toInt(), false
        )
        backendUrlInput = addInput(
            onlineOptions, "Cloud Run gateway URL", "https://your-cloud-run-service.run.app"
        )
        backendUrlInput.setText(
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getString("backend_url", "") ?: ""
        )
        gatewayTokenInput = addInput(
            onlineOptions, "Gateway bearer token", "Paste token from Secret Manager"
        )
        gatewayTokenInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        onlineConsent = CheckBox(this).apply {
            text = "I agree to upload the cropped ID-card image for this online OCR scan."
            textSize = 12f
            setTextColor(0xFF334155.toInt())
        }
        onlineOptions.addView(onlineConsent, LinearLayout.LayoutParams(-1, -2))
        column.addView(onlineOptions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        modeGroup.setOnCheckedChangeListener { _, checkedId ->
            scanMode = if (checkedId == online.id) MODE_ONLINE else MODE_OFFLINE
            onlineOptions.visibility = if (scanMode == MODE_ONLINE) View.VISIBLE else View.GONE
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                .putString("ocr_mode", scanMode).apply()
            updateCaptureButtonLabel()
        }

        captureButton = Button(this).apply {
            isAllCaps = false
            textSize = 15f
            setTextColor(0xFFFFFFFF.toInt())
            backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF2563EB.toInt())
            setOnClickListener { captureAndExtract() }
        }
        column.addView(captureButton, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(12) })
        updateCaptureButtonLabel()

        statusText = addText(column, "Starting camera…", 12f, 0xFF475569.toInt(), false, 10)
        addText(column, "REVIEW EXTRACTED DETAILS", 11f, 0xFF64748B.toInt(), true, 22)
        addText(
            column,
            "Existing values are preserved. Back-side scans update only the address field.",
            12f, 0xFF64748B.toInt(), false, 4
        )
        inputs["documentType"] = addInput(column, "Document type", "Aadhaar / PAN / Voter ID / Driving licence")
        inputs["fullName"] = addInput(column, "Full name", "Name")
        inputs["idNumber"] = addInput(column, "ID number", "Identification number")
        inputs["dateOfBirth"] = addInput(column, "Date of birth", "DD/MM/YYYY")
        inputs["gender"] = addInput(column, "Gender", "Gender")
        inputs["address"] = addInput(column, "Address", "Address", multiline = true)

        addText(column, "RECOGNISED TEXT", 11f, 0xFF64748B.toInt(), true, 22)
        ocrText = TextView(this).apply {
            text = "Recognised text will appear here after scanning."
            textSize = 12f
            setTextColor(0xFF334155.toInt())
            setBackgroundColor(0xFFFFFFFF.toInt())
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        column.addView(ocrText, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun updateCaptureButtonLabel() {
        if (::captureButton.isInitialized) {
            captureButton.text = if (scanMode == MODE_ONLINE) {
                "Detect card and scan online"
            } else {
                "Detect card and scan offline"
            }
        }
    }

    private fun addText(
        parent: LinearLayout, value: String, size: Float, color: Int,
        bold: Boolean, topMargin: Int = 0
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
        parent: LinearLayout, label: String, hint: String, multiline: Boolean = false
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
                    InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            } else setSingleLine(true)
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
                statusText.text = "Ready — show the full card inside the camera view."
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
        val isOnline = scanMode == MODE_ONLINE
        val gatewayUrl = backendUrlInput.text.toString().trim()
        val gatewayToken = gatewayTokenInput.text.toString().trim()
        if (isOnline) {
            if (!gatewayUrl.startsWith("https://", ignoreCase = true) || gatewayToken.isBlank()) {
                statusText.text = "Enter your HTTPS Cloud Run gateway URL and bearer token."
                return
            }
            if (!onlineConsent.isChecked) {
                statusText.text = "Confirm upload consent before using Online mode."
                return
            }
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                .putString("backend_url", gatewayUrl).apply()
        }

        captureButton.isEnabled = false
        statusText.text = "Capturing card…"
        val photoFile = File(cacheDir, "id-card-" + System.nanoTime() + ".jpg")
        val options = ImageCapture.OutputFileOptions.Builder(photoFile).build()

        capture.takePicture(options, cameraExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                var fullBitmap: Bitmap? = null
                var cardBitmap: Bitmap? = null
                try {
                    runOnUiThread { statusText.text = "Detecting ID card with YOLO nano…" }
                    val capturedBitmap = decodeUprightBitmap(photoFile)
                    fullBitmap = capturedBitmap
                    val detector = cardDetector ?: YoloCardDetector(this@MainActivity).also { cardDetector = it }
                    val detectedCard = detector.detectAndCrop(capturedBitmap)
                        ?: throw IllegalStateException("No ID card detected. Move the full card into view and retry.")
                    cardBitmap = detectedCard

                    runOnUiThread {
                        statusText.text = if (isOnline) {
                            "Card detected. Running Google Cloud Vision…"
                        } else {
                            "Card detected. Running offline ML Kit OCR…"
                        }
                    }
                    val recognised = if (isOnline) {
                        recognizeOnline(detectedCard, gatewayUrl, gatewayToken)
                    } else {
                        recognizeOffline(detectedCard)
                    }
                    if (recognised.isBlank()) {
                        throw IllegalStateException("No readable text found on the detected card. Improve focus and lighting.")
                    }

                    val nativeFields = parseNativeFields(recognised)
                    val fields = IdFieldExtractor.extract(recognised, nativeFields)
                    runOnUiThread {
                        fillForm(fields)
                        ocrText.text = recognised.take(12000)
                        statusText.text = when {
                            fields.addressOnlySide -> "Back side detected. Only the address field was updated."
                            isOnline -> "Online OCR complete (Google Cloud Vision). Existing form values were preserved."
                            else -> "Offline ML Kit OCR complete. Gujarati-script OCR requires Online mode."
                        }
                        captureButton.isEnabled = true
                        onlineConsent.isChecked = false
                    }
                } catch (error: Exception) {
                    runOnUiThread {
                        statusText.text = error.message ?: "Scan failed. Please try again."
                        captureButton.isEnabled = true
                        onlineConsent.isChecked = false
                    }
                } finally {
                    cardBitmap?.recycle()
                    fullBitmap?.recycle()
                    photoFile.delete()
                }
            }

            override fun onError(exception: ImageCaptureException) {
                runOnUiThread {
                    statusText.text = "Capture failed: " + (exception.message ?: "Camera error")
                    captureButton.isEnabled = true
                    onlineConsent.isChecked = false
                }
            }
        })
    }

    private fun recognizeOffline(bitmap: Bitmap): String {
        val input = InputImage.fromBitmap(bitmap, 0)
        val latin = latinRecognizer?.let { Tasks.await(it.process(input)).text }.orEmpty()
        val initialFields = IdFieldExtractor.extract(latin)
        val needsDevanagari = initialFields.fullName.isBlank() ||
            initialFields.idNumber.isBlank() ||
            (initialFields.documentType != "PAN" && initialFields.gender.isBlank())
        val devanagari = if (needsDevanagari) {
            try {
                devanagariRecognizer?.let { Tasks.await(it.process(input)).text }.orEmpty()
            } catch (_: Exception) {
                ""
            }
        } else ""
        return listOf(latin, devanagari).filter { it.isNotBlank() }
            .distinct().joinToString("\n")
    }

    private fun recognizeOnline(bitmap: Bitmap, gatewayUrl: String, token: String): String {
        val bytes = ByteArrayOutputStream().use { output ->
            var quality = 90
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)
            var result = output.toByteArray()
            while (result.size > 4_500_000 && quality > 70) {
                quality -= 5
                output.reset()
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)
                result = output.toByteArray()
            }
            if (result.size > 5 * 1024 * 1024) {
                throw IllegalStateException("Cropped card image is too large for the Online OCR gateway.")
            }
            result
        }
        val connection = (URL(gatewayUrl.trimEnd('/') + "/v1/ocr").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 60000
            doOutput = true
            setRequestProperty("Authorization", "Bearer " + token)
            setRequestProperty("Content-Type", "image/jpeg")
            setRequestProperty("Accept", "application/json")
            setFixedLengthStreamingMode(bytes.size)
        }
        try {
            connection.outputStream.use { it.write(bytes) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val detail = try {
                    JSONObject(response).optString("detail", "Cloud Vision request failed.")
                } catch (_: Exception) {
                    "Cloud Vision request failed with HTTP " + code
                }
                throw IllegalStateException(detail)
            }
            return JSONObject(response).optString("text", "").trim()
        } finally {
            connection.disconnect()
        }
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
        while (bounds.outWidth / sample > MAX_IMAGE_DIMENSION ||
            bounds.outHeight / sample > MAX_IMAGE_DIMENSION
        ) sample *= 2
        val decoded = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        ) ?: throw IllegalStateException("Could not decode captured image.")

        val exif = ExifInterface(file.absolutePath)
        val orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        val rotation = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (rotation == 0f) return decoded
        val matrix = android.graphics.Matrix().apply { postRotate(rotation) }
        val upright = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (upright !== decoded) decoded.recycle()
        return upright
    }

    private fun fillForm(fields: IdFields) {
        if (fields.addressOnlySide) {
            // Back-side scans may replace only the address field.
            setField("address", fields.address, overwrite = true)
            return
        }
        // Front-side scans fill empty fields only, preserving manual edits and existing values.
        setField("documentType", fields.documentType)
        setField("fullName", fields.fullName)
        setField("idNumber", fields.idNumber)
        setField("dateOfBirth", fields.dateOfBirth)
        setField("gender", fields.gender)
        setField("address", fields.address)
    }

    private fun setField(key: String, value: String, overwrite: Boolean = false) {
        if (value.isBlank() || value == "null") return
        val input = inputs[key] ?: return
        if (overwrite || input.text.toString().isBlank()) input.setText(value)
    }

    override fun onDestroy() {
        latinRecognizer?.close()
        devanagariRecognizer?.close()
        cardDetector?.close()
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
