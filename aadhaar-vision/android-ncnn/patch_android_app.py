#!/usr/bin/env python3
"""Overlay YOLOE into the archived ZigFace CameraX Android app."""
from __future__ import annotations

import shutil
from pathlib import Path

MAIN = Path("app/src/main/java/com/example/zigface/MainActivity.kt")
KOTLIN_SOURCE = Path(__file__).resolve().parent / "android/YoloeNcnn.kt"
KOTLIN_TARGET = Path("app/src/main/java/com/example/zigface/YoloeNcnn.kt")
PROMPT_TABS_SOURCE = Path(__file__).resolve().parent / "android/YoloePromptTabs.kt"
PROMPT_TABS_TARGET = Path("app/src/main/java/com/example/zigface/YoloePromptTabs.kt")
LEGACY_BUILD = Path("zig/build.zig")
LEGACY_TRACKER = Path("zig/src/face_tracker.zig")
LEGACY_FACE_DB = Path("zig/src/face_db.zig")
LEGACY_OVERLAY = Path("app/src/main/java/com/example/zigface/FaceOverlayView.kt")
SQLITE_COMPAT_HEADER = Path("zig/src/sqlite3_zig.h")


def replace_once(source: str, old: str, new: str, label: str) -> str:
    count = source.count(old)
    if count != 1:
        raise RuntimeError(f"Expected exactly one {label} anchor, found {count}")
    return source.replace(old, new, 1)


def patch_legacy_zig_sources() -> None:
    """Patch Zig 0.13, NDK ABI headers and SQLite's transient destructor sentinel."""
    SQLITE_COMPAT_HEADER.parent.mkdir(parents=True, exist_ok=True)
    SQLITE_COMPAT_HEADER.write_text("#ifndef ZIGFACE_SQLITE3_ZIG_H\n#define ZIGFACE_SQLITE3_ZIG_H\n#include <stdint.h>\ntypedef struct sqlite3 sqlite3;\ntypedef struct sqlite3_stmt sqlite3_stmt;\n/* Opaque pointer avoids Zig 0.13 translate-c rejecting SQLite's -1\n   SQLITE_TRANSIENT function-pointer sentinel. Android uses the same pointer\n   argument register; SQLite checks this sentinel before calling a destructor. */\ntypedef void *sqlite3_destructor_type;\n#define SQLITE_TRANSIENT ((sqlite3_destructor_type)(intptr_t)-1)\n#define SQLITE_OK 0\n#define SQLITE_ROW 100\n#define SQLITE_DONE 101\nint sqlite3_open(const char *filename, sqlite3 **ppDb);\nint sqlite3_close(sqlite3 *db);\nint sqlite3_exec(sqlite3 *db, const char *sql, void *callback, void *arg, char **errmsg);\nint sqlite3_prepare_v2(sqlite3 *db, const char *sql, int nByte, sqlite3_stmt **ppStmt, const char **pzTail);\nint sqlite3_finalize(sqlite3_stmt *pStmt);\nint sqlite3_step(sqlite3_stmt *pStmt);\nlong long sqlite3_column_int64(sqlite3_stmt *pStmt, int iCol);\nconst unsigned char *sqlite3_column_text(sqlite3_stmt *pStmt, int iCol);\nint sqlite3_column_bytes(sqlite3_stmt *pStmt, int iCol);\nint sqlite3_bind_int(sqlite3_stmt *pStmt, int i, int value);\nconst void *sqlite3_column_blob(sqlite3_stmt *pStmt, int iCol);\nint sqlite3_bind_text(sqlite3_stmt *pStmt, int i, const char *value, int n, sqlite3_destructor_type destructor);\nint sqlite3_bind_int64(sqlite3_stmt *pStmt, int i, long long value);\nint sqlite3_column_int(sqlite3_stmt *pStmt, int iCol);\nint sqlite3_bind_blob(sqlite3_stmt *pStmt, int i, const void *value, int n, sqlite3_destructor_type destructor);\n#endif\n", encoding="utf-8")
    if LEGACY_FACE_DB.is_file():
        source = LEGACY_FACE_DB.read_text(encoding="utf-8")
        old_sqlite_include = '@cInclude("sqlite3.h");'
        new_sqlite_include = '@cInclude("sqlite3_zig.h");'
        if old_sqlite_include in source:
            source = replace_once(source, old_sqlite_include, new_sqlite_include, "SQLite compatibility header")
            LEGACY_FACE_DB.write_text(source, encoding="utf-8")
        elif new_sqlite_include not in source:
            raise RuntimeError("Cannot locate SQLite include in legacy face_db.zig")

    if LEGACY_TRACKER.is_file():
        source = LEGACY_TRACKER.read_text(encoding="utf-8")
        old = "        var t = &self.tracks[slot];"
        new = "        const t = &self.tracks[slot];"
        if old in source:
            source = replace_once(source, old, new, "immutable face tracker binding")
            LEGACY_TRACKER.write_text(source, encoding="utf-8")
        elif new not in source:
            raise RuntimeError("Cannot locate face_tracker slot binding to validate Zig 0.13 patch")

    if LEGACY_BUILD.is_file():
        source = LEGACY_BUILD.read_text(encoding="utf-8")
        build_changed = False
        include_anchor = '    lib.addIncludePath(.{ .cwd_relative = tflite_inc });'
        include_line = include_anchor + '\n    lib.addIncludePath(.{ .cwd_relative = "src" });'
        if 'lib.addIncludePath(.{ .cwd_relative = "src" });' not in source:
            source = replace_once(source, include_anchor, include_line, "SQLite compatibility include path")
            build_changed = True
        option_anchor = '    const jnilibs_dir = b.option([]const u8, "jnilibs", "Path to app/src/main/jniLibs") orelse "../app/src/main/jniLibs";'
        option_line = option_anchor + '\n    const libc_file = b.option([]const u8, "libc-file", "Android NDK Zig libc configuration file") orelse "";'
        if "const libc_file = b.option" not in source:
            source = replace_once(source, option_anchor, option_line, "Android libc config option")
            build_changed = True
        libc_anchor = "    lib.linkLibC();"
        libc_line = '    if (libc_file.len > 0) lib.setLibCFile(.{ .cwd_relative = libc_file });\n    lib.linkLibC();'
        if "lib.setLibCFile" not in source:
            source = replace_once(source, libc_anchor, libc_line, "Android libc config hookup")
            build_changed = True
        marker = "    const ndk_arch_include = b.fmt("
        if marker not in source:
            anchor = '    lib.addIncludePath(.{ .cwd_relative = ndk_sysroot });'
            addition = (
                anchor
                + '\n'
                + '    const ndk_arch = if (std.mem.eql(u8, abi, "arm64-v8a")) '
                  '"aarch64-linux-android" else "x86_64-linux-android";\n'
                + '    const ndk_arch_include = b.fmt("{s}/{s}", .{ ndk_sysroot, ndk_arch });\n'
                + '    lib.addIncludePath(.{ .cwd_relative = ndk_arch_include });'
            )
            source = replace_once(source, anchor, addition, "NDK ABI include path")
            build_changed = True
        if build_changed:
            LEGACY_BUILD.write_text(source, encoding="utf-8")



