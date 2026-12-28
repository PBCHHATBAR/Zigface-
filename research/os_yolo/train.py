from __future__ import annotations

import argparse
from pathlib import Path

import torch
from torch.utils.data import DataLoader
from tqdm import tqdm

from os_yolo.data import YoloEpisodeDataset, collate_episodes
from os_yolo.loss import detection_loss, distillation_loss, episodic_match_loss
from os_yolo.model import OSYolo, OSYoloConfig


def parse_args():
    parser = argparse.ArgumentParser(description="N-way meta-train OS-YOLO; optionally distil a compact student")
    parser.add_argument("--images", required=True)
    parser.add_argument("--labels", required=True)
    parser.add_argument("--out", default="runs/os_yolo.pt")
    parser.add_argument("--epochs", type=int, default=80)
    parser.add_argument("--episodes-per-epoch", type=int, default=2000)
    parser.add_argument("--batch-size", type=int, default=4, help="Number of N-way episodes per batch")
    parser.add_argument("--n-way", type=int, default=3)
    parser.add_argument("--image-size", type=int, default=320)
    parser.add_argument("--embedding-dim", type=int, default=64)
    parser.add_argument("--width", type=float, default=1.0, help="Backbone width multiplier; e.g. 0.5 for mobile student")
    parser.add_argument("--lr", type=float, default=3e-4)
    parser.add_argument("--workers", type=int, default=2)
    parser.add_argument("--teacher-weights", default=None, help="Optional larger OS-YOLO checkpoint for distillation")
    parser.add_argument("--distill-weight", type=float, default=0.5)
    parser.add_argument("--device", default="cuda" if torch.cuda.is_available() else "cpu")
    return parser.parse_args()


def _load_teacher(path: str, device: torch.device, image_size: int, embedding_dim: int):
    checkpoint = torch.load(path, map_location=device, weights_only=False)
    config = OSYoloConfig(**checkpoint.get("config", {}))
    if config.image_size != image_size:
        raise ValueError(f"Teacher image_size={config.image_size} does not match student image_size={image_size}")
    if config.embedding_dim != embedding_dim:
        raise ValueError(f"Teacher embedding_dim={config.embedding_dim} does not match student embedding_dim={embedding_dim}")
    teacher = OSYolo(config).to(device)
    teacher.load_state_dict(checkpoint["model"])
    teacher.eval()
    for parameter in teacher.parameters():
        parameter.requires_grad_(False)
    return teacher


def main():
    args = parse_args()
    if args.n_way < 2 or args.batch_size < 1 or args.epochs < 1:
        raise ValueError("n-way must be >=2, batch-size and epochs must be >=1")
    if args.distill_weight < 0:
        raise ValueError("distill-weight cannot be negative")

    device = torch.device(args.device)
    dataset = YoloEpisodeDataset(args.images, args.labels, args.image_size,
                                 args.episodes_per_epoch, n_way=args.n_way)
    loader = DataLoader(dataset, batch_size=args.batch_size, shuffle=False,
                        num_workers=args.workers, pin_memory=device.type == "cuda",
                        collate_fn=collate_episodes, drop_last=True)
    if len(loader) == 0:
        raise RuntimeError("Episode loader has zero batches; increase episodes-per-epoch or lower batch-size.")

    config = OSYoloConfig(image_size=args.image_size, embedding_dim=args.embedding_dim, width=args.width)
    model = OSYolo(config).to(device)
    teacher = _load_teacher(args.teacher_weights, device, args.image_size, args.embedding_dim) if args.teacher_weights else None
    optimizer = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=1e-4)
    scaler = torch.amp.GradScaler("cuda", enabled=device.type == "cuda")
    output = Path(args.out)
    output.parent.mkdir(parents=True, exist_ok=True)

    for epoch in range(args.epochs):
        model.train()
        running = {"total": 0.0, "det": 0.0, "match": 0.0, "distill": 0.0}
        bar = tqdm(loader, desc=f"epoch {epoch + 1}/{args.epochs}")
        for batch in bar:
            support = batch["support"].to(device, non_blocking=True)
            query = batch["query"].to(device, non_blocking=True)
            episode_classes = batch["episode_classes"].to(device, non_blocking=True)
            batch_size, n_way = support.shape[:2]
            support = support.reshape(batch_size * n_way, *support.shape[2:])
            query = query.reshape(batch_size * n_way, *query.shape[2:])
            nested_targets = [[rows.to(device) for rows in episode] for episode in batch["targets"]]
            flat_targets = [rows for episode in nested_targets for rows in episode]

            optimizer.zero_grad(set_to_none=True)
            with torch.autocast(device_type=device.type, dtype=torch.float16, enabled=device.type == "cuda"):
                support_outputs = model(support)
                query_outputs = model(query)
                det = detection_loss(query_outputs, flat_targets)
                match = episodic_match_loss(support_outputs, query_outputs, nested_targets, episode_classes)
                if teacher is not None:
                    with torch.no_grad():
                        teacher_outputs = teacher(query)
                    distill = distillation_loss(query_outputs, teacher_outputs)
                else:
                    distill = det.new_zeros(())
                loss = det + 0.5 * match + args.distill_weight * distill

            scaler.scale(loss).backward()
            scaler.unscale_(optimizer)
            torch.nn.utils.clip_grad_norm_(model.parameters(), max_norm=5.0)
            scaler.step(optimizer)
            scaler.update()

            running["total"] += float(loss.detach())
            running["det"] += float(det.detach())
            running["match"] += float(match.detach())
            running["distill"] += float(distill.detach())
            bar.set_postfix(loss=f"{float(loss.detach()):.3f}",
                            nway=f"{float(match.detach()):.3f}",
                            distill=f"{float(distill.detach()):.3f}")

        denominator = max(1, len(loader))
        metrics = {key: value / denominator for key, value in running.items()}
        checkpoint = {
            "model": model.state_dict(),
            "config": vars(model.config),
            "epoch": epoch + 1,
            "metrics": metrics,
            "format": "os-yolo-v2",
            "training": {"n_way": args.n_way, "teacher": bool(teacher), "distill_weight": args.distill_weight},
        }
        torch.save(checkpoint, output)
        print(f"epoch {epoch + 1}: " + ", ".join(f"{key}={value:.4f}" for key, value in metrics.items()))

    print(f"Saved checkpoint: {output.resolve()}")


if __name__ == "__main__":
    main()
