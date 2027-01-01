use jni::objects::{JByteBuffer, JClass, JString};
use jni::sys::{jboolean, jfloatArray, jint, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use rten::{Model, ValueView};
use std::sync::{Mutex, OnceLock};
use std::time::Instant;

const INPUT: usize = 128;
const ANCHORS: usize = 896;
const SCORE_THRESHOLD: f32 = 0.55;
const NMS_IOU: f32 = 0.30;
const MAX_FACES: usize = 10;

struct Engine {
    model: Model,
    input: Vec<f32>,
}

static ENGINE: OnceLock<Mutex<Option<Engine>>> = OnceLock::new();

#[derive(Clone, Copy, Debug)]
struct Detection {
    x1: f32,
    y1: f32,
    x2: f32,
    y2: f32,
    score: f32,
}

#[derive(Clone, Copy)]
struct YuvFrame<'a> {
    y: &'a [u8],
    u: &'a [u8],
    v: &'a [u8],
    width: usize,
    height: usize,
    y_stride: usize,
    uv_stride: usize,
    uv_pixel_stride: usize,
    rotation: i32,
}

#[no_mangle]
pub extern "system" fn Java_com_zigface_rustface_MainActivity_nativeInit(
    mut env: JNIEnv,
    _class: JClass,
    model_path: JString,
) -> jboolean {
    let path = match env.get_string(&model_path) {
        Ok(value) => value.to_string_lossy().into_owned(),
        Err(_) => return JNI_FALSE,
    };

    let model = match Model::load_file(path) {
        Ok(value) => value,
        Err(_) => return JNI_FALSE,
    };

    if model.node_id("input").is_err()
        || model.node_id("regressors").is_err()
        || model.node_id("classificators").is_err()
    {
        return JNI_FALSE;
    }

    let engine = Engine {
        model,
        input: vec![0.0; INPUT * INPUT * 3],
    };

    let lock = ENGINE.get_or_init(|| Mutex::new(None));
    match lock.lock() {
        Ok(mut slot) => {
            *slot = Some(engine);
            JNI_TRUE
        }
        Err(_) => JNI_FALSE,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_zigface_rustface_MainActivity_nativeDetect(
    mut env: JNIEnv,
    _class: JClass,
    y_plane: JByteBuffer,
    u_plane: JByteBuffer,
    v_plane: JByteBuffer,
    width: jint,
    height: jint,
    y_row_stride: jint,
    uv_row_stride: jint,
    uv_pixel_stride: jint,
    rotation_degrees: jint,
) -> jfloatArray {
    let empty = [0.0f32, 0.0, 0.0];

    let y_ptr = match env.get_direct_buffer_address(&y_plane) {
        Ok(ptr) if !ptr.is_null() => ptr,
        _ => return make_float_array(&mut env, &empty),
    };
    let u_ptr = match env.get_direct_buffer_address(&u_plane) {
        Ok(ptr) if !ptr.is_null() => ptr,
        _ => return make_float_array(&mut env, &empty),
    };
    let v_ptr = match env.get_direct_buffer_address(&v_plane) {
        Ok(ptr) if !ptr.is_null() => ptr,
        _ => return make_float_array(&mut env, &empty),
    };

    let y_capacity = match env.get_direct_buffer_capacity(&y_plane) {
        Ok(value) => value as usize,
        Err(_) => return make_float_array(&mut env, &empty),
    };
    let u_capacity = match env.get_direct_buffer_capacity(&u_plane) {
        Ok(value) => value as usize,
        Err(_) => return make_float_array(&mut env, &empty),
    };
    let v_capacity = match env.get_direct_buffer_capacity(&v_plane) {
        Ok(value) => value as usize,
        Err(_) => return make_float_array(&mut env, &empty),
    };

    if width <= 0 || height <= 0 || y_row_stride <= 0 || uv_row_stride <= 0 || uv_pixel_stride <= 0 {
        return make_float_array(&mut env, &empty);
    }

    let w = width as usize;
    let h = height as usize;
    let ys = y_row_stride as usize;
    let uvs = uv_row_stride as usize;
    let uvps = uv_pixel_stride as usize;
    let required_y = ys.saturating_mul(h.saturating_sub(1)).saturating_add(w);
    let chroma_rows = (h + 1) / 2;
    let chroma_cols = (w + 1) / 2;
    let required_uv = uvs
        .saturating_mul(chroma_rows.saturating_sub(1))
        .saturating_add(chroma_cols.saturating_sub(1).saturating_mul(uvps))
        .saturating_add(1);
    if y_capacity < required_y || u_capacity < required_uv || v_capacity < required_uv {
        return make_float_array(&mut env, &empty);
    }

    // CameraX planes are direct buffers: do not copy full-resolution YUV planes
    // into temporary Java byte arrays for every analyzed frame.
    let y = unsafe { std::slice::from_raw_parts(y_ptr as *const u8, y_capacity) };
    let u = unsafe { std::slice::from_raw_parts(u_ptr as *const u8, u_capacity) };
    let v = unsafe { std::slice::from_raw_parts(v_ptr as *const u8, v_capacity) };

    let frame = YuvFrame {
        y, u, v,
        width: w,
        height: h,
        y_stride: ys,
        uv_stride: uvs,
        uv_pixel_stride: uvps,
        rotation: rotation_degrees,
    };

    let lock = ENGINE.get_or_init(|| Mutex::new(None));
    let mut guard = match lock.lock() {
        Ok(value) => value,
        Err(_) => return make_float_array(&mut env, &empty),
    };
    let engine = match guard.as_mut() {
        Some(value) => value,
        None => return make_float_array(&mut env, &empty),
    };

    let output = match run_detection(engine, &frame) {
        Ok(values) => values,
        Err(_) => empty.to_vec(),
    };
    make_float_array(&mut env, &output)
}

fn make_float_array(env: &mut JNIEnv, values: &[f32]) -> jfloatArray {
    match env.new_float_array(values.len() as jint) {
        Ok(array) => {
            if env.set_float_array_region(&array, 0, values).is_ok() {
                array.into_raw()
            } else {
                std::ptr::null_mut()
            }
        }
        Err(_) => std::ptr::null_mut(),
    }
}

fn run_detection(engine: &mut Engine, frame: &YuvFrame<'_>) -> Result<Vec<f32>, Box<dyn std::error::Error>> {
    let started = Instant::now();
    let (upright_w, upright_h, pad_x, pad_y, scale) =
        preprocess_yuv(frame, &mut engine.input)?;
    let input_ready = Instant::now();

    let input = ValueView::from_shape([1, INPUT, INPUT, 3], &engine.input)?;
    let input_id = engine.model.node_id("input")?;
    let regressors_id = engine.model.node_id("regressors")?;
    let scores_id = engine.model.node_id("classificators")?;

    let [regressors, scores] = engine.model.run_n(
        vec![(input_id, input.into())],
        [regressors_id, scores_id],
        None,
    )?;
    let infer_ms = input_ready.elapsed().as_secs_f32() * 1000.0;
    let (_, reg_data) = regressors.into_shape_vec::<f32, 3>()?;
    let (_, score_data) = scores.into_shape_vec::<f32, 3>()?;

    let detections = weighted_nms(decode_faces(&reg_data, &score_data));
    let mut result = Vec::with_capacity(3 + detections.len() * 5);
    let rust_ms = started.elapsed().as_secs_f32() * 1000.0;
    result.push(infer_ms);
    result.push(rust_ms);
    result.push(0.0);

    for det in detections.into_iter().take(MAX_FACES) {
        let x1 = ((det.x1 * INPUT as f32 - pad_x) / scale / upright_w as f32).clamp(0.0, 1.0);
        let y1 = ((det.y1 * INPUT as f32 - pad_y) / scale / upright_h as f32).clamp(0.0, 1.0);
        let x2 = ((det.x2 * INPUT as f32 - pad_x) / scale / upright_w as f32).clamp(0.0, 1.0);
        let y2 = ((det.y2 * INPUT as f32 - pad_y) / scale / upright_h as f32).clamp(0.0, 1.0);
        if x2 > x1 && y2 > y1 {
            result.extend_from_slice(&[x1, y1, x2, y2, det.score]);
        }
    }
    result[2] = ((result.len() - 3) / 5) as f32;
    Ok(result)
}

fn preprocess_yuv(
    frame: &YuvFrame<'_>,
    output: &mut [f32],
) -> Result<(usize, usize, f32, f32, f32), Box<dyn std::error::Error>> {
    let rotation = frame.rotation.rem_euclid(360);
    let (upright_w, upright_h) = if rotation == 90 || rotation == 270 {
        (frame.height, frame.width)
    } else {
        (frame.width, frame.height)
    };

    let scale = (INPUT as f32 / upright_w as f32)
        .min(INPUT as f32 / upright_h as f32);
    let resized_w = upright_w as f32 * scale;
    let resized_h = upright_h as f32 * scale;
    let pad_x = (INPUT as f32 - resized_w) * 0.5;
    let pad_y = (INPUT as f32 - resized_h) * 0.5;
    output.fill(0.0);

    for out_y in 0..INPUT {
        let upright_y = (out_y as f32 + 0.5 - pad_y) / scale;
        if upright_y < 0.0 || upright_y >= upright_h as f32 {
            continue;
        }
        for out_x in 0..INPUT {
            let upright_x = (out_x as f32 + 0.5 - pad_x) / scale;
            if upright_x < 0.0 || upright_x >= upright_w as f32 {
                continue;
            }
            let (src_x, src_y) = upright_to_source(
                upright_x as usize,
                upright_y as usize,
                frame.width,
                frame.height,
                rotation,
            );
            let y_index = src_y * frame.y_stride + src_x;
            let uv_index = (src_y / 2) * frame.uv_stride
                + (src_x / 2) * frame.uv_pixel_stride;
            if y_index >= frame.y.len() || uv_index >= frame.u.len() || uv_index >= frame.v.len() {
                continue;
            }

            let yy = (frame.y[y_index] as i32 - 16).max(0);
            let uu = frame.u[uv_index] as i32 - 128;
            let vv = frame.v[uv_index] as i32 - 128;
            let red = ((298 * yy + 409 * vv + 128) >> 8).clamp(0, 255);
            let green = ((298 * yy - 100 * uu - 208 * vv + 128) >> 8).clamp(0, 255);
            let blue = ((298 * yy + 516 * uu + 128) >> 8).clamp(0, 255);

            let dst = (out_y * INPUT + out_x) * 3;
            output[dst] = (red as f32 - 127.5) / 127.5;
            output[dst + 1] = (green as f32 - 127.5) / 127.5;
            output[dst + 2] = (blue as f32 - 127.5) / 127.5;
        }
    }

    Ok((upright_w, upright_h, pad_x, pad_y, scale))
}

fn upright_to_source(
    x: usize,
    y: usize,
    source_w: usize,
    source_h: usize,
    rotation: i32,
) -> (usize, usize) {
    match rotation {
        90 => (y.min(source_w - 1), source_h - 1 - x.min(source_h - 1)),
        180 => (source_w - 1 - x.min(source_w - 1), source_h - 1 - y.min(source_h - 1)),
        270 => (source_w - 1 - y.min(source_w - 1), x.min(source_h - 1)),
        _ => (x.min(source_w - 1), y.min(source_h - 1)),
    }
}

fn decode_faces(regressors: &[f32], scores: &[f32]) -> Vec<Detection> {
    if regressors.len() < ANCHORS * 16 || scores.len() < ANCHORS {
        return Vec::new();
    }

    let mut anchors = Vec::with_capacity(ANCHORS);
    for (grid, repeats) in [(16usize, 2usize), (8usize, 6usize)] {
        for y in 0..grid {
            for x in 0..grid {
                let cx = (x as f32 + 0.5) / grid as f32;
                let cy = (y as f32 + 0.5) / grid as f32;
                for _ in 0..repeats {
                    anchors.push((cx, cy));
                }
            }
        }
    }

    let mut out = Vec::with_capacity(64);
    for index in 0..ANCHORS {
        let logit = scores[index].clamp(-100.0, 100.0);
        let confidence = 1.0 / (1.0 + (-logit).exp());
        if confidence < SCORE_THRESHOLD {
            continue;
        }

        let row = &regressors[index * 16..index * 16 + 16];
        let (anchor_x, anchor_y) = anchors[index];
        let cx = row[0] / INPUT as f32 + anchor_x;
        let cy = row[1] / INPUT as f32 + anchor_y;
        let width = row[2] / INPUT as f32;
        let height = row[3] / INPUT as f32;
        let detection = Detection {
            x1: cx - width * 0.5,
            y1: cy - height * 0.5,
            x2: cx + width * 0.5,
            y2: cy + height * 0.5,
            score: confidence,
        };
        if detection.x2 > detection.x1 && detection.y2 > detection.y1 {
            out.push(detection);
        }
    }
    out
}

fn intersection_over_union(a: Detection, b: Detection) -> f32 {
    let left = a.x1.max(b.x1);
    let top = a.y1.max(b.y1);
    let right = a.x2.min(b.x2);
    let bottom = a.y2.min(b.y2);
    let intersection = (right - left).max(0.0) * (bottom - top).max(0.0);
    let area_a = (a.x2 - a.x1).max(0.0) * (a.y2 - a.y1).max(0.0);
    let area_b = (b.x2 - b.x1).max(0.0) * (b.y2 - b.y1).max(0.0);
    intersection / (area_a + area_b - intersection + 1.0e-6)
}

fn weighted_nms(mut detections: Vec<Detection>) -> Vec<Detection> {
    detections.sort_by(|a, b| b.score.total_cmp(&a.score));
    let mut merged = Vec::with_capacity(MAX_FACES);

    while !detections.is_empty() && merged.len() < MAX_FACES {
        let best = detections.remove(0);
        let mut weight_sum = best.score;
        let mut x1 = best.x1 * best.score;
        let mut y1 = best.y1 * best.score;
        let mut x2 = best.x2 * best.score;
        let mut y2 = best.y2 * best.score;
        let mut remaining = Vec::with_capacity(detections.len());

        for candidate in detections.drain(..) {
            if intersection_over_union(best, candidate) > NMS_IOU {
                weight_sum += candidate.score;
                x1 += candidate.x1 * candidate.score;
                y1 += candidate.y1 * candidate.score;
                x2 += candidate.x2 * candidate.score;
                y2 += candidate.y2 * candidate.score;
            } else {
                remaining.push(candidate);
            }
        }

        merged.push(Detection {
            x1: x1 / weight_sum,
            y1: y1 / weight_sum,
            x2: x2 / weight_sum,
            y2: y2 / weight_sum,
            score: best.score,
        });
        detections = remaining;
    }
    merged
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn short_range_anchor_layout_has_896_entries() {
        let count = 16 * 16 * 2 + 8 * 8 * 6;
        assert_eq!(count, ANCHORS);
    }

    #[test]
    fn nms_merges_overlapping_boxes_and_keeps_separate_faces() {
        let boxes = vec![
            Detection { x1: 0.1, y1: 0.1, x2: 0.4, y2: 0.4, score: 0.95 },
            Detection { x1: 0.11, y1: 0.1, x2: 0.41, y2: 0.4, score: 0.90 },
            Detection { x1: 0.6, y1: 0.2, x2: 0.9, y2: 0.5, score: 0.88 },
        ];
        let merged = weighted_nms(boxes);
        assert_eq!(merged.len(), 2);
        assert!(merged[0].score >= merged[1].score);
    }
}
