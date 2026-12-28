from __future__ import annotations

import io
import os
from pathlib import Path

import streamlit as st
from PIL import Image
from streamlit_drawable_canvas import st_canvas

from studio_backend import (
    analyse_image_with_chatgpt, box_from_canvas, delete_object, load_registry,
    render_detections, run_visual_prompt_detection, save_object,
)

APP_DIR = Path(__file__).resolve().parent
REGISTRY_DIR = Path(os.environ.get("OS_YOLO_REGISTRY", APP_DIR / "runs" / "visual_prompt_registry"))
DEFAULT_MODEL = os.environ.get("OS_YOLOE_MODEL", "yoloe-11s-seg.pt")

st.set_page_config(page_title="OS-YOLO Visual Prompt Studio", page_icon="🎯",
                   layout="wide", initial_sidebar_state="expanded")
st.markdown(
    """
    <style>
      .block-container { padding-top: 1.6rem; max-width: 1320px; }
      .hero { padding: 1.25rem 1.4rem; border-radius: 18px;
              background: linear-gradient(115deg, rgba(20,184,166,.16), rgba(59,130,246,.12));
              border: 1px solid rgba(128,128,128,.22); margin-bottom: 1rem; }
      .hero h1 { margin: 0 0 .35rem 0; font-size: 2rem; }
      .hero p { margin: 0; opacity: .82; }
    </style>
    """, unsafe_allow_html=True,
)

@st.cache_resource(show_spinner="Loading the visual detector for the first time…")
def load_yoloe(model_name: str):
    from ultralytics import YOLOE
    return YOLOE(model_name)


def open_uploaded(uploaded) -> Image.Image | None:
    if uploaded is None:
        return None
    try:
        return Image.open(uploaded).convert("RGB")
    except Exception:
        st.error("This image could not be opened. Please use JPG, PNG or WEBP.")
        return None


def canvas_dimensions(image: Image.Image, max_width: int = 760, max_height: int = 540):
    scale = min(1.0, max_width / image.width, max_height / image.height)
    size = (max(1, round(image.width * scale)), max(1, round(image.height * scale)))
    return image.resize(size), size


def initial_canvas_drawing(canvas_size: tuple[int, int], normalized_box):
    if not isinstance(normalized_box, dict):
        return None
    try:
        x1, y1, x2, y2 = [float(normalized_box[key]) for key in ("x1", "y1", "x2", "y2")]
        if not (0 <= x1 < x2 <= 1 and 0 <= y1 < y2 <= 1):
            return None
        left, top = x1 * canvas_size[0], y1 * canvas_size[1]
        width, height = (x2 - x1) * canvas_size[0], (y2 - y1) * canvas_size[1]
        return {
            "version": "4.4.0",
            "objects": [{
                "type": "rect", "version": "4.4.0",
                "originX": "left", "originY": "top",
                "left": left, "top": top, "width": width, "height": height,
                "fill": "rgba(0, 220, 120, 0.12)", "stroke": "#00dc78",
                "strokeWidth": 3, "scaleX": 1, "scaleY": 1, "angle": 0,
                "selectable": True, "hasControls": True,
            }],
        }
    except (KeyError, TypeError, ValueError):
        return None


def image_bytes(image: Image.Image) -> bytes:
    buffer = io.BytesIO()
    image.save(buffer, format="PNG")
    return buffer.getvalue()


with st.sidebar:
    st.markdown("## ⚙️ Studio settings")
    model_name = st.text_input("YOLOE model", value=DEFAULT_MODEL,
        help="The first run downloads this checkpoint. Use a compatible YOLOE visual-prompt checkpoint.")
    st.caption("Detection runs locally on this computer after the model is downloaded.")
    st.divider()
    st.markdown("### Optional ChatGPT connection")
    api_key = st.text_input("OpenAI API key", value=os.environ.get("OPENAI_API_KEY", ""),
        type="password", help="Used only when you click Analyze with ChatGPT. It is not written to the object registry.")
    ai_model = st.text_input("AI model", value=os.environ.get("OPENAI_MODEL", "gpt-6.3-astra"))
    st.caption("An API key and API billing are required. Manual registration works without AI.")
    st.divider()
    st.caption(f"Saved object library: {REGISTRY_DIR}")

registry = load_registry(REGISTRY_DIR)
c1, c2, c3 = st.columns(3)
c1.metric("Registered objects", len(registry))
c2.metric("Registration method", "One-shot visual prompt")
c3.metric("Model updates needed", "None")
st.markdown(
    """
    <div class="hero">
      <h1>🎯 OS-YOLO Visual Prompt Studio</h1>
      <p>Upload one reference image, mark the object, give it a name, and register it.
      No coding, dataset preparation, or model retraining for each new object.</p>
    </div>
    """, unsafe_allow_html=True,
)

