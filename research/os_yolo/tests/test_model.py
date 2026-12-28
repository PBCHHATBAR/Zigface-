import torch

from os_yolo.loss import detection_loss, episodic_match_loss
from os_yolo.model import OSYolo, OSYoloConfig


def test_feature_shapes_and_embedding_normalization():
    model = OSYolo(OSYoloConfig(image_size=320, embedding_dim=32)).eval()
    images = torch.randn(2, 3, 320, 320)
    with torch.inference_mode():
        outputs = model(images)
        prototype = model.encode_support(images)
    assert [x[0].shape[-2:] for x in outputs] == [(40, 40), (20, 20), (10, 10)]
    assert all(x[1].shape[1] == 4 for x in outputs)
    assert prototype.shape == (2, 32)
    assert torch.allclose(prototype.norm(dim=1), torch.ones(2), atol=1e-4)


def test_detection_and_episode_loss_backpropagate():
    model = OSYolo(OSYoloConfig(image_size=320, embedding_dim=32))
    support, query = torch.rand(2, 3, 320, 320), torch.rand(2, 3, 320, 320)
    support_out, query_out = model(support), model(query)
    targets = [
        torch.tensor([[0, .40, .45, .20, .24], [1, .72, .70, .35, .30]], dtype=torch.float32),
        torch.tensor([[1, .55, .52, .10, .12]], dtype=torch.float32),
    ]
    classes = torch.tensor([0, 1])
    loss = detection_loss(query_out, targets) + .5 * episodic_match_loss(support_out, query_out, targets, classes)
    assert torch.isfinite(loss)
    loss.backward()
    assert model.heads[0].embedding.weight.grad is not None
