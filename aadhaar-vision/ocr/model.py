"""Compact CNN-CTC OCR network for fixed-height text-line crops."""
from __future__ import annotations

from tensorflow import keras
from tensorflow.keras import layers

IMAGE_HEIGHT = 32
IMAGE_WIDTH = 160
TIME_STEPS = 40


def build_model(vocab_size: int) -> keras.Model:
    """Build a small fully-convolutional recognizer.

    Class index 0 is reserved for the CTC blank. Character indices are 1..N.
    The network emits raw logits with shape [batch, 40, vocab_size + 1].
    """
    inputs = keras.Input(
        shape=(IMAGE_HEIGHT, IMAGE_WIDTH, 1),
        dtype="float32",
        name="line_image",
    )
    x = layers.Conv2D(16, 3, strides=(2, 2), padding="same", activation="relu")(inputs)
    x = layers.SeparableConv2D(32, 3, strides=(2, 2), padding="same", activation="relu")(x)
    x = layers.SeparableConv2D(48, 3, strides=(2, 1), padding="same", activation="relu")(x)
    x = layers.SeparableConv2D(64, 3, strides=(2, 1), padding="same", activation="relu")(x)
    x = layers.SeparableConv2D(64, 3, strides=(2, 1), padding="same", activation="relu")(x)
    x = layers.Reshape((TIME_STEPS, 64), name="sequence")(x)
    x = layers.Conv1D(64, 3, padding="same", activation="relu")(x)
    logits = layers.Dense(vocab_size + 1, name="character_logits")(x)
    return keras.Model(inputs=inputs, outputs=logits, name="aadhaar_line_ocr")
