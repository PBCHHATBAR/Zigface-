# OCR line-crop dataset format

The CSV is private and must not be committed:

| Column | Required | Meaning |
|---|---|---|
| image_path | yes | Image path relative to --data-root |
| text | yes | Exact line transcription |
| split | yes | train or val |

Create two training runs from separate CSV views:

- `--profile numeric`: digits 0–9 only (Aadhaar number, date fields and year fields).
- `--profile general`: English upper/lowercase, digits, spaces and punctuation.

Use actual consenting samples only when a lawful basis and safeguards exist. Synthetic text-line crops may be used for pretraining, but the final validation set must represent real capture conditions. Keep identities/source people disjoint between train and validation. Do not place real Aadhaar numbers in filenames, metadata, logs or Git history.

Input preprocessing is fixed at 160x32 grayscale, aspect-preserving centered resize, white padding, then normalization to [-1, 1]. Keep this exact preprocessing in Android inference. The model produces 40 time steps and reserves output class 0 for the CTC blank.
