from pathlib import Path

import pytest
from PIL import Image

from studio_backend import box_from_canvas, clamp_box, delete_object, load_registry, save_object


def test_box_from_canvas_scales_to_original_image_coordinates():
    canvas = {"objects": [{
        "type": "rect", "left": 10, "top": 20, "width": 100, "height": 50,
        "scaleX": 1, "scaleY": 1,
    }]}
    assert box_from_canvas(canvas, (1600, 800), (800, 400)) == [20.0, 40.0, 220.0, 140.0]


def test_box_from_canvas_uses_last_rectangle_and_ignores_other_shapes():
    canvas = {"objects": [
        {"type": "rect", "left": 2, "top": 4, "width": 10, "height": 10},
        {"type": "path", "left": 0, "top": 0, "width": 20, "height": 20},
        {"type": "rect", "left": 20, "top": 30, "width": 40, "height": 50},
    ]}
    assert box_from_canvas(canvas, (100, 100), (100, 100)) == [20.0, 30.0, 60.0, 80.0]


def test_box_from_canvas_empty_or_tiny_selection_returns_none():
    assert box_from_canvas({}, (100, 100), (100, 100)) is None
    canvas = {"objects": [{"type": "rect", "left": 1, "top": 1, "width": 1, "height": 1}]}
    assert box_from_canvas(canvas, (100, 100), (100, 100)) is None


def test_clamp_box_clips_edges_and_rejects_tiny_boxes():
    assert clamp_box([-10, 5, 120, 50], (100, 100)) == [0.0, 5.0, 100.0, 50.0]
    with pytest.raises(ValueError):
        clamp_box([5, 5, 6, 20], (100, 100))


def test_save_load_and_delete_visual_prompt(tmp_path: Path):
    image = Image.new("RGB", (100, 80), "white")
    entry = save_object(tmp_path, "My Drone", "six rotor drone", image, [5, 6, 90, 70],
                        {"visual_features": ["six propellers"]})
    loaded = load_registry(tmp_path)
    assert len(loaded) == 1
    assert loaded[0]["name"] == "My Drone"
    assert Path(loaded[0]["image_path"]).is_file()
    assert loaded[0]["bbox"] == [5.0, 6.0, 90.0, 70.0]
    assert delete_object(tmp_path, entry["id"])
    assert load_registry(tmp_path) == []
    assert not delete_object(tmp_path, "../")

 
def test_box_from_canvas_preserves_scaled_fabric_rectangle():
    canvas = {"objects": [{
        "type": "rect", "left": 10, "top": 10, "width": 20, "height": 30,
        "scaleX": 2, "scaleY": 1.5,
    }]}
    assert box_from_canvas(canvas, (200, 200), (100, 100)) == [20.0, 20.0, 100.0, 110.0]
