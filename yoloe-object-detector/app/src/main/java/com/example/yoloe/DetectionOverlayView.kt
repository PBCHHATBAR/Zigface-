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
        textSize = 14f * resources.displayMetrics.scaledDensity
    }
    private var detections: List<YoloeDetection> = emptyList()
    private var sourceWidth = 0
    private var sourceHeight = 0
    private var rotation = 0
    private var status = "Starting camera…"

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
            canvas.drawText(status, 18f, 34f, statusPaint)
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
            canvas.drawRect(rect, boxPaint)
            val label = "${detection.label} ${(detection.confidence * 100).toInt()}%"
            val textWidth = labelPaint.measureText(label)
            val labelTop = (rect.top - 24f).coerceAtLeast(0f)
            canvas.drawRect(rect.left, labelTop, rect.left + textWidth + 12f, labelTop + 23f, backgroundPaint)
            canvas.drawText(label, rect.left + 6f, labelTop + 17f, labelPaint)
        }
        canvas.drawText(status, 18f, 30f, statusPaint)
    }
}
