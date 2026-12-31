import hmac
import os
from typing import Any

from fastapi import FastAPI, Header, HTTPException, Request
from fastapi.concurrency import run_in_threadpool
from google.cloud import vision
from google.api_core.exceptions import GoogleAPICallError

MAX_IMAGE_BYTES = 5 * 1024 * 1024
ALLOWED_TYPES = {"image/jpeg", "image/png"}
app = FastAPI(title="Aadhaar Google Vision OCR Gateway", version="1.0.0")

@app.middleware("http")
async def privacy_headers(request: Request, call_next):
    response = await call_next(request)
    response.headers["Cache-Control"] = "no-store, private"
    response.headers["Pragma"] = "no-cache"
    response.headers["X-Content-Type-Options"] = "nosniff"
    return response

def verify_client_token(authorization: str | None) -> None:
    expected = os.environ.get("AADHAAR_OCR_TOKEN", "")
    if not expected:
        raise HTTPException(status_code=503, detail="OCR gateway token is not configured.")
    if not authorization or not authorization.startswith("Bearer "):
        raise HTTPException(status_code=401, detail="Missing bearer access token.")
    supplied = authorization[7:].strip()
    if not supplied or not hmac.compare_digest(supplied, expected):
        raise HTTPException(status_code=401, detail="Invalid bearer access token.")

def paragraph_text(block: Any) -> str:
    result = []
    for paragraph in block.paragraphs:
        words = []
        for word in paragraph.words:
            words.append("".join(symbol.text for symbol in word.symbols))
        if words:
            result.append(" ".join(words))
    return "\n".join(result)

def run_vision(image_bytes: bytes) -> dict[str, str]:
    # Cloud Run service identity supplies Application Default Credentials.
    client = vision.ImageAnnotatorClient()
    image = vision.Image(content=image_bytes)
    context = vision.ImageContext(language_hints=["en", "hi", "gu"])
    result = client.document_text_detection(image=image, image_context=context)
    if result.error.message:
        raise RuntimeError("Google Cloud Vision returned an OCR error.")
    text = result.full_text_annotation.text if result.full_text_annotation else ""
    return {"text": text, "provider": "google-cloud-vision",
            "feature": "DOCUMENT_TEXT_DETECTION"}

@app.get("/healthz")
async def healthz():
    return {"status": "ok"}

@app.post("/v1/ocr")
async def ocr(request: Request, authorization: str | None = Header(default=None)):
    verify_client_token(authorization)
    media_type = request.headers.get("content-type", "").split(";", 1)[0].strip().lower()
    if media_type not in ALLOWED_TYPES:
        raise HTTPException(status_code=415, detail="Upload a JPEG or PNG image.")
    image = bytearray()
    async for chunk in request.stream():
        image.extend(chunk)
        if len(image) > MAX_IMAGE_BYTES:
            raise HTTPException(status_code=413, detail="Image exceeds the 5 MB limit.")
    if not image:
        raise HTTPException(status_code=400, detail="No card image was uploaded.")
    try:
        result = await run_in_threadpool(run_vision, bytes(image))
    except GoogleAPICallError:
        raise HTTPException(status_code=502, detail="Google Cloud Vision request failed.")
    except Exception:
        raise HTTPException(status_code=502, detail="Google Cloud Vision could not process the image.")
    if not result["text"].strip():
        raise HTTPException(status_code=422, detail="No readable text found on the card.")
    return result
