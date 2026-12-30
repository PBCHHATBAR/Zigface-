#!/usr/bin/env python3
"""Overlay the YOLOE detector into the archived ZigFace CameraX Android app."""
from __future__ import annotations

import shutil
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
APP_ROOT = Path(".")

MAIN = APP_ROOT / "app/src/main/java/com/example/zigface/MainActivity.kt"
KOTLIN_SOURCE = Path(__file__).resolve().parent / "android/YoloeNcnn.kt"
KOTLIN_TARGET = APP_ROOT / "app/src/main/java/com/example/zigface/YoloeNcnn.kt"


def replace_once(source: str, old: str, new: str, label: str) -> str:
    count = source.count(old)
    if count != 1:
        raise RuntimeError(f"Expected exactly one {label} anchor, found {count}")
    return source.replace(old, new, 1)


def main() -> None:
    if not MAIN.is_file():
        raise SystemExit(f"Archived Android app source missing: {MAIN}")
    if not KOTLIN_SOURCE.is_file():
        raise SystemExit(f"YOLOE Kotlin adapter missing: {KOTLIN_SOURCE}")

    text = MAIN.read_text(encoding="utf-8")
    if "ScanMode.CARD" in text and KOTLIN_TARGET.is_file():
        print("YOLOE Android app overlay already applied.")
        return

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
    KOTLIN_TARGET.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(KOTLIN_SOURCE, KOTLIN_TARGET)
    print("YOLOE app overlay applied: CARD mode, CameraX YUV frames, native decoder.")


if __name__ == "__main__":
    main()
