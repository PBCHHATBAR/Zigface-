import torch

from os_yolo.loss import detection_loss, distillation_loss, episodic_match_loss
from os_yolo.model import OSYolo, OSYoloConfig


def test_feature_shapes_and_multiscale_support_embeddings():
    model = OSYolo(OSYoloConfig(image_size=64, embedding_dim=24, width=0.5)).eval()
    images = torch.randn(2, 3, 64, 64)
    with torch.inference_mode():
        outputs = model(images)
        prototypes = model.encode_support(images)
    assert [x[0].shape[-2:] for x in outputs] == [(8, 8), (4, 4), (2, 2)]
    assert all(x[1].shape[1] == 4 for x in outputs)
    assert prototypes.shape == (2, 3, 24)
    assert torch.allclose(prototypes.norm(dim=-1), torch.ones(2, 3), atol=1e-4)


def test_n_way_matching_and_detection_loss_backpropagate():
    model = OSYolo(OSYoloConfig(image_size=64, embedding_dim=24, width=0.5))
    support = torch.rand(2, 3, 64, 64)
    query = torch.rand(2, 3, 64, 64)
    support_out, query_out = model(support), model(query)
    classes = torch.tensor([[4, 9]], dtype=torch.long)
    targets = [[
        torch.tensor([[4, .30, .35, .12, .14], [9, .72, .70, .30, .28]], dtype=torch.float32),
        torch.tensor([[9, .48, .52, .18, .20]], dtype=torch.float32),
    ]]
    detection_targets = [targets[0][0], targets[0][1]]
    det = detection_loss(query_out, detection_targets)
    match = episodic_match_loss(support_out, query_out, targets, classes)
    total = det + 0.5 * match
    assert torch.isfinite(total)
    assert match.item() > 0
    total.backward()
    assert model.heads[0].embedding.weight.grad is not None


def test_distillation_loss_matches_student_teacher_shapes():
    student = OSYolo(OSYoloConfig(image_size=64, embedding_dim=24, width=0.5))
    teacher = OSYolo(OSYoloConfig(image_size=64, embedding_dim=24, width=1.0)).eval()
    images = torch.rand(2, 3, 64, 64)
    student_outputs = student(images)
    with torch.no_grad():
        teacher_outputs = teacher(images)
    loss = distillation_loss(student_outputs, teacher_outputs)
    assert torch.isfinite(loss)
    loss.backward()
    assert student.heads[0].objectness.weight.grad is not None
    assert all(parameter.grad is None for parameter in teacher.parameters())
