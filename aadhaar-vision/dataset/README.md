# Synthetic detector smoke-test data

Run:

```bash
python aadhaar-vision/dataset/generate_synthetic.py \
  --output datasets/aadhaar_synthetic \
  --train 800 --val 120 --test 120
```

This generator produces generic, fictional, prominently watermarked training mockups. It deliberately omits government emblems, official seals, scannable QR payloads, real people and valid identity numbers. It is suitable for validating the annotation format, training code path and field-region pipeline, **not** for claiming Aadhaar recognition accuracy or real-document generalization.

For real-world training and evaluation, obtain a lawful and consented dataset or create a controlled capture set with all personal data protected. Split by person/source so near-identical cards cannot leak across train/validation/test.
