# Zig Aadhaar Google Vision Scanner (standalone)

This is a standalone Android project on the feature/google-vision-aadhaar-only branch. It does not use ML Kit or Tesseract.

## App flow

1. Camera preview with a card guide and Front / Back selection.
2. YOLO mini detects and crops the card. Only the crop is uploaded to the OCR gateway.
3. Google Cloud Vision DOCUMENT_TEXT_DETECTION returns OCR text; the Android app runs field parsing in Zig through a small JNI bridge.
4. Front scan fills name, Aadhaar number, date of birth and gender only when a field is empty. Back scan updates only address.
5. The user reviews the form and taps Submit.
6. Records are stored in an on-device SQLite table. Card images are saved in app-private storage. Aadhaar is AES-GCM encrypted with an Android Keystore key and is masked in the records list.

Aadhaar format validation checks for exactly 12 digits and OCR spacing separators. Date parsing checks a real calendar date in DD/MM/YYYY, DD-MM-YYYY or DD.MM.YYYY form. These checks do not establish that an Aadhaar number is genuine or belongs to the photographed person. Always review OCR output.

## Cloud Vision gateway deployment

The Android app does not contain a Google service-account key. Deploy the backend directory to Cloud Run and give the Cloud Run service identity permission to call the Cloud Vision API. Enable the Cloud Vision API in the Google Cloud project.

Set IDCARD_OCR_TOKEN as a Cloud Run secret-backed environment variable. Configure the gateway URL and bearer token in the app's Scanner screen. Use HTTPS. Do not put a service-account JSON key in the APK or repository.

Example deployment, after configuring gcloud and a secret named idcard-ocr-token:

~~~sh
gcloud run deploy zig-aadhaar-vision-gateway \
  --source backend \
  --region asia-south1 \
  --allow-unauthenticated \
  --set-secrets IDCARD_OCR_TOKEN=idcard-ocr-token:latest
~~~

The gateway uses the attached Cloud Run service identity (Application Default Credentials). Grant that identity the minimum required Cloud Vision permissions. This example makes the HTTPS endpoint publicly reachable so a mobile app can call it; requests are gated by the high-entropy app-level bearer token. Use a unique secret, rotate it, monitor usage and set Cloud Run quotas/budget alerts. Do not treat a token embedded in a distributed app as strong user identity authentication.

The gateway does not persist image content and sets no-store response headers. Google Cloud Vision is an external processor; review the applicable Google Cloud terms, retention settings, regional requirements and your organisation's consent process before scanning Aadhaar.

## Build

Push changes to feature/google-vision-aadhaar-only or manually dispatch Build Google Vision-only Aadhaar Scanner in GitHub Actions. The workflow exports the pinned detector, tests Zig, builds the ARM64 JNI bridge, checks that ML Kit/Tesseract are absent, builds the APK and uploads it as Zig-Aadhaar-GoogleVision-ARM64-APK.

## Project layout

- app/ Android scanner, local SQLite records, image storage and UI.
- zig/ Aadhaar/date/gender/address validation and parser.
- backend/ stateless Google Cloud Vision gateway for Cloud Run.
- scripts/ pinned YOLO detector export.
