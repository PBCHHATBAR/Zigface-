import hmac
import os
from typing import Any

from fastapi import FastAPI, Header, HTTPException, Request
from fastapi.concurrency import run_in_threadpool
from google.cloud import vision
from google.api_core.exceptions import GoogleAPICallError

MAX_IMAGE_BYTES = 5 * 1024 * 1024
ALLOWED_TYPES = {"image/jpeg", "image/png"}
app = FastAPI(title="Zig ID Cloud Vision Gateway", version="1.0.0")


@app.middleware("http")
async def privacy_headers(request: Request, call_next):
    response = await call_next(request)
    response.headers["Cache-Control"] = "no-store, private"
    response.headers["Pragma"] = "no-cache"
    response.headers["X-Content-Type-Options"] = "nosniff"
    return response


def verify_client_token(authorization: str | None) -> None:
    expected = os.environ.get("IDCARD_OCR_TOKEN", "")
    if not expected:
        raise HTTPException(status_code=503, detail="OCR service token is not configured.")
    if not authorization or not authorization.startswith("Bearer "):
        raise HTTPException(status_code=401, detail="Missing bearer access token.")
    supplied = authorization[7:].strip()
    if not supplied or not hmac.compare_digest(supplied, expected):
        raise HTTPException(status_code=401, detail="Invalid access token.")


def paragraph_text(block: Any) -> str:
    paragraphs: list[str] = []
    for paragraph in block.paragraphs:
        words: list[str] = []
        for word in paragraph.words:
            words.append("".join(symbol.text for symbol in word.symbols))
        if words:
            paragraphs.append(" ".join(words))
    return "\n".join(paragraphs)


def detect_document_text(image_bytes: bytes) -> dict[str, Any]:
    # Cloud Run's attached service identity supplies Application Default Credentials.
    client = vision.ImageAnnotatorClient()
    image = vision.Image(content=image_bytes)
    context = vision.ImageContext(language_hints=["en", "hi", "gu"])
    result = client.document_text_detection(image=image, image_context=context)

    if result.error.message:
        raise RuntimeError(result.error.message)

    annotation = result.full_text_annotation
    if annotation is None or not annotation.text.strip():
        return {"text": "", "blocks": [], "provider": "google-cloud-vision"}

    blocks: list[dict[str, Any]] = []
    for page_index, page in enumerate(annotation.pages):
        for block_index, block in enumerate(page.blocks):
            vertices = []
            for vertex in block.bounding_box.vertices:
                vertices.append({"x": int(vertex.x or 0), "y": int(vertex.y or 0)})
            text = paragraph_text(block).strip()
            if text:
                blocks.append({
                    "page": page_index,
                    "index": block_index,
                    "text": text,
                    "vertices": vertices,
                })

    page_info = [{"width": int(page.width), "height": int(page.height)} for page in annotation.pages]
    return {
        "text": annotation.text,
        "blocks": blocks,
        "pages": page_info,
        "provider": "google-cloud-vision",
        "feature": "DOCUMENT_TEXT_DETECTION",
    }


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
            raise HTTPException(status_code=413, detail="Image exceeds the 5 MB upload limit.")

    if not image:
        raise HTTPException(status_code=400, detail="No image was uploaded.")

    try:
        result = await run_in_threadpool(detect_document_text, bytes(image))
    except GoogleAPICallError:
        raise HTTPException(status_code=502, detail="Google Cloud Vision request failed. Check the Cloud Vision API and service identity.")
    except Exception:
        raise HTTPException(status_code=502, detail="Cloud Vision could not process this image.")

    if not result.get("text"):
        raise HTTPException(status_code=422, detail="No readable text found. Improve focus, lighting, and card framing.")
    return result