def patch_legacy_overlay() -> None:
    """Draw YOLOE card boxes on the existing face/barcode preview overlay."""
    if not LEGACY_OVERLAY.is_file():
        raise SystemExit(f"Archived preview overlay missing: {LEGACY_OVERLAY}")
    source = LEGACY_OVERLAY.read_text(encoding="utf-8")

    if "fun updateCardResults(" not in source:
        class_anchor = "class FaceOverlayView @JvmOverloads constructor("
        card_type = """private data class CardOverlayItem(
    val detection: YoloeDetection
)

"""
        source = replace_once(source, class_anchor, card_type + class_anchor, "card overlay type")

        state_anchor = "    private var barcodes: List<DecodedBarcode> = emptyList()"
        state_addition = state_anchor + """
    @Volatile
    private var cardDetections: List<CardOverlayItem> = emptyList()
    @Volatile
    private var cardImageWidth: Int = 0
    @Volatile
    private var cardImageHeight: Int = 0
    @Volatile
    private var cardRotationDegrees: Int = 0"""
        source = replace_once(source, state_anchor, state_addition, "card overlay state")

        paint_anchor = "    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {"
        paints = """    private val cardBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22D3EE")
        style = Paint.Style.STROKE
        strokeWidth = 7f
    }

    private val cardLabelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CC0E7490")
        style = Paint.Style.FILL
    }

"""
        source = replace_once(source, paint_anchor, paints + paint_anchor, "card overlay paints")

        clear_anchor = """    fun clearAll() {
        faces = emptyList()
        barcodes = emptyList()
        postInvalidate()
    }"""
        clear_next = """    fun updateCardResults(
        detections: List<YoloeDetection>,
        imageWidth: Int,
        imageHeight: Int,
        rotationDegrees: Int
    ) {
        cardDetections = detections.map { CardOverlayItem(it) }
        cardImageWidth = imageWidth
        cardImageHeight = imageHeight
        cardRotationDegrees = rotationDegrees
        postInvalidate()
    }

    fun clearAll() {
        faces = emptyList()
        barcodes = emptyList()
        cardDetections = emptyList()
        postInvalidate()
    }"""
        source = replace_once(source, clear_anchor, clear_next, "card overlay update method")

        draw_anchor = """            canvas.drawText(caption, rect.left + 10f, labelTop + 33f, textPaint)
        }
    }
}"""
        draw_next = """            canvas.drawText(caption, rect.left + 10f, labelTop + 33f, textPaint)
        }

        for (item in cardDetections) {
            val detection = item.detection
            val rect = mapCardRect(
                RectF(detection.x1, detection.y1, detection.x2, detection.y2),
                w,
                h,
                cardImageWidth,
                cardImageHeight,
                cardRotationDegrees
            )
            cardBoxPaint.color = Color.parseColor("#22D3EE")
            cardLabelBgPaint.color = Color.parseColor("#CC0E7490")
            canvas.drawRoundRect(rect, 14f, 14f, cardBoxPaint)
            val caption = "\${detection.label} \${(detection.confidence * 100f).toInt()}%"
            val textW = textPaint.measureText(caption)
            val labelTop = (rect.top - 48f).coerceAtLeast(140f)
            canvas.drawRect(rect.left, labelTop, rect.left + textW + 20f, labelTop + 44f, cardLabelBgPaint)
            canvas.drawText(caption, rect.left + 10f, labelTop + 33f, textPaint)
        }
    }
}"""
        source = replace_once(source, draw_anchor, draw_next, "card overlay drawing")

        map_anchor = "    override fun onDraw(canvas: Canvas) {"
        map_method = """    private fun mapCardRect(
        box: RectF,
        viewWidth: Float,
        viewHeight: Float,
        imageWidth: Int,
        imageHeight: Int,
        rotationDegrees: Int
    ): RectF {
        if (imageWidth <= 0 || imageHeight <= 0 || viewWidth <= 0f || viewHeight <= 0f) {
            return RectF()
        }
        val rotation = ((rotationDegrees % 360) + 360) % 360
        val rotated = when (rotation) {
            90 -> RectF(1f - box.bottom, box.left, 1f - box.top, box.right)
            180 -> RectF(1f - box.right, 1f - box.bottom, 1f - box.left, 1f - box.top)
            270 -> RectF(box.top, 1f - box.right, box.bottom, 1f - box.left)
            else -> RectF(box)
        }
        val displayWidth = if (rotation == 90 || rotation == 270) imageHeight.toFloat() else imageWidth.toFloat()
        val displayHeight = if (rotation == 90 || rotation == 270) imageWidth.toFloat() else imageHeight.toFloat()
        val imageAspect = displayWidth / displayHeight
        val viewAspect = viewWidth / viewHeight
        var left = rotated.left
        var right = rotated.right
        var top = rotated.top
        var bottom = rotated.bottom
        // PreviewView FILL_CENTER applies a symmetric center crop on the excess axis.
        if (imageAspect > viewAspect) {
            val scale = imageAspect / viewAspect
            val crop = (scale - 1f) * 0.5f
            left = left * scale - crop
            right = right * scale - crop
        } else {
            val scale = viewAspect / imageAspect
            val crop = (scale - 1f) * 0.5f
            top = top * scale - crop
            bottom = bottom * scale - crop
        }
        return mapRect(RectF(left, top, right, bottom), viewWidth, viewHeight)
    }

    override fun onDraw(canvas: Canvas) {"""
        source = replace_once(source, map_anchor, map_method, "card preview coordinate mapper")
        LEGACY_OVERLAY.write_text(source, encoding="utf-8")
    elif "mapCardRect(" not in source:
        raise RuntimeError("Card overlay method exists but coordinate mapper is missing")


