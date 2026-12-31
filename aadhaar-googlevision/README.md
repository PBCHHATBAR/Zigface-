# Aadhaar Google Vision Scanner

A separate Android app under aadhaar-googlevision/. It uses Google Cloud Vision as its only OCR engine. There is no ML Kit or Tesseract dependency in this project.

## App flow
1. Select **Front side** and scan. A YOLO nano detector isolates the card before the cropped image is sent to the configured HTTPS Google Vision gateway.
2. Zig parses the OCR text. It recognises a 12-digit Aadhaar number (including OCR spaces, hyphens and line breaks), labelled date of birth, gender and name.
3. Select **Back side** and scan again. Only the address field is allowed to change.
4. Review the autofilled fields and press **Save Aadhaar record**.
5. Open **Records** in the bottom navigation to view the saved rows and portrait/card thumbnail.

## Privacy and storage
- A per-scan consent checkbox is required before any cropped Aadhaar image is uploaded.
- The Android app contains no Google service-account key. The backend uses its Cloud Run service identity / Application Default Credentials.
- The gateway requires an application bearer token and HTTPS.
- Full Aadhaar, name, DOB, gender and address are encrypted with AES-GCM using an Android Keystore key before insertion into the app-private SQLite database.
- Photos are AES-GCM encrypted in app-private storage. SQLite keeps only the image file references and a masked Aadhaar suffix for display.
- Full Aadhaar values and OCR text are not written to application logs.
- The app has no cloud database or server-side record retention; only the cropped image sent to Vision is transmitted for OCR.

Use this only with the card holder's informed consent and follow applicable Aadhaar/UIDAI, privacy, data-retention and Google Cloud terms. Avoid collecting or retaining Aadhaar where a masked/offline alternative is sufficient.

## Google Cloud Vision gateway
Deploy the backend/ directory to Cloud Run (or another HTTPS host). Enable the Cloud Vision API, attach a service identity with the minimum required Vision permissions, and configure the environment variable:

- AADHAAR_OCR_TOKEN: a strong random bearer token shared with the app operator.

The app's settings button accepts:
- The HTTPS gateway base URL (without /v1/ocr).
- The bearer token.

The backend exposes:
- GET /healthz
- POST /v1/ocr (JPEG or PNG body, Authorization: Bearer ...)

The backend requests DOCUMENT_TEXT_DETECTION with en, hi, and gu language hints. Do not put a service-account JSON key into the APK or repository.

## Build
The GitHub Actions workflow .github/workflows/build-aadhaar-googlevision.yml:
- Tests the Zig parser with Zig 0.13.0.
- Builds the Zig JNI library for arm64-v8a.
- Exports the pinned YOLO nano model to float32 TensorFlow Lite.
- Verifies the app dependency graph contains no ML Kit or on-device text-recognition library.
- Builds debug and release APKs and uploads both as workflow artifacts.

Manual Android build prerequisites: JDK 17, Gradle 8.10.2, Android SDK 35, NDK 27.0.12077973, Zig 0.13.0, Python 3.11 and the pinned model-export dependencies.

From the aadhaar-googlevision directory, run:
gradle :app:assembleDebug
gradle :app:assembleRelease

The release APK is unsigned by default; use the debug artifact for direct device installation, or sign the release APK with your own Android signing key.

## Implementation notes
- Android UI/camera/SQLite glue is Kotlin; field validation and extraction are native Zig through a minimal JNI bridge.
- Zig 0.13.0 has no standard-library regular-expression engine. The parser implements bounded regex-equivalent matching and explicit calendar-date checks in Zig; it does not claim Aadhaar authenticity or identity verification.
- A built-in Android face detector (not ML Kit) attempts to crop the portrait from the front-side card image. If it cannot find a face, the row thumbnail falls back to a resized card crop.
- The record list masks all but the final four Aadhaar digits. Full details are decrypted only inside the app when a record is opened.
