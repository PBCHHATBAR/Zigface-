#!/usr/bin/env python3
"""Overlay YOLOE into the archived ZigFace CameraX Android app."""
from __future__ import annotations

import shutil
from pathlib import Path

MAIN = Path("app/src/main/java/com/example/zigface/MainActivity.kt")
KOTLIN_SOURCE = Path(__file__).resolve().parent / "android/YoloeNcnn.kt"
KOTLIN_TARGET = Path("app/src/main/java/com/example/zigface/YoloeNcnn.kt")
LEGACY_BUILD = Path("zig/build.zig")
LEGACY_TRACKER = Path("zig/src/face_tracker.zig")
LEGACY_FACE_DB = Path("zig/src/face_db.zig")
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
        source = replace_once(source, '@cInclude("sqlite3.h");', '@cInclude("sqlite3_zig.h");', "SQLite compatibility header")
        LEGACY_FACE_DB.write_text(source, encoding="utf-8")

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
        option_line = option_anchor + '\\n    const libc_file = b.option([]const u8, "libc-file", "Android NDK Zig libc configuration file") orelse "";'
        if "const libc_file = b.option" not in source:
            source = replace_once(source, option_anchor, option_line, "Android libc config option")
            build_changed = True
        libc_anchor = "    lib.linkLibC();"
        libc_line = '    if (libc_file.len > 0) lib.setLibCFile(.{ .cwd_relative = libc_file });\\n    lib.linkLibC();'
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


def patch_android_app() -> None:
    if not MAIN.is_file():
        raise SystemExit(f"Archived Android app source missing: {MAIN}")
    if not KOTLIN_SOURCE.is_file():
        raise SystemExit(f"YOLOE Kotlin adapter missing: {KOTLIN_SOURCE}")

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

    KOTLIN_TARGET.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(KOTLIN_SOURCE, KOTLIN_TARGET)
    patch_legacy_zig_sources()


def main() -> None:
    patch_android_app()
    print("YOLOE CARD mode and legacy Zig/NDK compatibility patches applied.")


if __name__ == "__main__":
    main()