register_tab, detect_tab, library_tab, help_tab = st.tabs(
    ["① Register an object", "② Detect with camera/image", "③ My object library", "How it works"]
)

with register_tab:
    st.subheader("Register a new object")
    st.write("Choose one clear photo. Draw a rectangle tightly around the object, then save it.")
    upload = st.file_uploader("1. Upload reference image", type=["jpg", "jpeg", "png", "webp"],
                              key="reference_upload")
    reference = open_uploaded(upload)
    if reference is not None:
        signature = f"{upload.name}:{len(upload.getvalue())}:{hash(upload.getvalue())}"
        if st.session_state.get("reference_signature") != signature:
            st.session_state["reference_signature"] = signature
            st.session_state["ai_spec"] = None
            st.session_state["ai_bbox_normalized"] = None
            st.session_state["object_name"] = ""
            st.session_state["object_description"] = ""
            st.session_state.canvas_clear_version = st.session_state.get("canvas_clear_version", 0) + 1
        canvas_image, canvas_size = canvas_dimensions(reference)
        left, right = st.columns([1.6, 1])
        with left:
            st.markdown("**2. Draw one box around the object**")
            st.caption("Drag from one corner to the opposite corner. Draw one box only.")
            if "canvas_clear_version" not in st.session_state:
                st.session_state.canvas_clear_version = 0
            canvas_result = st_canvas(
                fill_color="rgba(0, 220, 120, 0.12)", stroke_width=3, stroke_color="#00dc78",
                background_image=canvas_image,
                initial_drawing=initial_canvas_drawing(
                    canvas_size, st.session_state.get("ai_bbox_normalized")
                ),
                update_streamlit=True,
                height=canvas_size[1], width=canvas_size[0], drawing_mode="rect",
                display_toolbar=True,
                key=f"reference_canvas_{st.session_state.canvas_clear_version}_{upload.name}_{reference.size}",
            )
            if st.button("Clear box and redraw", key="clear_reference_box"):
                st.session_state.canvas_clear_version += 1
                st.rerun()
            bbox = box_from_canvas(canvas_result.json_data if canvas_result else None,
                                   reference.size, canvas_size)
            if bbox:
                st.success(f"Reference box: {', '.join(str(round(v)) for v in bbox)} pixels")
            else:
                st.info("Draw a rectangle around the object to continue.")
        with right:
            st.markdown("**3. Let AI describe it (optional)**")
            hint = st.text_area("What is this object? (optional hint)", key="ai_hint",
                                placeholder="Example: My six-propeller drone", height=92)
            if st.button("✨ Analyze image with ChatGPT", disabled=not bool(api_key.strip()),
                         use_container_width=True):
                try:
                    with st.spinner("ChatGPT is inspecting visible details…"):
                        spec = analyse_image_with_chatgpt(reference, api_key, ai_model, hint)
                    st.session_state["ai_spec"] = spec
                    st.session_state["ai_bbox_normalized"] = spec.get("bbox_normalized")
                    st.session_state["object_name"] = spec["class_name"]
                    st.session_state["object_description"] = spec["description"]
                    st.session_state.canvas_clear_version = st.session_state.get("canvas_clear_version", 0) + 1
                    st.success("AI label and suggested box prepared. Review the box and adjust it if needed.")
                    st.rerun()
                except Exception as exc:
                    st.error(f"AI analysis failed: {exc}")
            if not api_key.strip():
                st.caption("Add an API key in the sidebar to enable AI image description. Manual registration still works.")
            if st.session_state.get("ai_bbox_normalized"):
                st.info("The green box is ChatGPT's approximate region proposal. Check it carefully and resize it before registration.")
            spec = st.session_state.get("ai_spec")
            if spec:
                st.markdown("**AI visual features**")
                for feature in spec.get("visual_features", []):
                    st.markdown(f"- {feature}")
                if spec.get("possible_confusions"):
                    st.markdown("**Possible look-alikes**")
                    st.write(", ".join(spec["possible_confusions"]))
        st.divider()
        st.markdown("**4. Name and register this object**")
        name_col, desc_col = st.columns([1, 2])
        with name_col:
            object_name = st.text_input("Object name / label", key="object_name",
                                        placeholder="e.g. my_hexacopter")
        with desc_col:
            object_description = st.text_input("Description", key="object_description",
                placeholder="Visible shape, colours and distinctive parts")
        st.caption("The reference image, box and label are saved locally as a reusable visual prompt.")
        if st.button("✅ Register object — one-shot", type="primary", use_container_width=True):
            if not bbox:
                st.error("Draw a box around the object first.")
            elif not object_name.strip():
                st.error("Enter an object name.")
            else:
                try:
                    entry = save_object(REGISTRY_DIR, object_name, object_description,
                                        reference, bbox, st.session_state.get("ai_spec", {}))
                    st.success(f"Registered '{entry['name']}'. It is ready for detection; the model was not retrained.")
                    st.session_state["ai_spec"] = None
                    st.session_state["ai_bbox_normalized"] = None
                    st.rerun()
                except Exception as exc:
                    st.error(f"Could not register object: {exc}")
    else:
        st.info("Start by uploading a photo of one object. You can use a phone photo or a rendered 3D view.")

