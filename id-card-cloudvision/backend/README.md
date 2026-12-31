# Google Cloud Vision OCR gateway

The Cloud Run service accepts a JPEG/PNG **cropped card image** from the Android app, calls Google Cloud Vision DOCUMENT_TEXT_DETECTION, and returns recognized text plus OCR block polygons. It supports English, Hindi and Gujarati language hints. Images and OCR results are processed in memory and are not persisted by this service.

## Deploy

Prerequisites: a Google Cloud project with billing enabled and the gcloud CLI.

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
    gcloud run deploy "$SERVICE" --source . --region "$REGION" --service-account "$SA_EMAIL" --allow-unauthenticated --set-secrets "IDCARD_OCR_TOKEN=idcard-ocr-token:latest" --memory 512Mi --cpu 1 --timeout 60 --max-instances 3
    gcloud run services describe "$SERVICE" --region "$REGION" --format='value(status.url)'
    cat /tmp/idcard-ocr-token

Paste the Cloud Run URL and generated bearer token into the app's Online mode settings. The base URL is entered without /v1/ocr. The app saves the URL locally; it does not save the token to preferences. For production, replace the starter shared bearer token with per-device credentials, rate limiting, token rotation and a managed identity flow.

Request: POST /v1/ocr with raw image bytes, Content-Type image/jpeg (or image/png) and Authorization: Bearer <gateway-token>. Images are limited to 5 MB. The gateway uses Google Cloud Application Default Credentials from the Cloud Run service identity. Never add a Google service-account JSON key or API key to the Android app.
