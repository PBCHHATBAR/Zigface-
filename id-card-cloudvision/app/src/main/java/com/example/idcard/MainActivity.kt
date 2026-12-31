package com.example.idcard

import android.Manifest
import android.app.Activity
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
import android.widget.ScrollView
import android.widget.TextView
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.exifinterface.media.ExifInterface
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : Activity() {
    companion object {
        init { System.loadLibrary("idfields") }
        private const val CAMERA_PERMISSION_REQUEST = 410
    }

    private external fun parseOcrText(text: String): String
    private lateinit var previewView: PreviewView
    private lateinit var endpointInput: EditText
    private lateinit var tokenInput: EditText
    private lateinit var consent: CheckBox
    private lateinit var statusText: TextView
    private lateinit var captureButton: Button
    private lateinit var ocrText: TextView
    private val inputs = linkedMapOf<String, EditText>()
    private var imageCapture: ImageCapture? = null
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFF101827.toInt()
        window.navigationBarColor = 0xFF101827.toInt()
        buildScreen()
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION_REQUEST)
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

        addText(column, "Zig ID Cloud", 25f, 0xFF142033.toInt(), true)
        addText(column, "Capture an identity card and extract its details into editable fields.", 13f, 0xFF64748B.toInt(), false, 8)

        val cameraFrame = FrameLayout(this).apply { setBackgroundColor(0xFF0F172A.toInt()) }
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        cameraFrame.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        cameraFrame.addView(CardGuideView(this), FrameLayout.LayoutParams(-1, -1))
        column.addView(cameraFrame, LinearLayout.LayoutParams(-1, dp(235)).apply { topMargin = dp(16) })

        addText(column, "SERVICE CONNECTION", 11f, 0xFF64748B.toInt(), true, 18)
        endpointInput = addInput(column, "Cloud Run HTTPS endpoint", "https://your-service-xxxxx.run.app")
        tokenInput = addInput(column, "Access token", "Paste the service token")
        tokenInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD

        consent = CheckBox(this).apply {
            text = "I agree to send this card image to the configured Cloud Vision service for text extraction."
            textSize = 12f
            setTextColor(0xFF475569.toInt())
            buttonTintList = android.content.res.ColorStateList.valueOf(0xFF2563EB.toInt())
            setPadding(0, dp(4), 0, dp(4))
        }
        column.addView(consent)

        captureButton = Button(this).apply {
            text = "Capture and extract"
            isAllCaps = false
            textSize = 15f
            setTextColor(0xFFFFFFFF.toInt())
            backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF2563EB.toInt())
            setOnClickListener { captureAndExtract() }
        }
        column.addView(captureButton, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(8) })

        statusText = addText(column, "Camera starting…", 12f, 0xFF475569.toInt(), false, 10)
        addText(column, "REVIEW EXTRACTED DETAILS", 11f, 0xFF64748B.toInt(), true, 22)
        addText(column, "These fields are suggestions. Check every value against the physical card before using it.", 12f, 0xFF64748B.toInt(), false, 4)

        inputs["documentType"] = addInput(column, "Document type", "Aadhaar / PAN / Voter ID / Driving licence")
        inputs["fullName"] = addInput(column, "Full name", "Name")
        inputs["idNumber"] = addInput(column, "ID number", "Identification number")
        inputs["dateOfBirth"] = addInput(column, "Date of birth", "DD/MM/YYYY")
        inputs["gender"] = addInput(column, "Gender", "Gender")
        inputs["address"] = addInput(column, "Address", "Address", multiline = true)

        val rawHeader = addText(column, "RECOGNISED TEXT", 11f, 0xFF64748B.toInt(), true, 22)
        rawHeader.contentDescription = "Raw text returned by Cloud Vision"
        ocrText = TextView(this).apply {
            text = "OCR output will appear here after a successful scan."
            textSize = 12f
            setTextColor(0xFF334155.toInt())
            setBackgroundColor(0xFFFFFFFF.toInt())
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        column.addView(ocrText, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun addText(parent: LinearLayout, value: String, size: Float, color: Int, bold: Boolean, topMargin: Int = 0): TextView {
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

    private fun addInput(parent: LinearLayout, label: String, hint: String, multiline: Boolean = false): EditText {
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
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            } else {
                singleLine = true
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
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val capture = ImageCapture.Builder()
                    .setTargetRotation(previewView.display.rotation)
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setJpegQuality(88)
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
        val endpoint = endpointInput.text.toString().trim().trimEnd('/')
        val token = tokenInput.text.toString().trim()
        if (!endpoint.startsWith("https://")) {
            statusText.text = "Enter your HTTPS Cloud Run endpoint first."
            return
        }
        if (token.isBlank()) {
            statusText.text = "Enter the service access token."
            return
        }
        if (!consent.isChecked) {
            statusText.text = "Please approve sending this image to Cloud Vision before scanning."
            return
        }

        captureButton.isEnabled = false
        statusText.text = "Capturing card…"
        val photoFile = File(cacheDir, "id-card-capture.jpg")
        val options = ImageCapture.OutputFileOptions.Builder(photoFile).build()

        capture.takePicture(options, cameraExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                runOnUiThread { statusText.text = "Preparing image…" }
                try {
                    compressJpeg(photoFile)
                    runOnUiThread { statusText.text = "Sending image for secure OCR…" }
                    val response = CloudVisionClient.upload(endpoint, token, photoFile)
                    val responseJson = JSONObject(response)
                    val recognised = responseJson.optString("text", "")
                    if (recognised.isBlank()) {
                        throw IllegalStateException("Cloud Vision returned no readable text. Try better lighting and focus.")
                    }
                    val parsed = JSONObject(parseOcrText(recognised))
                    runOnUiThread {
                        fillForm(parsed)
                        ocrText.text = recognised
                        statusText.text = "Text extracted. Review and correct the fields before using them."
                        captureButton.isEnabled = true
                    }
                } catch (error: Exception) {
                    runOnUiThread {
                        statusText.text = error.message ?: "Scan failed. Please try again."
                        captureButton.isEnabled = true
                    }
                } finally {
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

    private fun compressJpeg(file: File) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 2400 || bounds.outHeight / sample > 2400) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }) ?: throw IllegalStateException("Could not decode captured image.")
        val exif = ExifInterface(file.absolutePath)
        val orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        val rotation = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        val upright = if (rotation != 0f) {
            val matrix = android.graphics.Matrix().apply { postRotate(rotation) }
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
                if (it !== bitmap) bitmap.recycle()
            }
        } else bitmap
        val bytes = ByteArrayOutputStream()
        upright.compress(Bitmap.CompressFormat.JPEG, 86, bytes)
        upright.recycle()
        if (bytes.size() > 5 * 1024 * 1024) {
            throw IllegalStateException("Image is larger than 5 MB. Move closer to the card and retry.")
        }
        file.writeBytes(bytes.toByteArray())
    }

    private fun fillForm(fields: JSONObject) {
        setField("documentType", fields.optString("documentType"))
        setField("fullName", fields.optString("fullName"))
        setField("idNumber", fields.optString("idNumber"))
        setField("dateOfBirth", fields.optString("dateOfBirth"))
        setField("gender", fields.optString("gender"))
        setField("address", fields.optString("address"))
    }

    private fun setField(key: String, value: String) {
        if (value.isNotBlank() && value != "null") inputs[key]?.setText(value)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_PERMISSION_REQUEST && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else if (requestCode == CAMERA_PERMISSION_REQUEST) {
            statusText.text = "Camera permission is required to scan an ID card."
        }
    }

    override fun onDestroy() {
        cameraExecutor.shutdown()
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
        canvas.drawRoundRect(RectF(margin, top, measuredWidth - margin, top + height),
            16f * resources.displayMetrics.density, 16f * resources.displayMetrics.density, guidePaint)
    }
}

private object CloudVisionClient {
    fun upload(endpoint: String, token: String, image: File): String {
        val urlText = if (endpoint.endsWith("/v1/ocr")) endpoint else endpoint + "/v1/ocr"
        val connection = java.net.URL(urlText).openConnection() as java.net.HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 50_000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer " + token)
            connection.setRequestProperty("Content-Type", "image/jpeg")
            connection.setRequestProperty("Accept", "application/json")
            connection.setFixedLengthStreamingMode(image.length().toInt())
            image.inputStream().use { input ->
                connection.outputStream.use { output -> input.copyTo(output, 16 * 1024) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val message = try {
                    JSONObject(body).optString("detail", "OCR service returned HTTP " + code)
                } catch (_: Exception) {
                    "OCR service returned HTTP " + code
                }
                throw IllegalStateException(message)
            }
            return body
        } finally {
            connection.disconnect()
        }
    }
}
