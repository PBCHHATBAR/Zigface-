import pytest

from open_vocab_utils import data_yaml_text, normalize_prompts, xyxy_to_yolo


def test_normalize_prompts_collapses_whitespace_and_duplicates():
    assert normalize_prompts(["  red   fire extinguisher ", "RED fire extinguisher", "helmet"]) == [
        "red fire extinguisher", "helmet"
    ]


def test_normalize_prompts_rejects_empty_and_too_many_classes():
    with pytest.raises(ValueError):
        normalize_prompts([" ", ""])
    with pytest.raises(ValueError):
        normalize_prompts([f"class {index}" for index in range(81)])


def test_xyxy_to_yolo_clips_and_normalizes_coordinates():
    row = xyxy_to_yolo((-10, 10, 60, 90), 100, 100, 2)
    assert row == "2 0.300000 0.500000 0.600000 0.800000"
    assert xyxy_to_yolo((10, 10, 10, 20), 100, 100, 0) is None


def test_data_yaml_contains_absolute_root_and_prompt_names(tmp_path):
    content = data_yaml_text(tmp_path, ["red fire extinguisher", "safety helmet"])
    assert f'path: "{tmp_path.resolve()}"' in content
    assert 'names: ["red fire extinguisher", "safety helmet"]' in content
