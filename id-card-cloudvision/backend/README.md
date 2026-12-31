# Cloud Vision gateway

This Cloud Run service accepts a JPEG/PNG image, calls Google Cloud Vision DOCUMENT_TEXT_DETECTION, and returns the recognized text plus OCR block polygons. It does not persist uploaded images or OCR results.

## Deploy

Prerequisites: a Google Cloud project with billing enabled and the gcloud CLI.

```bash
export PROJECT_ID=your-project-id
export REGION=asia-south1
export SERVICE=zig-idcard-vision
export SERVICE_ACCOUNT=zig-idcard-vision

gcloud config set project "$PROJECT_ID"
gcloud services enable vision.googleapis.com run.googleapis.com secretmanager.googleapis.com
gcloud iam service-accounts create "$SERVICE_ACCOUNT" --display-name="Zig ID Cloud Vision runtime"
SA_EMAIL="$SERVICE_ACCOUNT@$PROJECT_ID.iam.gserviceaccount.com"
gcloud projects add-iam-policy-binding "$PROJECT_ID" --member="serviceAccount:$SA_EMAIL" --role="roles/serviceusage.serviceUsageConsumer"
openssl rand -hex 32 > /tmp/idcard-ocr-token
gcloud secrets create idcard-ocr-token --data-file=/tmp/idcard-ocr-token
gcloud secrets add-iam-policy-binding idcard-ocr-token --member="serviceAccount:$SA_EMAIL" --role="roles/secretmanager.secretAccessor"
# Run from id-card-cloudvision/backend
gcloud run deploy "$SERVICE" --source . --region "$REGION" --service-account "$SA_EMAIL" --allow-unauthenticated --set-secrets "IDCARD_OCR_TOKEN=idcard-ocr-token:latest" --memory 512Mi --cpu 1 --timeout 60 --max-instances 3
gcloud run services describe "$SERVICE" --region "$REGION" --format='value(status.url)'
cat /tmp/idcard-ocr-token
```

Paste the Cloud Run URL and generated token into the app. The token is not compiled into the APK. The public Cloud Run URL is protected by this bearer token in the starter deployment. For production, use per-user or per-device credentials, rate limits, token rotation, and a managed identity flow rather than a shared token.

Request: POST /v1/ocr with raw image bytes, Content-Type image/jpeg or image/png, and Authorization: Bearer <gateway-token>. Images are limited to 5 MB. The service uses the Cloud Run service identity and Application Default Credentials; never add a service-account JSON key to the Android app.