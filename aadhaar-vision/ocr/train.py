#!/usr/bin/env python3
"""Train the private line-crop OCR dataset with TensorFlow CTC loss."""
from __future__ import annotations

import argparse
import csv
import json
import os
from pathlib import Path

import tensorflow as tf

from model import IMAGE_HEIGHT, IMAGE_WIDTH, build_model

GENERAL_CHARSET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz .,/()-"
NUMERIC_CHARSET = "0123456789"
MAX_LABEL_LENGTH = 32


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--csv", type=Path, required=True, help="Private CSV with image_path,text,split columns")
    parser.add_argument("--data-root", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True, help="Output .keras model path")
    parser.add_argument("--profile", choices=("numeric", "general"), default="general")
    parser.add_argument("--epochs", type=int, default=40)
    parser.add_argument("--batch-size", type=int, default=32)
    parser.add_argument("--learning-rate", type=float, default=0.001)
    parser.add_argument("--seed", type=int, default=42)
    return parser.parse_args()


def selected_charset(profile: str) -> str:
    return NUMERIC_CHARSET if profile == "numeric" else GENERAL_CHARSET


def read_rows(csv_path: Path, data_root: Path, charset: str) -> dict[str, list[tuple[str, str]]]:
    data_root = data_root.resolve(strict=True)
    splits: dict[str, list[tuple[str, str]]] = {"train": [], "val": []}
    with csv_path.open("r", encoding="utf-8", newline="") as handle:
        reader = csv.DictReader(handle)
        required = {"image_path", "text", "split"}
        if not required.issubset(reader.fieldnames or []):
            raise SystemExit("CSV header must contain image_path,text,split.")
        for row_number, row in enumerate(reader, start=2):
            split = row["split"].strip().lower()
            if split not in splits:
                continue
            text = row["text"]
            if not text or len(text) > MAX_LABEL_LENGTH:
                raise SystemExit(f"Invalid label length in CSV row {row_number}; no label text is printed.")
            if any(char not in charset for char in text):
                raise SystemExit(f"Unsupported character for selected profile in CSV row {row_number}; no label text is printed.")
            image_path = (data_root / row["image_path"]).resolve(strict=True)
            if os.path.commonpath((str(data_root), str(image_path))) != str(data_root):
                raise SystemExit(f"Image path escapes the private data root in CSV row {row_number}.")
            if not image_path.is_file():
                raise SystemExit(f"Image missing in CSV row {row_number}.")
            splits[split].append((str(image_path), text))
    if not splits["train"] or not splits["val"]:
        raise SystemExit("CSV must contain at least one train row and one val row.")
    return splits


def make_dataset(
    rows: list[tuple[str, str]],
    charset: str,
    batch_size: int,
    training: bool,
) -> tf.data.Dataset:
    paths = [row[0] for row in rows]
    texts = [row[1] for row in rows]
    table = tf.lookup.StaticHashTable(
        tf.lookup.KeyValueTensorInitializer(
            keys=tf.constant(list(charset)),
            values=tf.range(1, len(charset) + 1, dtype=tf.int32),
        ),
        default_value=-1,
    )

    def load_example(path: tf.Tensor, text: tf.Tensor):
        image_bytes = tf.io.read_file(path)
        image = tf.io.decode_image(image_bytes, channels=1, expand_animations=False)
        image = tf.image.convert_image_dtype(image, tf.float32)

        # Preserve aspect ratio and pad with white, matching export/inference preprocessing.
        shape = tf.shape(image)
        original_h = tf.cast(shape[0], tf.float32)
        original_w = tf.cast(shape[1], tf.float32)
        scale = tf.minimum(IMAGE_HEIGHT / original_h, IMAGE_WIDTH / original_w)
        resized_h = tf.maximum(1, tf.cast(tf.round(original_h * scale), tf.int32))
        resized_w = tf.maximum(1, tf.cast(tf.round(original_w * scale), tf.int32))
        image = tf.image.resize(image, [resized_h, resized_w])
        pad_top = (IMAGE_HEIGHT - resized_h) // 2
        pad_bottom = IMAGE_HEIGHT - resized_h - pad_top
        pad_left = (IMAGE_WIDTH - resized_w) // 2
        pad_right = IMAGE_WIDTH - resized_w - pad_left
        image = tf.pad(
            image,
            [[pad_top, pad_bottom], [pad_left, pad_right], [0, 0]],
            constant_values=1.0,
        )
        image.set_shape([IMAGE_HEIGHT, IMAGE_WIDTH, 1])
        image = image * 2.0 - 1.0

        characters = tf.strings.unicode_split(text, "UTF-8")
        labels = table.lookup(characters)
        tf.debugging.assert_greater_equal(labels, 1, message="Label contains unsupported characters")
        return image, labels, tf.cast(tf.size(labels), tf.int32)

    dataset = tf.data.Dataset.from_tensor_slices((paths, texts))
    if training:
        dataset = dataset.shuffle(len(rows), seed=42, reshuffle_each_iteration=True)
    dataset = dataset.map(load_example, num_parallel_calls=tf.data.AUTOTUNE)
    dataset = dataset.padded_batch(
        batch_size,
        padded_shapes=([IMAGE_HEIGHT, IMAGE_WIDTH, 1], [None], []),
        padding_values=(tf.constant(0.0, tf.float32), tf.constant(0, tf.int32), tf.constant(0, tf.int32)),
    )
    return dataset.prefetch(tf.data.AUTOTUNE)


