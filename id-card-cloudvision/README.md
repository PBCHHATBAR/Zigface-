# Zig ID Cloud Vision

A separate minimal ID-card scanner project inside this repository.

## Flow

1. CameraX provides only Android camera preview and JPEG capture.
2. The app resizes the image locally and uploads it over HTTPS to the configured Cloud Run gateway after explicit consent.
3. The gateway calls Google Cloud Vision DOCUMENT_TEXT_DETECTION and returns recognized text and text-block bounding polygons.
4. A small allocation-free Zig library recognizes common Indian document patterns and maps extracted text into form fields.
5. The app fills editable fields for user review; it does not submit or save the form automatically.

First-pass text formats: Aadhaar, PAN, Voter ID, and Driving Licence. Other documents still show the full OCR text and remain classified as UNKNOWN.

## Build

Open the GitHub Actions workflow named Build Zig ID Cloud Vision APK on the feature/cloud-vision-idcard branch. It tests the Zig parser, builds a small ARM64 Zig/JNI library, and packages the debug APK. No local OCR models, TensorFlow Lite, ONNX Runtime, or OpenCV are included in this APK.

## Cloud Vision setup

Deploy the backend in the backend folder using backend/README.md. Enter the Cloud Run HTTPS URL and generated bearer token in the app. No Google service-account JSON key or Vision API credential is included in the APK.

Cloud Vision provides document text recognition and text geometry; it is not a dedicated universal ID-card classifier. This build uses OCR text patterns in Zig to classify supported card types. The camera has a visual framing guide but does not yet perform automatic card-edge detection or perspective correction.

## Privacy and review

The app asks for consent before upload, compresses the image locally, sends it to the configured Cloud Run service, and deletes its temporary local capture after the request. The backend does not persist image bytes or OCR results and returns no-store headers. Google Cloud processing is still a third-party processing step: review your Google Cloud terms, access controls, and retention configuration before using real identity documents.

All mapped details are suggestions. Check the physical ID before relying on name, number, date of birth, gender, or address. The starter backend uses a generated bearer token; production deployments should use per-user/per-device credentials, rate limits, and token rotation.
