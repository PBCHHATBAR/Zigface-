from __future__ import annotations

import math

import torch
from torch import Tensor
import torch.nn.functional as F

from .model import choose_level, object_embedding


def _level(w: float, h: float) -> int:
    side = max(w, h)
    return 0 if side < 0.15 else (1 if side < 0.40 else 2)


def detection_loss(outputs, targets):
    """Class-agnostic centre-based objectness and box regression loss."""
    device = outputs[0][0].device
    object_losses, box_losses = [], []
    for level, (obj, box, _) in enumerate(outputs):
        _, _, height, width = obj.shape
        obj_target = torch.zeros_like(obj)
        positive_boxes = []
        for batch_index, rows in enumerate(targets):
            for row in rows:
                _, cx, cy, bw, bh = [float(v) for v in row]
                if _level(bw, bh) != level:
                    continue
                gx, gy = cx * width, cy * height
                ix, iy = min(max(int(gx), 0), width - 1), min(max(int(gy), 0), height - 1)
                obj_target[batch_index, 0, iy, ix] = 1
                target_box = torch.tensor([gx-ix, gy-iy, math.log(max(bw*width, 1e-4)),
                                           math.log(max(bh*height, 1e-4))], device=device, dtype=box.dtype)
                pred = box[batch_index, :, iy, ix]
                pred = torch.cat((pred[:2].sigmoid(), pred[2:].clamp(-8, 8)))
                positive_boxes.append(F.smooth_l1_loss(pred, target_box, beta=0.1))
        object_losses.append(F.binary_cross_entropy_with_logits(obj, obj_target,
                              pos_weight=torch.tensor(5.0, device=device, dtype=obj.dtype)))
        if positive_boxes:
            box_losses.append(torch.stack(positive_boxes).mean())
    obj_loss = torch.stack(object_losses).mean()
    box_loss = torch.stack(box_losses).mean() if box_losses else obj_loss.new_zeros(())
    return obj_loss + 2.0 * box_loss


def episodic_match_loss(support_outputs, query_outputs, targets, episode_classes):
    """N-way cross-entropy between each query object and all episode supports."""
    batch_size, n_way = episode_classes.shape
    support_by_level = []
    for _, _, emb in support_outputs:
        pooled = F.normalize(emb.mean(dim=(2, 3)), dim=1, eps=1e-6)
        support_by_level.append(pooled.reshape(batch_size, n_way, -1))

    losses = []
    for episode_index in range(batch_size):
        class_to_slot = {int(class_id): slot for slot, class_id in enumerate(episode_classes[episode_index].tolist())}
        for query_slot in range(n_way):
            flat_query_index = episode_index * n_way + query_slot
            rows = targets[episode_index][query_slot]
            for row in rows:
                target_slot = class_to_slot.get(int(row[0]))
                if target_slot is None:
                    continue
                query_vector = object_embedding(query_outputs, flat_query_index, row[1:5])
                level = choose_level(row[3:5])
                prototypes = support_by_level[level][episode_index]
                logits = torch.mv(prototypes, query_vector) * 12.0
                target = torch.tensor([target_slot], dtype=torch.long, device=logits.device)
                losses.append(F.cross_entropy(logits.unsqueeze(0), target))
    if not losses:
        return support_outputs[0][2].new_zeros(())
    return torch.stack(losses).mean()


def distillation_loss(student_outputs, teacher_outputs, temperature: float = 2.0) -> Tensor:
    """Multi-scale teacher-to-student distillation for objectness, boxes, embeddings."""
    if temperature <= 0:
        raise ValueError("temperature must be positive")
    terms = []
    t2 = temperature * temperature
    for student, teacher in zip(student_outputs, teacher_outputs):
        s_obj, s_box, s_emb = student
        t_obj, t_box, t_emb = (value.detach() for value in teacher)
        if s_obj.shape != t_obj.shape or s_box.shape != t_box.shape or s_emb.shape != t_emb.shape:
            raise ValueError("Teacher/student outputs must have matching spatial and embedding shapes")
        soft_targets = torch.sigmoid(t_obj / temperature)
        obj_term = F.binary_cross_entropy_with_logits(s_obj / temperature, soft_targets) * t2
        box_term = F.smooth_l1_loss(s_box, t_box)
        embedding_term = (1.0 - F.cosine_similarity(s_emb, t_emb, dim=1, eps=1e-6)).mean()
        terms.append(obj_term + box_term + embedding_term)
    return torch.stack(terms).mean()
