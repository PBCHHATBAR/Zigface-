import torch

from os_yolo.memory import add_exemplar, empty_memory, get_exemplars


def test_multiview_memory_keeps_bounded_exemplars():
    memory = empty_memory()
    for _ in range(4):
        add_exemplar(memory, "drone", torch.randn(3, 16), max_exemplars=3)
    result = get_exemplars(memory["classes"]["drone"])
    assert result.shape == (3, 3, 16)
    assert memory["classes"]["drone"]["count"] == 4
    assert torch.allclose(result.norm(dim=-1), torch.ones(3, 3), atol=1e-5)


def test_legacy_v1_prototype_loads_at_all_scales():
    legacy = {"prototype": [1.0, 0.0, 0.0, 0.0]}
    result = get_exemplars(legacy)
    assert result.shape == (1, 3, 4)
    assert torch.allclose(result[0, 0], result[0, 1])
    memory = {"format": "os-yolo-memory-v1", "classes": {"old": legacy}}
    add_exemplar(memory, "old", torch.randn(3, 4))
    assert get_exemplars(memory["classes"]["old"]).shape == (2, 3, 4)
