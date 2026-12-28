# Detector annotation guide

Use the class IDs in dataset.yaml exactly. Each image may contain one card-side box and any number of visible field boxes.

| Class ID | Name | Annotation guidance |
|---:|---|---|
| 0 | card_front | Tight box around the visible front-side card boundary |
| 1 | card_back | Tight box around the visible back-side card boundary |
| 2 | name | Visible name text line(s), not the printed label |
| 3 | date_of_birth | Visible DOB or year-of-birth value area |
| 4 | gender | Visible gender value area |
| 5 | aadhaar_number | Visible Aadhaar number text area; annotate masked value area as masked text region only |
| 6 | address | Visible address value lines |
| 7 | qr_code | QR symbol boundary; do not decode or store its payload in annotation metadata |
| 8 | portrait | Photograph region on the card front |

## Rules

- Annotate only visible pixels. Do not invent boxes for occluded or absent fields.
- Include different card generations, print conditions, resolutions, rotations and lighting conditions when legally available.
- Keep images from the same source/person in a single split. Do not let near-duplicates cross train/val/test.
- Do not place real ID images, names, addresses, dates, Aadhaar numbers or QR payloads in this public repository.
- For masked Aadhaar, never label or infer the concealed digits.
- A high detector score means the region resembles a trained class; it does not prove that the document is authentic.
