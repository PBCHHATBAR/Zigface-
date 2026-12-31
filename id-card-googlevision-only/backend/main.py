import hmac
import os
from fastapi import FastAPI, Header, HTTPException, Request
from fastapi.concurrency import run_in_threadpool
from google.cloud import vision
from google.api_core.exceptions import GoogleAPICallError

MAX_IMAGE_BYTES = 5 * 1024 * 1024
app = FastAPI(title="Zig Aadhaar Google Vision Gateway", version="1.0.0")

@app.middleware("http")
async def private_response_headers(request: Request, call_next):
    response = await call_next(request)
    response.headers["Cache-Control"] = "no-store, private"
    response.headers["Pragma"] = "no-cache"
    response.headers["X-Content-Type-Options"] = "nosniff"
    return response

def verify_token(value: str | None) -> None:
    expected = os.environ.get("IDCARD_OCR_TOKEN", "")
    if not expected:
        raise HTTPException(status_code=503, detail="OCR gateway token is not configured.")
    if not value or not value.startswith("Bearer ") or not hmac.compare_digest(value[7:].strip(), expected):
        raise HTTPException(status_code=401, detail="Invalid or missing access token.")

def run_vision(image_bytes: bytes) -> str:
    # Cloud Run service identity supplies ADC. A service-account key never ships in the APK.
    client = vision.ImageAnnotatorClient()
    image = vision.Image(content=image_bytes)
    context = vision.ImageContext(language_hints=["en", "gu", "hi"])
    result = client.document_text_detection(image=image, image_context=context)
    if result.error.message:
        raise RuntimeError("Cloud Vision processing failed.")
    return result.full_text_annotation.text if result.full_text_annotation else ""

@app.get("/healthz")
async def healthz():
    return {"status": "ok"}

@app.post("/v1/ocr")
async def ocr(request: Request, authorization: str | None = Header(default=None)):
    verify_token(authorization)
    content_type = request.headers.get("content-type", "").split(";", 1)[0].lower()
    if content_type != "image/jpeg":
        raise HTTPException(status_code=415, detail="Upload a JPEG card crop.")
    image = bytearray()
    async for chunk in request.stream():
        image.extend(chunk)
        if len(image) > MAX_IMAGE_BYTES:
            raise HTTPException(status_code=413, detail="Card image exceeds 5 MB.")
    if not image:
        raise HTTPException(status_code=400, detail="No card image provided.")
    try:
        text = await run_in_threadpool(run_vision, bytes(image))
    except GoogleAPICallError:
        raise HTTPException(status_code=502, detail="Google Cloud Vision request failed.")
    except Exception:
        raise HTTPException(status_code=502, detail="OCR gateway could not process the card.")
    if not text.strip():
        raise HTTPException(status_code=422, detail="No readable text found.")
    return {"text": text, "provider": "google-cloud-vision"}