def main() -> None:
    args = parse_args()
    tf.keras.utils.set_random_seed(args.seed)
    charset = selected_charset(args.profile)
    rows = read_rows(args.csv, args.data_root, charset)
    train_ds = make_dataset(rows["train"], charset, args.batch_size, training=True)
    val_ds = make_dataset(rows["val"], charset, args.batch_size, training=False)

    model = build_model(len(charset))
    optimizer = tf.keras.optimizers.Adam(learning_rate=args.learning_rate)

    @tf.function
    def train_step(images, labels, label_lengths):
        with tf.GradientTape() as tape:
            logits = model(images, training=True)
            logit_lengths = tf.fill([tf.shape(images)[0]], tf.shape(logits)[1])
            per_example = tf.nn.ctc_loss(
                labels=labels,
                logits=logits,
                label_length=label_lengths,
                logit_length=logit_lengths,
                logits_time_major=False,
                blank_index=0,
            )
            loss = tf.reduce_mean(per_example)
        gradients = tape.gradient(loss, model.trainable_variables)
        gradients, _ = tf.clip_by_global_norm(gradients, 5.0)
        optimizer.apply_gradients(zip(gradients, model.trainable_variables))
        return loss

    @tf.function
    def val_step(images, labels, label_lengths):
        logits = model(images, training=False)
        logit_lengths = tf.fill([tf.shape(images)[0]], tf.shape(logits)[1])
        per_example = tf.nn.ctc_loss(
            labels=labels,
            logits=logits,
            label_length=label_lengths,
            logit_length=logit_lengths,
            logits_time_major=False,
            blank_index=0,
        )
        return tf.reduce_mean(per_example)

    args.output.parent.mkdir(parents=True, exist_ok=True)
    best_val = float("inf")
    for epoch in range(1, args.epochs + 1):
        train_losses = [float(train_step(*batch).numpy()) for batch in train_ds]
        val_losses = [float(val_step(*batch).numpy()) for batch in val_ds]
        train_loss = sum(train_losses) / max(1, len(train_losses))
        val_loss = sum(val_losses) / max(1, len(val_losses))
        print(f"epoch={epoch:03d} train_ctc_loss={train_loss:.5f} val_ctc_loss={val_loss:.5f}")
        if val_loss < best_val:
            best_val = val_loss
            model.save(args.output)

    if not args.output.is_file():
        raise SystemExit("Training did not produce a model checkpoint.")
    vocab_path = args.output.with_suffix(".vocab.json")
    vocab_path.write_text(
        json.dumps(
            {"profile": args.profile, "blank_index": 0, "charset": charset},
            ensure_ascii=False,
            indent=2,
        ),
        encoding="utf-8",
    )
    print(f"Best model: {args.output}")
    print(f"Vocabulary metadata: {vocab_path}")


if __name__ == "__main__":
    main()