with detect_tab:
    st.subheader("Detect your registered objects")
    if not registry:
        st.info("Your library is empty. Register an object in the first tab.")
    else:
        selected_ids = st.multiselect(
            "Objects to look for", options=[item["id"] for item in registry],
            default=[item["id"] for item in registry],
            format_func=lambda value: next(
                (f"{item['name']} — {item['description'][:48]}" for item in registry if item["id"] == value),
                value),
        )
        selected_entries = [item for item in registry if item["id"] in selected_ids]
        st.caption("Saved reference images and boxes are reused; no retraining occurs.")
        detect_upload = st.file_uploader("Upload a test image", type=["jpg", "jpeg", "png", "webp"],
                                         key="detect_upload")
        camera = st.camera_input("Or take a photo with your camera", key="detect_camera")
        target = open_uploaded(camera if camera is not None else detect_upload)
        conf = st.slider("Detection confidence", min_value=0.05, max_value=0.90, value=0.25, step=0.05)
        image_size = st.select_slider("Detection image size", options=[320, 416, 512, 640, 800], value=640)
        if target is not None:
            st.image(target, caption="Image to inspect", use_container_width=True)
        if st.button("🔎 Detect registered objects", type="primary",
                     disabled=(target is None or not selected_entries), use_container_width=True):
            try:
                with st.spinner("Preparing visual prompts and running YOLOE…"):
                    detector = load_yoloe(model_name.strip() or DEFAULT_MODEL)
                    result = run_visual_prompt_detection(detector, target, selected_entries,
                                                         confidence=conf, image_size=image_size)
                    annotated = render_detections(result, target, selected_entries)
                found = len(result.boxes) if result.boxes is not None else 0
                st.success(f"Detection complete. Found {found} candidate(s).")
                st.image(annotated, caption="OS-YOLO visual-prompt detection", use_container_width=True)
                st.download_button("⬇️ Save detection image", data=image_bytes(annotated),
                    file_name="os_yolo_detection.png", mime="image/png", use_container_width=True)
            except Exception as exc:
                st.error(f"Detection failed: {exc}")
                st.info("Check that the selected checkpoint supports visual prompts and the model dependencies are installed.")

with library_tab:
    st.subheader("Your saved visual object library")
    if not registry:
        st.info("No objects registered yet.")
    for item in registry:
        with st.container(border=True):
            col_img, col_info, col_action = st.columns([1, 2.5, 1])
            with col_img:
                st.image(item["image_path"], use_container_width=True)
            with col_info:
                st.markdown(f"**{item['name']}**")
                st.write(item.get("description") or "No description")
                st.caption(f"Reference box: {item['bbox']} · {item['image_width']} × {item['image_height']}")
                features = item.get("ai_spec", {}).get("visual_features", [])
                if features:
                    st.caption("AI visual cues: " + "; ".join(features[:4]))
            with col_action:
                st.write("")
                if st.button("Delete", key=f"delete_{item['id']}", type="secondary"):
                    if delete_object(REGISTRY_DIR, item["id"]):
                        st.success(f"Deleted {item['name']}.")
                        st.rerun()
                    st.error("Could not delete this object.")

with help_tab:
    st.subheader("Designed for people who do not write code")
    st.markdown(
        """
        1. **Upload** one photo of the object you want to recognise.
        2. **Draw** a rectangle around that object.
        3. **Name it** yourself or select Analyze with ChatGPT to prepare a visible-feature description.
        4. **Register** it once. The photo, coordinates and label are saved in your local object library.
        5. **Detect** it in another photo or with your camera whenever you need.

        ### Does it train YOLO every time?

        No. Registration creates a reusable visual prompt. YOLOE uses the example box and reference image at inference time. The detector's learned weights are not changed. The reference is still processed to condition detections.

        ### Privacy

        - Normal registration and YOLOE detection run on the computer hosting this app.
        - The reference image is sent to OpenAI only when you click **Analyze image with ChatGPT** and have entered an API key.
        - The API key is used for that request and is not saved in the object registry.
        - YOLOE model weights may be downloaded on first use; after that, local inference is possible subject to the runtime dependencies.

        ### Important limitation

        One reference can work well for distinctive objects, but not every object is visually unique. Similar-looking products, very small objects, heavy occlusion, or major appearance changes may require additional reference views. Always test on images that were not used for registration.
        """
    )

st.markdown("---")
st.caption("OS-YOLO research studio · Visual-prompt registration is not gradient training or a guarantee of perfect recognition.")
