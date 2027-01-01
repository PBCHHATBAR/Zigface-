package com.example.aadhaarscanner

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.PointF
import android.media.FaceDetector
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.ArrayAdapter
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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    companion object {
        init {
            System.loadLibrary("aadhaarfields")
            System.loadLibrary("ocria")
        }
        private const val MAX_IMAGE_DIMENSION = 2500
        private const val OCRIA_REVISION = "53d45fe6803a568deedb081550c2fdb97cc99f97"
        private val OCRIA_MODEL_FILES = listOf(
            "LICENSE",
            "det.onnx",
            "det.meta.json",
            "router.onnx",
            "rec_latin.onnx",
            "rec_latin.charset.json",
            "rec_cjk.onnx",
            "rec_cjk.charset.json",
            "rec_rtl.onnx",
            "rec_rtl.charset.json",
            "rec_rtl.meta.json",
            "rec_world.onnx",
            "rec_world.charset.json"
        )
    }

    private external fun parseOcrText(text: String): String
    private external fun nativeInitOcria(modelDirectory: String, runtimePath: String): String
    private external fun nativeReadOcriaRgb(rgb: ByteArray, width: Int, height: Int): String

    private lateinit var store: SecureRecordStore
    private lateinit var previewView: PreviewView
    private lateinit var captureButton: Button
    private lateinit var statusText: TextView
    private lateinit var sideFrontButton: Button
    private lateinit var sideBackButton: Button
    private lateinit var recordsList: LinearLayout
    private lateinit var scannerPage: ScrollView
    private lateinit var recordsPage: ScrollView
    private val fields = linkedMapOf<String, EditText>()
    private lateinit var genderSpinner: Spinner

    private var imageCapture: ImageCapture? = null
    private var detector: YoloCardDetector? = null
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val ocrExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    @Volatile private var ocrReady = false
    private var currentSide = "FRONT"
    private var frontPhoto: Bitmap? = null
    private var backPhoto: Bitmap? = null
    private var portraitPhoto: Bitmap? = null

    private val cameraPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera()
        else statusText.text = "Camera access is needed to scan the Aadhaar card."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(247, 249, 252)
        window.navigationBarColor = Color.WHITE
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        store = SecureRecordStore(this)
        buildApp()
        initializeOcria()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) startCamera() else cameraPermission.launch(Manifest.permission.CAMERA)
    }

    private fun buildApp() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(247, 249, 252))
        }
        val contentFrame = FrameLayout(this)
        root.addView(contentFrame, LinearLayout.LayoutParams(-1, 0, 1f))
        scannerPage = createScannerPage()
        recordsPage = createRecordsPage()
        contentFrame.addView(scannerPage, FrameLayout.LayoutParams(-1, -1))
        contentFrame.addView(recordsPage, FrameLayout.LayoutParams(-1, -1))
        recordsPage.visibility = View.GONE

        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(7), dp(10), dp(7))
            setBackgroundColor(Color.WHITE)
            elevation = dp(8).toFloat()
        }
        val scanTab = navButton("⌖  Scanner")
        val savedTab = navButton("▤  Records")
        nav.addView(scanTab, LinearLayout.LayoutParams(0, dp(48), 1f))
        nav.addView(savedTab, LinearLayout.LayoutParams(0, dp(48), 1f))
        scanTab.setOnClickListener { showTab(false, scanTab, savedTab) }
        savedTab.setOnClickListener { showTab(true, scanTab, savedTab) }
        root.addView(nav, LinearLayout.LayoutParams(-1, dp(62)))
        setContentView(root)
        updateSideButtons()
        refreshRecords()
    }

    private fun createScannerPage(): ScrollView {
        val scroll = ScrollView(this).apply { clipToPadding = false }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(22))
        }
        scroll.addView(page)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleColumn.addView(text("Aadhaar Scanner", 24f, "#132238", true))
        titleColumn.addView(text("YOLO Nano isolation  ·  OCRia Nano  ·  Zig validation", 12f, "#718096"))
        header.addView(titleColumn, LinearLayout.LayoutParams(0, -2, 1f))
        page.addView(header)

        val previewCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            rounded(this, Color.rgb(18, 31, 51), 22)
        }
        val cameraFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(10, 19, 34))
        }
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
        }
        cameraFrame.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        cameraFrame.addView(CardGuideView(this), FrameLayout.LayoutParams(-1, -1))
        previewCard.addView(cameraFrame, LinearLayout.LayoutParams(-1, dp(226)))
        val previewCaption = text("Align the complete card inside the frame", 12f, "#E5EDF8")
        previewCaption.gravity = Gravity.CENTER
        previewCaption.setPadding(0, dp(10), 0, dp(3))
        previewCard.addView(previewCaption)
        page.addView(previewCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })

        val sideRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(15), 0, dp(8))
        }
        sideFrontButton = navButton("Front side")
        sideBackButton = navButton("Back side")
        sideRow.addView(sideFrontButton, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
            marginEnd = dp(6)
        })
        sideRow.addView(sideBackButton, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
            marginStart = dp(6)
        })
        sideFrontButton.setOnClickListener { currentSide = "FRONT"; updateSideButtons() }
        sideBackButton.setOnClickListener { currentSide = "BACK"; updateSideButtons() }
        page.addView(sideRow)

        statusText = text("Ready. Select the card side, then scan.", 13f, "#526277")
        statusText.setPadding(dp(3), dp(7), dp(3), dp(8))
        page.addView(statusText)

        page.addView(text(
            "Offline OCR: the cropped card is processed on this device. No card image or OCR text is uploaded.",
            12f, "#526277"
        ).apply { setPadding(dp(2), dp(5), dp(2), dp(5)) })

        captureButton = primaryButton("Scan with OCRia Nano")
        captureButton.isEnabled = false
        page.addView(captureButton, LinearLayout.LayoutParams(-1, dp(52)).apply {
            topMargin = dp(8)
        })
        captureButton.setOnClickListener { captureAndRead() }

        page.addView(sectionTitle("AUTOFILLED DETAILS"))
        val formCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            rounded(this, Color.WHITE, 18)
        }
        addField(formCard, "Full name", "Enter name printed on Aadhaar", "name")
        addField(formCard, "Aadhaar number (12 digits)", "12-digit number", "aadhaar",
            InputType.TYPE_CLASS_NUMBER, 1)
        fields["aadhaar"]?.filters = arrayOf(InputFilter.LengthFilter(12))
        addField(formCard, "Date of birth", "DD/MM/YYYY", "dob")
        formCard.addView(text("Gender", 12f, "#53647A", true).apply {
            setPadding(0, dp(10), 0, dp(5))
        })
        genderSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("Select gender", "Male", "Female", "Other")
            )
            setBackgroundColor(Color.rgb(247, 249, 252))
        }
        formCard.addView(genderSpinner, LinearLayout.LayoutParams(-1, dp(48)))
        addField(formCard, "Address (back side)", "Scan the back side to fill address", "address",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, 4)
        page.addView(formCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        val submit = primaryButton("Save Aadhaar record")
        page.addView(submit, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(16) })
        submit.setOnClickListener { saveRecord() }

        page.addView(text(
            "Records are encrypted on this device. The list displays a masked Aadhaar number. " +
                "OCR and Aadhaar field validation run locally.",
            11f, "#7A8798"
        ).apply { setPadding(dp(2), dp(12), dp(2), 0) })
        return scroll
    }

    private fun createRecordsPage(): ScrollView {
        val scroll = ScrollView(this)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(22))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(text("Saved records", 24f, "#132238", true))
        titles.addView(text("Encrypted local SQL table", 12f, "#718096"))
        header.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        val refresh = smallButton("↻")
        header.addView(refresh, LinearLayout.LayoutParams(dp(48), dp(44)))
        refresh.setOnClickListener { refreshRecords() }
        page.addView(header)
        page.addView(sectionTitle("PHOTO  ·  PERSON  ·  DOB  ·  GENDER  ·  AADHAAR"))
        recordsList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(recordsList, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
        scroll.addView(page)
        return scroll
    }

    private fun showTab(records: Boolean, scanButton: Button, recordsButton: Button) {
        scannerPage.visibility = if (records) View.GONE else View.VISIBLE
        recordsPage.visibility = if (records) View.VISIBLE else View.GONE
        setNavSelected(scanButton, !records)
        setNavSelected(recordsButton, records)
        if (records) refreshRecords()
    }

    private fun setNavSelected(button: Button, selected: Boolean) {
        button.setTextColor(if (selected) Color.rgb(37, 99, 235) else Color.rgb(103, 116, 134))
        button.setBackgroundColor(if (selected) Color.rgb(235, 242, 255) else Color.WHITE)
    }

    private fun updateSideButtons() {
        if (!::sideFrontButton.isInitialized) return
        setNavSelected(sideFrontButton, currentSide == "FRONT")
        setNavSelected(sideBackButton, currentSide == "BACK")
        if (::statusText.isInitialized) {
            statusText.text = if (currentSide == "FRONT") {
                "Front side: name, Aadhaar number, DOB and gender are filled only when empty."
            } else {
                "Back side: only the address field will be updated."
            }
        }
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
                    .setTargetRotation(android.view.Surface.ROTATION_0)
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setJpegQuality(93)
                    .build()
                imageCapture = capture
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                statusText.text = if (ocrReady) {
                    "Camera ready. Align the card, then scan."
                } else {
                    "Camera ready. Loading the offline OCR model…"
                }
            } catch (error: Exception) {
                statusText.text = "Camera error: " + (error.message ?: "Unable to start camera.")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun initializeOcria() {
        captureButton.isEnabled = false
        statusText.text = "Preparing offline OCRia Nano model…"
        ocrExecutor.execute {
            try {
                val modelDir = prepareOcriaModelFiles()
                val runtime = File(applicationInfo.nativeLibraryDir, "libonnxruntime.so")
                check(runtime.isFile) {
                    "ONNX Runtime library was not packaged. Rebuild the APK with the OCRia workflow."
                }
                val result = nativeInitOcria(modelDir.absolutePath, runtime.absolutePath)
                check(result == "OK") { result.removePrefix("ERROR: ") }
                ocrReady = true
                runOnUiThread {
                    captureButton.isEnabled = true
                    statusText.text = "Offline OCR ready. Select a card side and scan."
                }
            } catch (error: Exception) {
                ocrReady = false
                runOnUiThread {
                    captureButton.isEnabled = false
                    statusText.text = "OCR model initialization failed: " +
                        (error.message ?: "Unknown model error.")
                }
            }
        }
    }

    private fun prepareOcriaModelFiles(): File {
        val directory = File(filesDir, "ocria-nano-1")
        val revisionFile = File(directory, ".revision")
        val ready = revisionFile.isFile &&
            revisionFile.readText().trim() == OCRIA_REVISION &&
            OCRIA_MODEL_FILES.all { File(directory, it).isFile && File(directory, it).length() > 0L }

        if (!ready) {
            directory.deleteRecursively()
            check(directory.mkdirs() || directory.isDirectory) {
                "Could not create the private OCR model directory."
            }
            OCRIA_MODEL_FILES.forEach { name ->
                assets.open("ocria-nano-1/$name").use { input ->
                    File(directory, name).outputStream().use { output -> input.copyTo(output) }
                }
            }
            revisionFile.writeText(OCRIA_REVISION)
        }
        return directory
    }

    private fun recognizeOcria(bitmap: Bitmap): String {
        require(bitmap.width > 0 && bitmap.height > 0) { "The isolated card image is empty." }
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val rgb = ByteArray(pixels.size * 3)
        var offset = 0
        for (pixel in pixels) {
            rgb[offset++] = ((pixel shr 16) and 0xff).toByte()
            rgb[offset++] = ((pixel shr 8) and 0xff).toByte()
            rgb[offset++] = (pixel and 0xff).toByte()
        }
        val text = nativeReadOcriaRgb(rgb, bitmap.width, bitmap.height).trim()
        if (text.startsWith("[OCR_ERROR]")) {
            throw IllegalStateException(text.removePrefix("[OCR_ERROR]").trim())
        }
        return text
    }

    private fun captureAndRead() {
        val capture = imageCapture
        if (capture == null) {
            statusText.text = "Camera is not ready yet."
            return
        }
        if (!ocrReady) {
            statusText.text = "Offline OCR is still loading. Scan will be enabled when ready."
            return
        }

        val side = currentSide
        captureButton.isEnabled = false
        statusText.text = "Capturing " + side.lowercase(Locale.ROOT) + " side…"
        val file = File(cacheDir, "aadhaar-capture-" + System.nanoTime() + ".jpg")
        val options = ImageCapture.OutputFileOptions.Builder(file).build()
        capture.takePicture(options, cameraExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                var source: Bitmap? = null
                var card: Bitmap? = null
                try {
                    source = decodeUpright(file)
                    runOnUiThread { statusText.text = "Detecting card boundary with YOLO nano…" }
                    card = (detector ?: YoloCardDetector(this@MainActivity).also { detector = it })
                        .detectAndCrop(source)
                        ?: throw IllegalStateException("Card not detected. Place the complete card inside the frame and retry.")

                    if (side == "FRONT") {
                        frontPhoto?.recycle()
                        frontPhoto = card.copy(Bitmap.Config.ARGB_8888, false)
                        portraitPhoto?.recycle()
                        portraitPhoto = extractPortrait(card)
                    } else {
                        backPhoto?.recycle()
                        backPhoto = card.copy(Bitmap.Config.ARGB_8888, false)
                    }

                    runOnUiThread { statusText.text = "Card isolated. Running offline OCRia Nano…" }
                    val recognised = recognizeOcria(card)
                    if (recognised.isBlank()) throw IllegalStateException("OCRia Nano found no readable text.")
                    val tagged = if (side == "BACK") "[SIDE:BACK]\n" + recognised else recognised
                    val parsed = JSONObject(parseOcrText(tagged))
                    runOnUiThread {
                        applyParsedFields(parsed, side)
                        statusText.text = if (side == "BACK") {
                            "Back-side OCR complete. Address only was updated."
                        } else {
                            val valid = parsed.optBoolean("aadhaarValid", false)
                            if (valid) "Front-side OCR complete. Check the autofilled fields before saving."
                            else "OCR complete, but no valid 12-digit Aadhaar pattern was found. Review the number manually."
                        }
                        captureButton.isEnabled = true
                    }
                } catch (error: Exception) {
                    runOnUiThread {
                        statusText.text = error.message ?: "Scan failed. Please retry."
                        captureButton.isEnabled = ocrReady
                    }
                } finally {
                    source?.recycle()
                    card?.recycle()
                    file.delete()
                }
            }

            override fun onError(exception: ImageCaptureException) {
                runOnUiThread {
                    statusText.text = "Camera capture failed: " + (exception.message ?: "Unknown error.")
                    captureButton.isEnabled = ocrReady
                }
            }
        })
    }

    private fun applyParsedFields(parsed: JSONObject, side: String) {
        if (side == "BACK" || parsed.optBoolean("isBackSide", false)) {
            val address = parsed.optString("address", "").trim()
            if (address.isNotBlank()) fields["address"]?.setText(address)
            return
        }
        val number = parsed.optString("idNumber", "").filter { it in '0'..'9' }
        if (parsed.optBoolean("aadhaarValid", false) && number.length == 12) {
            fillIfEmpty("aadhaar", number)
        }
        fillIfEmpty("name", parsed.optString("fullName", ""))
        fillIfEmpty("dob", parsed.optString("dateOfBirth", ""))
        val gender = parsed.optString("gender", "")
        if (gender.isNotBlank() && genderSpinner.selectedItemPosition == 0) {
            val index = when (gender.lowercase(Locale.ROOT)) {
                "male" -> 1
                "female" -> 2
                else -> 3
            }
            genderSpinner.setSelection(index)
        }
    }

    private fun fillIfEmpty(key: String, value: String) {
        val input = fields[key] ?: return
        if (value.isNotBlank() && input.text.toString().isBlank()) input.setText(value)
    }

    private fun recognizeGoogleVision(bitmap: Bitmap): String {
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
            require(result.size <= 5 * 1024 * 1024) { "Cropped image is larger than the 5 MB OCR limit." }
            result
        }
        val connection = (URL(gatewayUrl + "/v1/ocr").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 60_000
            doOutput = true
            setRequestProperty("Authorization", "Bearer " + gatewayToken)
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
                    JSONObject(response).optString("detail", "Google Vision request failed.")
                } catch (_: Exception) {
                    "Google Vision request failed with HTTP " + code
                }
                throw IllegalStateException(detail)
            }
            return JSONObject(response).optString("text", "").trim()
        } finally {
            connection.disconnect()
        }
    }

    private fun decodeUpright(file: File): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Captured photo could not be decoded." }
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
        ) ?: throw IllegalStateException("Could not decode camera photo.")
        val orientation = ExifInterface(file.absolutePath)
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        val angle = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (angle == 0f) return decoded
        val matrix = android.graphics.Matrix().apply { postRotate(angle) }
        val upright = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (upright !== decoded) decoded.recycle()
        return upright
    }

    /**
     * Uses Android's built-in face detector (not ML Kit) to create a portrait thumbnail.
     * If no face is found, retain a small card crop as the row thumbnail.
     */
    private fun extractPortrait(card: Bitmap): Bitmap {
        return try {
            val width = if (card.width % 2 == 0) card.width else card.width - 1
            val height = card.height
            val even = if (width == card.width) card else Bitmap.createBitmap(card, 0, 0, width, height)
            val rgb = even.copy(Bitmap.Config.RGB_565, true)
            val detector = FaceDetector(rgb.width, rgb.height, 4)
            val faces = arrayOfNulls<FaceDetector.Face>(4)
            val count = detector.findFaces(rgb, faces)
            (if (count > 0 && faces[0] != null) {
                val face = faces[0]!!
                val midpoint = PointF()
                face.getMidPoint(midpoint)
                val eye = max(12f, face.eyesDistance())
                val cropWidth = eye * 3.3f
                val left = (midpoint.x - cropWidth / 2f).roundToInt().coerceIn(0, rgb.width - 1)
                val top = (midpoint.y - eye * 1.35f).roundToInt().coerceIn(0, rgb.height - 1)
                val right = (midpoint.x + cropWidth / 2f).roundToInt().coerceIn(left + 1, rgb.width)
                val bottom = (midpoint.y + eye * 2.85f).roundToInt().coerceIn(top + 1, rgb.height)
                Bitmap.createBitmap(card, left, top, right - left, bottom - top)
            } else {
                Bitmap.createScaledBitmap(card, minOf(340, card.width), max(1, card.height * minOf(340, card.width) / card.width), true)
            }).also {
                rgb.recycle()
                if (even !== card) even.recycle()
            }
        } catch (_: Exception) {
            Bitmap.createScaledBitmap(card, minOf(340, card.width), max(1, card.height * minOf(340, card.width) / card.width), true)
        }
    }

    private fun saveRecord() {
        try {
            val aadhaar = fields["aadhaar"]?.text?.toString()?.filter { it in '0'..'9' }.orEmpty()
            if (aadhaar.length != 12) {
                toast("Aadhaar number must contain exactly 12 digits.")
                return
            }
            val name = fields["name"]?.text?.toString()?.trim().orEmpty()
            val dob = fields["dob"]?.text?.toString()?.trim().orEmpty()
            val gender = if (genderSpinner.selectedItemPosition == 0) "" else genderSpinner.selectedItem.toString()
            val address = fields["address"]?.text?.toString()?.trim().orEmpty()
            if (frontPhoto == null && backPhoto == null) {
                toast("Scan at least one side of the Aadhaar card before saving.")
                return
            }
            store.save(name, aadhaar, dob, gender, address, portraitPhoto, frontPhoto, backPhoto)
            toast("Record securely saved to the local SQL table.")
            refreshRecords()
        } catch (error: Exception) {
            toast(error.message ?: "Could not save the record.")
        }
    }

    private fun refreshRecords() {
        if (!::recordsList.isInitialized) return
        recordsList.removeAllViews()
        val rows = try { store.records() } catch (error: Exception) {
            recordsList.addView(text("Could not decrypt records: " + (error.message ?: "vault error"), 13f, "#B42318"))
            return
        }
        if (rows.isEmpty()) {
            recordsList.addView(text("No records yet. Scan a card and tap Save Aadhaar record.", 13f, "#7A8798"))
            return
        }
        rows.forEach { record ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(10), dp(10), dp(10))
                rounded(this, Color.WHITE, 16)
                setOnClickListener { showRecordDetails(record) }
            }
            val image = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                val bitmap = store.loadPhoto(record.portraitPath)
                if (bitmap != null) setImageBitmap(bitmap)
                else setImageResource(android.R.drawable.ic_menu_report_image)
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.rgb(235, 240, 247))
                    cornerRadius = dp(12).toFloat()
                }
                clipToOutline = true
            }
            row.addView(image, LinearLayout.LayoutParams(dp(66), dp(74)))
            val detail = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }
            detail.addView(text(record.name.ifBlank { "Name not captured" }, 15f, "#18283D", true))
            detail.addView(text("DOB: " + record.dob.ifBlank { "—" } + "   Gender: " + record.gender.ifBlank { "—" }, 11f, "#607086"))
            detail.addView(text(record.maskedAadhaar, 12f, "#2563EB", true))
            detail.addView(text(SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date(record.createdAt)), 10f, "#8995A5"))
            row.addView(detail, LinearLayout.LayoutParams(0, -2, 1f))
            recordsList.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(9) })
        }
    }

    private fun showRecordDetails(record: AadhaarRecord) {
        val body = "Name: " + record.name + "\nAadhaar: " + record.maskedAadhaar +
            "\nDOB: " + record.dob + "\nGender: " + record.gender +
            "\nAddress: " + record.address + "\n\nFull Aadhaar number remains encrypted in the local database."
        AlertDialog.Builder(this)
            .setTitle("Saved Aadhaar record")
            .setMessage(body)
            .setPositiveButton("Close", null)
            .show()
    }

    private fun addField(
        parent: LinearLayout,
        label: String,
        hint: String,
        key: String,
        inputType: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
        lines: Int = 1
    ) {
        parent.addView(text(label, 12f, "#53647A", true).apply {
            setPadding(0, dp(10), 0, dp(5))
        })
        val input = EditText(this).apply {
            this.hint = hint
            textSize = 14f
            setTextColor(Color.rgb(26, 43, 64))
            setHintTextColor(Color.rgb(145, 157, 173))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(Color.rgb(247, 249, 252))
            this.inputType = inputType
            if (lines > 1) {
                minLines = lines
                maxLines = lines + 1
                gravity = Gravity.TOP or Gravity.START
            } else {
                setSingleLine(true)
            }
        }
        fields[key] = input
        parent.addView(input, LinearLayout.LayoutParams(-1, if (lines > 1) dp(104) else dp(48)))
    }

    private fun sectionTitle(value: String): TextView =
        text(value, 11f, "#8793A3", true).apply {
            setPadding(dp(2), dp(18), dp(2), dp(6))
        }

    private fun text(value: String, size: Float, color: String, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(Color.parseColor(color))
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun primaryButton(label: String): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(37, 99, 235))
                cornerRadius = dp(14).toFloat()
            }
        }

    private fun smallButton(label: String): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 18f
            setTextColor(Color.rgb(37, 99, 235))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(235, 242, 255))
                cornerRadius = dp(13).toFloat()
            }
        }

    private fun navButton(label: String): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.rgb(103, 116, 134))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(12).toFloat()
            }
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(5), 0, dp(5), 0)
        }

    private fun rounded(view: View, color: Int, radius: Int) {
        view.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            setStroke(dp(1), Color.rgb(231, 236, 243))
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        detector?.close()
        frontPhoto?.recycle()
        backPhoto?.recycle()
        portraitPhoto?.recycle()
        cameraExecutor.shutdownNow()
        ocrExecutor.shutdownNow()
        store.close()
        super.onDestroy()
    }
}

private class CardGuideView(context: android.content.Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * resources.displayMetrics.density
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val margin = 22f * resources.displayMetrics.density
        val width = measuredWidth - 2 * margin
        val height = width / 1.586f
        val top = (measuredHeight - height) / 2f
        canvas.drawRoundRect(
            RectF(margin, top, measuredWidth - margin, top + height),
            14f * resources.displayMetrics.density,
            14f * resources.displayMetrics.density,
            paint
        )
    }
}