def patch_android_app() -> None:
    if not MAIN.is_file():
        raise SystemExit(f"Archived Android app source missing: {MAIN}")
    if not KOTLIN_SOURCE.is_file():
        raise SystemExit(f"YOLOE Kotlin adapter missing: {KOTLIN_SOURCE}")
    if not PROMPT_TABS_SOURCE.is_file():
        raise SystemExit(f"YOLOE prompt tabs source missing: {PROMPT_TABS_SOURCE}")

    text = MAIN.read_text(encoding="utf-8")
    if "ScanMode.CARD" not in text or not KOTLIN_TARGET.is_file():
        text = replace_once(
            text,
            'enum class ScanMode(val label: String) { ALL("Mode: ALL"), FACE("Mode: FACE"), BARCODE("Mode: CODE") }',
            'enum class ScanMode(val label: String) { ALL("Mode: ALL"), FACE("Mode: FACE"), BARCODE("Mode: CODE"), CARD("Mode: ID CARD") }',
            "scan mode enum",
        )
        text = replace_once(
            text,
            "    private val barcodeEngine = BarcodeEngine()",
            "    private val barcodeEngine = BarcodeEngine()\n    private var yoloeDetector: YoloeNcnn? = null",
            "detector field",
        )
        text = replace_once(
            text,
            "        app.ensureEngineInitialized()",
            """        app.ensureEngineInitialized()
        try {
            val detector = YoloeNcnn(this)
            if (detector.initialize()) {
                yoloeDetector = detector
            } else {
                detector.close()
                Toast.makeText(this, "YOLOE ID model unavailable", Toast.LENGTH_LONG).show()
            }
        } catch (error: UnsatisfiedLinkError) {
            Toast.makeText(this, "YOLOE native library unavailable", Toast.LENGTH_LONG).show()
        }""",
            "detector initialization",
        )
        text = replace_once(
            text,
            "                ScanMode.BARCODE -> ScanMode.ALL",
            "                ScanMode.BARCODE -> ScanMode.CARD\n                ScanMode.CARD -> ScanMode.ALL",
            "scan mode transition",
        )
        text = replace_once(
            text,
            "                                faceOverlay.updateFaceResult(faceRes)\n                            }",
            """                                faceOverlay.updateFaceResult(faceRes)
                            }

                            if (mode == ScanMode.CARD) {
                                val detector = yoloeDetector
                                val boxes = detector?.detect(imageProxy).orEmpty()
                                val status = when {
                                    detector?.isReady != true -> "ID: model unavailable"
                                    boxes.isEmpty() -> "ID: looking for card..."
                                    else -> boxes.take(3).joinToString(" | ") {
                                        "${it.label} ${(it.confidence * 100f).toInt()}%"
                                    }
                                }
                                runOnUiThread { modeBtn.text = status }
                            }""",
            "camera frame detector call",
        )
        text = replace_once(
            text,
            "        barcodeEngine.shutdown()",
            "        barcodeEngine.shutdown()\n        yoloeDetector?.close()",
            "detector shutdown",
        )
        MAIN.write_text(text, encoding="utf-8")


    # Keep preview crop explicit and draw ID-card detections in the shared overlay.
    main_source = MAIN.read_text(encoding="utf-8")
    preview_anchor = "        previewView = findViewById(R.id.previewView)"
    preview_next = preview_anchor + "\n        previewView.scaleType = PreviewView.ScaleType.FILL_CENTER"
    if "previewView.scaleType = PreviewView.ScaleType.FILL_CENTER" not in main_source:
        main_source = replace_once(main_source, preview_anchor, preview_next, "preview fill-center scale type")
    status_anchor = "                                runOnUiThread { modeBtn.text = status }"
    status_next = """                                faceOverlay.updateCardResults(boxes, w, h, rot)
                                runOnUiThread {
                                    modeBtn.text = if (detector?.isReady == true) {
                                        "ID CARD (${boxes.size})"
                                    } else {
                                        "ID CARD: model unavailable"
                                    }
                                }"""
    if "faceOverlay.updateCardResults(boxes, w, h, rot)" not in main_source:
        main_source = replace_once(main_source, status_anchor, status_next, "card result overlay call")
    if "YoloePromptTabs.install(" not in main_source:
        tabs_anchor = "        previewView.scaleType = PreviewView.ScaleType.FILL_CENTER"
        tabs_injection = tabs_anchor + """
        YoloePromptTabs.install(
            this,
            findViewById(android.R.id.content),
            { yoloeDetector },
            onTrainingSelected = {
                // Return from CARD to ALL through the existing scan-mode button.
                if (modeBtn.text.toString().startsWith("ID CARD")) {
                    modeBtn.performClick()
                }
            },
            onTestingSelected = {
                // Mode order is ALL -> FACE -> BARCODE -> CARD.
                repeat(3) { modeBtn.performClick() }
            }
        )"""
        main_source = replace_once(main_source, tabs_anchor, tabs_injection, "training/testing prompt tabs")
    MAIN.write_text(main_source, encoding="utf-8")
    patch_legacy_overlay()

    KOTLIN_TARGET.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(KOTLIN_SOURCE, KOTLIN_TARGET)
    PROMPT_TABS_TARGET.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(PROMPT_TABS_SOURCE, PROMPT_TABS_TARGET)
    patch_legacy_zig_sources()


def main() -> None:
    patch_android_app()
    print("YOLOE CARD mode and legacy Zig/NDK compatibility patches applied.")


if __name__ == "__main__":
    main()
