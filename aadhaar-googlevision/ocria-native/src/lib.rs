use image::RgbImage;
use jni::objects::{JByteArray, JObject, JString};
use jni::sys::{jint, jstring};
use jni::JNIEnv;
use oar_ocr::oarocr::{
    CtcDecoding, CropStrategy, DbGeometry, DetectionPreprocessing, OAROCRBuilder,
    PageOrientation, ReadingOrder, RecognitionPreprocessing,
};
use oar_ocr::predictors::TextDetectionConfig;
use std::path::Path;
use std::sync::{Mutex, OnceLock};

static OCR_ENGINE: OnceLock<Mutex<Option<oar_ocr::oarocr::OAROCR>>> = OnceLock::new();

fn engine_slot() -> &'static Mutex<Option<oar_ocr::oarocr::OAROCR>> {
    OCR_ENGINE.get_or_init(|| Mutex::new(None))
}

fn java_string(env: &mut JNIEnv<'_>, value: String) -> jstring {
    env.new_string(value)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

fn read_java_string(env: &mut JNIEnv<'_>, value: &JString<'_>) -> Result<String, String> {
    env.get_string(value)
        .map(|s| s.to_string_lossy().into_owned())
        .map_err(|e| format!("JNI string error: {e}"))
}

fn init_engine(model_dir: &str, runtime_path: &str) -> Result<(), String> {
    let mut slot = engine_slot()
        .lock()
        .map_err(|_| "OCR engine lock poisoned".to_string())?;
    if slot.is_some() {
        return Ok(());
    }

    let builder = ort::init_from(Path::new(runtime_path))
        .map_err(|e| format!("Could not load ONNX Runtime: {e}"))?;
    let runtime = builder
        .with_name("zigface-ocria-nano")
        .with_telemetry(false)
        .build()
        .map_err(|e| format!("Could not initialise ONNX Runtime: {e}"))?;

    oar_ocr::core::inference::set_ort_environment(runtime)
        .map_err(|e| format!("Could not install ONNX Runtime environment: {e}"))?;

    // Aadhaar cards use Latin/English OCR only. Build the primary Latin
    // recognizer directly so no script router or CJK/RTL/world recognizers load.
    let model_dir = Path::new(model_dir);
    let ocr = OAROCRBuilder::new(
        model_dir.join("det.onnx"),
        model_dir.join("rec_latin.onnx"),
        model_dir.join("rec_latin.charset.json"),
    )
    // Keep OCRia-nano's Latin recognizer preprocessing while omitting its
    // optional script router and the CJK/RTL/world recognizer models.
    .text_detection_config(TextDetectionConfig {
        score_threshold: 0.5,
        box_threshold: 0.6,
        limit_side_len: Some(1600),
        ..TextDetectionConfig::default()
    })
    .detection_preprocessing(DetectionPreprocessing::AreaLongSide)
    .db_geometry(DbGeometry::LineKernels)
    .recognition_preprocessing(RecognitionPreprocessing::GrayBuckets)
    .ctc_decoding(CtcDecoding::GraphArgmax)
    .region_batch_size(32)
    .crop_strategy(CropStrategy::UprightCubic)
    .split_column_gutters(true)
    .page_orientation(PageOrientation::LineShapes)
    .reading_order(ReadingOrder::Detector)
    .build()
    .map_err(|e| format!("Could not load OCRia-nano-1 English models: {e}"))?;

    *slot = Some(ocr);
    Ok(())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_example_aadhaarscanner_MainActivity_nativeInitOcria(
    mut env: JNIEnv<'_>,
    _this: JObject<'_>,
    model_directory: JString<'_>,
    runtime_path: JString<'_>,
) -> jstring {
    let result = (|| {
        let dir = read_java_string(&mut env, &model_directory)?;
        let runtime = read_java_string(&mut env, &runtime_path)?;
        init_engine(&dir, &runtime)?;
        Ok::<String, String>("OK".to_string())
    })();
    java_string(&mut env, result.unwrap_or_else(|e| format!("ERROR: {e}")))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_example_aadhaarscanner_MainActivity_nativeReadOcriaRgb(
    mut env: JNIEnv<'_>,
    _this: JObject<'_>,
    pixels: JByteArray<'_>,
    width: jint,
    height: jint,
) -> jstring {
    let result = (|| {
        if width <= 0 || height <= 0 || width > 6000 || height > 6000 {
            return Err("Invalid OCR image dimensions.".to_string());
        }

        let bytes = env
            .convert_byte_array(pixels)
            .map_err(|e| format!("Could not read RGB image: {e}"))?;
        let expected = (width as usize)
            .checked_mul(height as usize)
            .and_then(|n| n.checked_mul(3))
            .ok_or_else(|| "OCR image dimensions overflow.".to_string())?;
        if bytes.len() != expected {
            return Err(format!(
                "Invalid RGB buffer: expected {expected} bytes, received {}.",
                bytes.len()
            ));
        }

        let image = RgbImage::from_raw(width as u32, height as u32, bytes)
            .ok_or_else(|| "Could not construct RGB image.".to_string())?;

        let slot = engine_slot()
            .lock()
            .map_err(|_| "OCR engine lock poisoned".to_string())?;
        let ocr = slot
            .as_ref()
            .ok_or_else(|| "OCRia model is not initialized.".to_string())?;
        let mut pages = ocr
            .predict_owned_with_rows(vec![image])
            .map_err(|e| format!("OCRia inference failed: {e}"))?;
        let page = pages
            .pop()
            .ok_or_else(|| "OCRia returned no page.".to_string())?;
        page.page
            .text_by_rows(&page.row_ids)
            .map_err(|e| format!("Could not assemble OCR text: {e}"))
    })();

    java_string(
        &mut env,
        result.unwrap_or_else(|e| format!("[OCR_ERROR] {e}")),
    )
}
