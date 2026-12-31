package com.example.yoloe

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

class DetectionOverlayView(context: Context) : View(context) {
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(34, 211, 238)
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * resources.displayMetrics.density
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 13f * resources.displayMetrics.scaledDensity
        style = Paint.Style.FILL
    }
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(8, 47, 73)
        style = Paint.Style.FILL
    }
    private val statusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 13f * resources.displayMetrics.scaledDensity
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }
    private val statusBackgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(224, 15, 23, 42)
        style = Paint.Style.FILL
    }
    private val statusDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(110, 231, 183)
        style = Paint.Style.FILL
    }
    private var detections: List<YoloeDetection> = emptyList()
    private var sourceWidth = 0
    private var sourceHeight = 0
    private var rotation = 0
    private var status = "Starting camera…"
    private fun dp(value: Float) = value * resources.displayMetrics.density

    private fun drawStatusPill(canvas: Canvas) {
        val maxWidth = (width - dp(28f)).coerceAtLeast(dp(100f))
        val maxTextWidth = maxWidth - dp(48f)
        var display = status
        while (display.isNotEmpty() && statusPaint.measureText(display) > maxTextWidth) {
            display = display.dropLast(2) + "…"
        }
        val height = dp(38f)
        val textWidth = statusPaint.measureText(display)
        val pillWidth = (textWidth + dp(48f)).coerceAtMost(maxWidth)
        val rect = RectF(dp(12f), dp(12f), dp(12f) + pillWidth, dp(12f) + height)
        canvas.drawRoundRect(rect, dp(14f), dp(14f), statusBackgroundPaint)
        statusDotPaint.color = when {
            status.contains("error", true) || status.contains("failed", true) -> Color.rgb(248, 113, 113)
            status.contains("detected", true) && !status.contains("no object", true) -> Color.rgb(110, 231, 183)
            else -> Color.rgb(250, 204, 21)
        }
        canvas.drawCircle(rect.left + dp(16f), rect.centerY(), dp(4f), statusDotPaint)
        canvas.drawText(display, rect.left + dp(28f), rect.centerY() + statusPaint.textSize * 0.34f, statusPaint)
    }

    fun setFrameGeometry(width: Int, height: Int, rotationDegrees: Int) {
        sourceWidth = width
        sourceHeight = height
        rotation = rotationDegrees
        invalidate()
    }

    fun setDetections(items: List<YoloeDetection>) {
        detections = items
        invalidate()
    }

    fun setStatus(value: String) {
        status = value
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val rotated = rotation == 90 || rotation == 270
        val imageWidth = if (rotated) sourceHeight else sourceWidth
        val imageHeight = if (rotated) sourceWidth else sourceHeight
        if (imageWidth <= 0 || imageHeight <= 0) {
            drawStatusPill(canvas)
            return
        }

        val scale = minOf(width.toFloat() / imageWidth, height.toFloat() / imageHeight)
        val drawWidth = imageWidth * scale
        val drawHeight = imageHeight * scale
        val left = (width - drawWidth) / 2f
        val top = (height - drawHeight) / 2f

        detections.forEach { detection ->
            val coords = when (rotation) {
                90 -> floatArrayOf(1f - detection.y2, detection.x1, 1f - detection.y1, detection.x2)
                180 -> floatArrayOf(1f - detection.x2, 1f - detection.y2, 1f - detection.x1, 1f - detection.y1)
                270 -> floatArrayOf(detection.y1, 1f - detection.x2, detection.y2, 1f - detection.x1)
                else -> floatArrayOf(detection.x1, detection.y1, detection.x2, detection.y2)
            }
            val rect = RectF(
                left + coords[0] * drawWidth,
                top + coords[1] * drawHeight,
                left + coords[2] * drawWidth,
                top + coords[3] * drawHeight
            )
            canvas.drawRoundRect(rect, dp(8f), dp(8f), boxPaint)
            val label = "${detection.label} ${(detection.confidence * 100).toInt()}%"
            val textWidth = labelPaint.measureText(label)
            val labelTop = (rect.top - 24f).coerceAtLeast(0f)
            canvas.drawRoundRect(RectF(rect.left, labelTop, rect.left + textWidth + 12f, labelTop + 23f), dp(7f), dp(7f), backgroundPaint)
            canvas.drawText(label, rect.left + 6f, labelTop + 17f, labelPaint)
        }
        drawStatusPill(canvas)
    }
}
