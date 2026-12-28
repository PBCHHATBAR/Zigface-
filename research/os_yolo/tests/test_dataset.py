from pathlib import Path

from PIL import Image

from os_yolo.data import YoloEpisodeDataset, collate_episodes


def test_dataset_returns_n_way_episode_and_flipped_boxes_are_valid(tmp_path: Path):
    image_dir, label_dir = tmp_path / "images", tmp_path / "labels"
    image_dir.mkdir()
    label_dir.mkdir()
    for class_id in range(2):
        for image_index in range(2):
            name = f"c{class_id}_{image_index}.jpg"
            Image.new("RGB", (64, 48), (40 + class_id * 100, 80, 120)).save(image_dir / name)
            (label_dir / f"c{class_id}_{image_index}.txt").write_text(
                f"{class_id} 0.30 0.40 0.25 0.30\n", encoding="utf-8"
            )
    dataset = YoloEpisodeDataset(image_dir, label_dir, image_size=64, episodes_per_epoch=4,
                                 n_way=2, color_jitter=0.0)
    item = dataset[0]
    batch = collate_episodes([item, dataset[1]])
    assert item["support"].shape == (2, 3, 64, 64)
    assert item["query"].shape == (2, 3, 64, 64)
    assert item["episode_classes"].shape == (2,)
    assert batch["support"].shape == (2, 2, 3, 64, 64)
    for episode in batch["targets"]:
        for rows in episode:
            assert rows.shape[1] == 5
            if rows.numel():
                assert bool(((rows[:, 1:] >= 0) & (rows[:, 1:] <= 1)).all())
