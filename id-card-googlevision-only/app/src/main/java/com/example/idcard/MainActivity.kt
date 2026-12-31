package com.example.idcard

import android.Manifest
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    companion object {
        init { System.loadLibrary("idfields") }
        private const val FRONT = "FRONT"
        private const val BACK = "BACK"
        private const val PREFS = "zig_aadhaar_vision"
        private const val MAX_IMAGE_DIMENSION = 2600
    }

    private external fun parseOcrText(text: String, backSide: Boolean): String
    private lateinit var previewView: PreviewView
    private lateinit var captureButton: Button
    private lateinit var statusText: TextView
    private lateinit var gatewayUrl: EditText
    private lateinit var gatewayToken: EditText
    private lateinit var uploadConsent: CheckBox
    private lateinit var scannerScreen: ScrollView
    private lateinit var recordsScreen: ScrollView
    private lateinit var recordsColumn: LinearLayout
    private val fields = linkedMapOf<String, EditText>()
    private var imageCapture: ImageCapture? = null
    private var selectedSide = FRONT
    private var frontPhotoPath = ""
    private var backPhotoPath = ""
    private var detector: YoloCardDetector? = null
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private lateinit var database: IdRecordDatabase

    private val permissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera() else showStatus("Camera permission is required to scan a card.")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFFF7F9FC.toInt()
        window.navigationBarColor = 0xFFF7F9FC.toInt()
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        database = IdRecordDatabase(this)
        buildApp()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED) startCamera()
        else permissionRequest.launch(Manifest.permission.CAMERA)
    }

    private fun buildApp() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFFF7F9FC.toInt())
        }
        val content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))

        scannerScreen = ScrollView(this).apply { isFillViewport = true }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(24))
        }
        scannerScreen.addView(column)
        content.addView(scannerScreen)

        addText(column, "Aadhaar Card Scanner", 24f, 0xFF142033.toInt(), true)
        addText(column, "Google Vision OCR  ·  Zig validation  ·  Private SQL records",
            12f, 0xFF64748B.toInt(), false, 4)

        val cameraCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(12))
            background = rounded(0xFF111827.toInt(), 18)
        }
        column.addView(cameraCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
        }
        val previewFrame = FrameLayout(this).apply {
            addView(previewView, FrameLayout.LayoutParams(-1, -1))
            addView(CardGuide(this@MainActivity), FrameLayout.LayoutParams(-1, -1))
        }
        cameraCard.addView(previewFrame, LinearLayout.LayoutParams(-1, dp(215)))
        addText(cameraCard, "Align the complete card inside the frame",
            12f, 0xFFE2E8F0.toInt(), false, 8)

        addText(column, "CARD SIDE", 11f, 0xFF64748B.toInt(), true, 18)
        val modeGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val front = RadioButton(this).apply { id = View.generateViewId(); text = "Front"; textSize = 14f }
        val back = RadioButton(this).apply { id = View.generateViewId(); text = "Back"; textSize = 14f }
        modeGroup.addView(front)
        modeGroup.addView(back)
        modeGroup.check(front.id)
        column.addView(modeGroup)
        captureButton = Button(this).apply {
            text = "Scan front of Aadhaar"
            isAllCaps = false
            setTextColor(0xFFFFFFFF.toInt())
            background = rounded(0xFF2563EB.toInt(), 14)
            setOnClickListener { captureAndRecognize() }
        }
        modeGroup.setOnCheckedChangeListener { _, checked ->
            selectedSide = if (checked == back.id) BACK else FRONT
            captureButton.text = if (selectedSide == FRONT) "Scan front of Aadhaar" else "Scan back (address only)"
        }
        column.addView(captureButton, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(8) })

        statusText = addText(column, "Ready. Configure your secure OCR gateway to begin.",
            12f, 0xFF475569.toInt(), false, 8)

        addText(column, "GOOGLE CLOUD VISION GATEWAY", 11f, 0xFF64748B.toInt(), true, 20)
        gatewayUrl = addInput(column, "HTTPS gateway URL", "https://your-cloud-run.run.app")
        gatewayUrl.setText(getSharedPreferences(PREFS, MODE_PRIVATE).getString("gateway_url", ""))
        gatewayToken = addInput(column, "Access token", "Gateway bearer token", password = true)
        uploadConsent = CheckBox(this).apply {
            text = "I consent to upload this cropped Aadhaar card image to Google Cloud Vision for OCR."
            textSize = 11f
            setTextColor(0xFF475569.toInt())
        }
        column.addView(uploadConsent, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        addText(column, "REVIEW OCR FIELDS", 11f, 0xFF64748B.toInt(), true, 22)
        addInput(column, "Full name", "Name printed on front")
        addInput(column, "Aadhaar number", "12 digits", digits = true)
        addInput(column, "Date of birth", "DD/MM/YYYY")
        addInput(column, "Gender", "Male / Female / Transgender")
        addInput(column, "Address", "Filled only from the back side", multiline = true)

        val note = TextView(this).apply {
            text = "Aadhaar number format is checked locally; this app does not verify identity with UIDAI. Review OCR values before saving."
            textSize = 11f
            setTextColor(0xFF64748B.toInt())
            setPadding(0, dp(10), 0, dp(4))
        }
        column.addView(note)
        val submit = Button(this).apply {
            text = "Submit and save record"
            isAllCaps = false
            setTextColor(0xFFFFFFFF.toInt())
            background = rounded(0xFF0F766E.toInt(), 14)
            setOnClickListener { submitRecord() }
        }
        column.addView(submit, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(10) })

        recordsScreen = ScrollView(this).apply {
            visibility = View.GONE
            isFillViewport = true
        }
        recordsColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(20))
        }
        recordsScreen.addView(recordsColumn)
        content.addView(recordsScreen)

        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(6), dp(12), dp(8))
            setBackgroundColor(0xFFFFFFFF.toInt())
        }
        nav.addView(navButton("Scanner") { showScanner() }, LinearLayout.LayoutParams(0, dp(48), 1f))
        nav.addView(navButton("Records") { showRecords() }, LinearLayout.LayoutParams(0, dp(48), 1f))
        root.addView(nav)
        setContentView(root)
    }

    private fun navButton(label: String, action: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(0xFF1D4ED8.toInt())
            setOnClickListener { action() }
        }

    private fun showScanner() {
        scannerScreen.visibility = View.VISIBLE
        recordsScreen.visibility = View.GONE
    }

    private fun showRecords() {
        scannerScreen.visibility = View.GONE
        recordsScreen.visibility = View.VISIBLE
        renderRecords()
    }

    private fun renderRecords() {
        recordsColumn.removeAllViews()
        addText(recordsColumn, "Saved Aadhaar Records", 22f, 0xFF142033.toInt(), true)
        addText(recordsColumn, "Stored locally on this device", 12f, 0xFF64748B.toInt(), false, 4)
        val records = database.allRecords()
        if (records.isEmpty()) {
            addText(recordsColumn, "No records saved yet. Scan a card and submit the form.",
                14f, 0xFF64748B.toInt(), false, 24)
            return
        }
        addText(recordsColumn, "PHOTO     NAME / ID / DETAILS", 11f, 0xFF64748B.toInt(), true, 18)
        for (record in records) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = rounded(0xFFFFFFFF.toInt(), 14)
            }
            val photo = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                val file = File(record.frontPhotoPath)
                if (file.exists()) setImageBitmap(BitmapFactory.decodeFile(file.absolutePath))
                else setImageResource(android.R.drawable.ic_menu_report_image)
            }
            row.addView(photo, LinearLayout.LayoutParams(dp(76), dp(76)))
            val detail = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }
            addText(detail, record.fullName.ifBlank { "Name not provided" },
                14f, 0xFF0F172A.toInt(), true)
            addText(detail, "XXXX XXXX " + record.aadhaarNumber.takeLast(4),
                12f, 0xFF475569.toInt(), false, 3)
            addText(detail, listOf(record.dateOfBirth, record.gender).filter { it.isNotBlank() }
                .joinToString("  ·  "), 11f, 0xFF64748B.toInt(), false, 3)
            if (record.address.isNotBlank()) {
                addText(detail, record.address, 11f, 0xFF475569.toInt(), false, 4)
            }
            row.addView(detail, LinearLayout.LayoutParams(0, -2, 1f))
            recordsColumn.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
    }

    private fun captureAndRecognize() {
        val capture = imageCapture
        if (capture == null) { showStatus("Camera is not ready."); return }
        val endpoint = gatewayUrl.text.toString().trim()
        val token = gatewayToken.text.toString().trim()
        if (!endpoint.startsWith("https://", ignoreCase = true) || token.isBlank()) {
            showStatus("Enter the HTTPS Cloud Vision gateway URL and access token.")
            return
        }
        if (!uploadConsent.isChecked) {
            showStatus("Consent is required before uploading the cropped card image for OCR.")
            return
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("gateway_url", endpoint).apply()
        val side = selectedSide
        captureButton.isEnabled = false
        showStatus("Capturing card…")
        val original = File(cacheDir, "capture_" + System.nanoTime() + ".jpg")
        capture.takePicture(
            ImageCapture.OutputFileOptions.Builder(original).build(),
            cameraExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    var full: Bitmap? = null
                    var crop: Bitmap? = null
                    try {
                        full = decodeUpright(original)
                        runOnUiThread { showStatus("Detecting the card boundary with YOLO mini…") }
                        val card = (detector ?: YoloCardDetector(this@MainActivity).also { detector = it })
                            .detectAndCrop(full!!)
                            ?: throw IllegalStateException("Card not detected. Align the full card and try again.")
                        crop = card
                        runOnUiThread { showStatus("Card detected. Running Google Cloud Vision OCR…") }
                        val text = requestCloudVision(card, endpoint, token)
                        if (text.isBlank()) throw IllegalStateException("Cloud Vision returned no readable text.")
                        val result = JSONObject(parseOcrText(text, side == BACK))
                        val imagePath = saveCardImage(card, side)
                        runOnUiThread {
                            if (side == FRONT) {
                                if (frontPhotoPath.isNotBlank()) File(frontPhotoPath).delete()
                                frontPhotoPath = imagePath
                                setIfEmpty("fullName", result.optString("fullName"))
                                setIfEmpty("aadhaar", result.optString("aadhaar"))
                                setIfEmpty("dob", result.optString("dateOfBirth"))
                                setIfEmpty("gender", result.optString("gender"))
                                showStatus("Front OCR complete. Review the extracted front-side fields.")
                            } else {
                                if (backPhotoPath.isNotBlank()) File(backPhotoPath).delete()
                                backPhotoPath = imagePath
                                val address = result.optString("address")
                                if (address.isNotBlank()) fields["address"]?.setText(address)
                                showStatus("Back OCR complete. Only the address field was updated.")
                            }
                            captureButton.isEnabled = true
                            uploadConsent.isChecked = false
                        }
                    } catch (error: Exception) {
                        runOnUiThread {
                            showStatus(error.message ?: "Scan failed. Please retry.")
                            captureButton.isEnabled = true
                            uploadConsent.isChecked = false
                        }
                    } finally {
                        crop?.recycle()
                        full?.recycle()
                        original.delete()
                    }
                }
                override fun onError(exception: ImageCaptureException) {
                    runOnUiThread {
                        showStatus("Capture failed: " + (exception.message ?: "Camera error"))
                        captureButton.isEnabled = true
                        uploadConsent.isChecked = false
                    }
                }
            }
        )
    }

    private fun requestCloudVision(bitmap: Bitmap, endpoint: String, bearer: String): String {
        val bytes = ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
            if (out.size() > 4_800_000) throw IllegalStateException("Card crop exceeds the 5 MB limit.")
            out.toByteArray()
        }
        val connection = (URL(endpoint.trimEnd('/') + "/v1/ocr").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 60_000
            doOutput = true
            setRequestProperty("Authorization", "Bearer " + bearer)
            setRequestProperty("Content-Type", "image/jpeg")
            setRequestProperty("Accept", "application/json")
            setFixedLengthStreamingMode(bytes.size)
        }
        try {
            connection.outputStream.use { it.write(bytes) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val message = runCatching { JSONObject(body).optString("detail") }.getOrNull()
                throw IllegalStateException(message?.takeIf { it.isNotBlank() }
                    ?: "Cloud Vision gateway returned HTTP " + code)
            }
            return JSONObject(body).optString("text", "")
        } finally {
            connection.disconnect()
        }
    }

    private fun saveCardImage(bitmap: Bitmap, side: String): String {
        val directory = File(filesDir, "aadhaar_cards").apply { mkdirs() }
        val file = File(directory, side.lowercase(Locale.ROOT) + "_" + System.currentTimeMillis() + ".jpg")
        file.outputStream().use { output ->
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, output)) {
                throw IllegalStateException("Could not store the card photo.")
            }
        }
        return file.absolutePath
    }

    private fun submitRecord() {
        val name = value("fullName")
        val aadhaar = value("aadhaar").filter { it.isDigit() }
        val dob = value("dob")
        val gender = value("gender")
        val address = value("address")
        if (!aadhaar.matches(Regex("[0-9]{12}"))) {
            showToast("Aadhaar number must be exactly 12 digits.")
            return
        }
        if (frontPhotoPath.isBlank() || !File(frontPhotoPath).exists()) {
            showToast("Scan the front of the Aadhaar card before submitting.")
            return
        }
        try {
            database.insertRecord(name, aadhaar, dob, gender, address, frontPhotoPath, backPhotoPath)
            frontPhotoPath = ""
            backPhotoPath = ""
            fields.values.forEach { it.setText("") }
            showToast("Record saved securely on this device.")
            showRecords()
        } catch (error: Exception) {
            showToast(error.message ?: "Could not save this record.")
        }
    }

    private fun value(key: String): String = fields[key]?.text?.toString()?.trim().orEmpty()
    private fun setIfEmpty(key: String, value: String) {
        if (value.isNotBlank() && fields[key]?.text?.isBlank() == true) fields[key]?.setText(value)
    }

    private fun decodeUpright(file: File): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) error("Captured image could not be decoded.")
        var sample = 1
        while (bounds.outWidth / sample > MAX_IMAGE_DIMENSION ||
            bounds.outHeight / sample > MAX_IMAGE_DIMENSION) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: error("Could not decode captured photo.")
        val orientation = ExifInterface(file.absolutePath)
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        val rotation = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (rotation == 0f) return bitmap
        val matrix = android.graphics.Matrix().apply { postRotate(rotation) }
        val upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (upright !== bitmap) bitmap.recycle()
        return upright
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val capture = ImageCapture.Builder()
                    .setTargetRotation(previewView.display?.rotation ?: android.view.Surface.ROTATION_0)
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setJpegQuality(94)
                    .build()
                imageCapture = capture
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                showStatus("Camera ready. Select Front or Back and scan.")
            } catch (error: Exception) {
                showStatus("Camera error: " + (error.message ?: "Unable to start camera"))
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun addInput(
        parent: LinearLayout, label: String, hint: String,
        digits: Boolean = false, multiline: Boolean = false, password: Boolean = false
    ): EditText {
        addText(parent, label, 12f, 0xFF334155.toInt(), true, 10)
        val input = EditText(this).apply {
            this.hint = hint
            textSize = 14f
            setTextColor(0xFF0F172A.toInt())
            setHintTextColor(0xFF94A3B8.toInt())
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(0xFFFFFFFF.toInt(), 10)
            inputType = when {
                password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                digits -> InputType.TYPE_CLASS_NUMBER
                multiline -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                else -> InputType.TYPE_CLASS_TEXT
            }
            if (multiline) { minLines = 3; maxLines = 5; gravity = Gravity.TOP }
            else setSingleLine(true)
        }
        parent.addView(input, LinearLayout.LayoutParams(-1, if (multiline) dp(100) else dp(48))
            .apply { topMargin = dp(4) })
        when (label) {
            "Full name" -> fields["fullName"] = input
            "Aadhaar number" -> fields["aadhaar"] = input
            "Date of birth" -> fields["dob"] = input
            "Gender" -> fields["gender"] = input
            "Address" -> fields["address"] = input
        }
        return input
    }

    private fun addText(
        parent: LinearLayout, text: String, size: Float, color: Int,
        bold: Boolean, topMargin: Int = 0
    ): TextView {
        val view = TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        parent.addView(view, LinearLayout.LayoutParams(-1, -2).apply {
            if (topMargin > 0) this.topMargin = dp(topMargin)
        })
        return view
    }

    private fun rounded(color: Int, radius: Int) =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    private fun showStatus(message: String) {
        if (::statusText.isInitialized) statusText.text = message
    }
    private fun showToast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        detector?.close()
        cameraExecutor.shutdownNow()
        database.close()
        super.onDestroy()
    }
}

private class CardGuide(context: android.content.Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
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
        canvas.drawRoundRect(RectF(margin, top, measuredWidth - margin, top + height),
            16f * resources.displayMetrics.density, 16f * resources.displayMetrics.density, paint)
    }
}
