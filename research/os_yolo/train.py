import argparse
from pathlib import Path

import torch
from torch.utils.data import DataLoader
from tqdm import tqdm

from os_yolo.data import YoloEpisodeDataset, collate_episodes
from os_yolo.loss import detection_loss, episodic_match_loss
from os_yolo.model import OSYolo, OSYoloConfig


def main():
    parser = argparse.ArgumentParser(description="Meta-train OS-YOLO using support/query episodes")
    parser.add_argument("--images", required=True)
    parser.add_argument("--labels", required=True)
    parser.add_argument("--out", default="runs/os_yolo.pt")
    parser.add_argument("--epochs", type=int, default=80)
    parser.add_argument("--episodes-per-epoch", type=int, default=2000)
    parser.add_argument("--batch-size", type=int, default=8)
    parser.add_argument("--image-size", type=int, default=320)
    parser.add_argument("--lr", type=float, default=3e-4)
    parser.add_argument("--workers", type=int, default=2)
    parser.add_argument("--device", default="cuda" if torch.cuda.is_available() else "cpu")
    args = parser.parse_args()

    device = torch.device(args.device)
    dataset = YoloEpisodeDataset(args.images, args.labels, args.image_size, args.episodes_per_epoch)
    loader = DataLoader(dataset, batch_size=args.batch_size, shuffle=False, num_workers=args.workers,
                        pin_memory=device.type == "cuda", collate_fn=collate_episodes, drop_last=True)
    if len(loader) == 0:
        raise RuntimeError("Episode loader has zero batches; increase episodes-per-epoch or lower batch-size.")
    model = OSYolo(OSYoloConfig(image_size=args.image_size)).to(device)
    optimizer = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=1e-4)
    scaler = torch.amp.GradScaler("cuda", enabled=device.type == "cuda")
    output = Path(args.out)
    output.parent.mkdir(parents=True, exist_ok=True)

    for epoch in range(args.epochs):
        model.train()
        running = 0.0
        for batch in tqdm(loader, desc=f"epoch {epoch + 1}/{args.epochs}"):
            support = batch["support"].to(device, non_blocking=True)
            query = batch["query"].to(device, non_blocking=True)
            targets = [x.to(device) for x in batch["targets"]]
            episode_classes = batch["episode_class"].to(device)
            optimizer.zero_grad(set_to_none=True)
            with torch.autocast(device_type=device.type, dtype=torch.float16, enabled=device.type == "cuda"):
                support_out, query_out = model(support), model(query)
                det = detection_loss(query_out, targets)
                match = episodic_match_loss(support_out, query_out, targets, episode_classes)
                loss = det + 0.5 * match
            scaler.scale(loss).backward()
            scaler.unscale_(optimizer)
            torch.nn.utils.clip_grad_norm_(model.parameters(), 5.0)
            scaler.step(optimizer)
            scaler.update()
            running += float(loss.detach())
        torch.save({"model": model.state_dict(), "config": vars(model.config),
                    "epoch": epoch + 1, "loss": running / len(loader), "format": "os-yolo-v1"}, output)
        print(f"epoch {epoch + 1}: mean loss={running / len(loader):.4f}")
    print(f"Saved checkpoint: {output.resolve()}")


if __name__ == "__main__":
    main()
