import math

import torch
import torch.nn.functional as F

from .model import object_embedding


def _level(w, h):
    side = max(w, h)
    return 0 if side < 0.15 else (1 if side < 0.40 else 2)


def detection_loss(outputs, targets):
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
                target_box = torch.tensor([gx - ix, gy - iy, math.log(max(bw * width, 1e-4)),
                                           math.log(max(bh * height, 1e-4))], device=device)
                pred = box[batch_index, :, iy, ix]
                pred = torch.cat((pred[:2].sigmoid(), pred[2:].clamp(-8, 8)))
                positive_boxes.append(F.smooth_l1_loss(pred, target_box, beta=0.1))
        object_losses.append(F.binary_cross_entropy_with_logits(obj, obj_target,
                              pos_weight=torch.tensor(5.0, device=device)))
        if positive_boxes:
            box_losses.append(torch.stack(positive_boxes).mean())
    obj_loss = torch.stack(object_losses).mean()
    box_loss = torch.stack(box_losses).mean() if box_losses else obj_loss.new_zeros(())
    return obj_loss + 2.0 * box_loss


def episodic_match_loss(support_outputs, query_outputs, targets, episode_classes):
    support = F.normalize(support_outputs[0][2].mean(dim=(2, 3)), dim=1, eps=1e-6)
    similarities, labels = [], []
    for batch_index, rows in enumerate(targets):
        for row in rows:
            query = object_embedding(query_outputs, batch_index, row[1:5])
            similarities.append((query * support[batch_index]).sum())
            labels.append(float(int(row[0]) == int(episode_classes[batch_index])))
    if not similarities:
        return support.new_zeros(())
    logits = torch.stack(similarities) * 8.0
    target = torch.tensor(labels, device=logits.device, dtype=logits.dtype)
    return F.binary_cross_entropy_with_logits(logits, target)
