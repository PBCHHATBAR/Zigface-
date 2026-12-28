# OS-YOLO Visual Prompt Studio

A local browser app for people who do not want to write commands or prepare a dataset. It provides one-shot visual-prompt registration, optional ChatGPT image description, a persistent object library, and camera/image detection.

## Install

Use Python 3.10 or newer. From this folder:

    pip install -e ".[studio,test]"

The first detector run downloads the default YOLOE visual-prompt checkpoint. Optional ChatGPT analysis uses an OpenAI API key and API billing; it is not required for manual registration.

## Launch the visual window

Windows:

    run_studio.bat

Linux/macOS:

    streamlit run studio.py

Then open the local address printed by Streamlit (normally http://localhost:8501) in a browser. On the same Wi-Fi network, the app can also be opened from a phone using the host computer's local IP if Streamlit is configured to listen on 0.0.0.0. Keep the server on a trusted network.

## Use it

1. Open Register an object and upload a clear reference photograph.
2. Draw one rectangle tightly around the object.
3. Optionally enter an OpenAI API key in the sidebar and choose Analyze image with ChatGPT. Review the generated label and visual description.
4. Press Register object — one-shot.
5. Open Detect with camera/image, upload a new image or take a camera photo, select the registered object, and press Detect registered objects.
6. Your object remains in My object library until deleted.

## What “one-shot” means here

The app stores the reference image, its pixel bounding box and its label. At detection time it passes those as YOLOE visual prompts. It does not update the detector's weights or retrain from scratch. This avoids a training run whenever a new object is registered. The reference prompt is still processed by YOLOE at inference time.

The current UI runs one registered visual reference per object. A later multi-view update can let users add front/side/back examples to the same saved class.

## Privacy

Reference images are stored under runs/visual_prompt_registry by default. Change the path with OS_YOLO_REGISTRY. The app makes no OpenAI call unless the user explicitly clicks the AI analysis button. The typed API key is kept in Streamlit session memory and is not written into registry metadata. Use only a trusted machine/network, and do not expose the local app publicly without authentication.

YOLOE inference runs locally. The initial checkpoint download requires internet access; after it is cached, offline inference depends on the local Python environment and downloaded model files.

## Tests

    pytest -q tests/test_studio_backend.py tests/test_open_vocab_utils.py

The tests cover canvas-to-image coordinate conversion, box validation, and registry save/load/delete. They do not replace an end-to-end test with the actual YOLOE weights and a camera image.

## One-click Windows setup

Run setup_and_run_studio.bat. It creates a local virtual environment, installs the Studio dependencies, then opens the browser app. The initial setup downloads PyTorch, Streamlit, Ultralytics and its YOLOE checkpoint, so it needs internet and several gigabytes of free disk space. Subsequent launches reuse the environment.
