# Detector annotation guide

Use the class IDs in dataset.yaml exactly. Each source image can contain one side-specific card box and any number of visible semantic field boxes.

| Class ID | Name | Annotation guidance |
|---:|---|---|
| 0 | card_front | Tight box around the visible front-side card boundary |
| 1 | card_back | Tight box around the visible back-side card boundary |
| 2 | name | Visible name value line(s), not the printed field label |
| 3 | date_of_birth | Visible DOB or year-of-birth value area |
| 4 | gender | Visible gender value area |
| 5 | aadhaar_number | Visible Aadhaar number text area; never infer masked digits |
| 6 | address | Visible address value lines |
| 7 | qr_code | QR symbol boundary only; do not decode or store its payload in annotation metadata |
| 8 | portrait | Photograph region on the card front |

## Rules

- Annotate only visible pixels. Do not invent boxes for occluded, hidden or absent fields.
- Cover different permitted card design generations, print conditions, resolutions, rotations, focus and lighting when legally available.
- Keep images from the same person, card or source capture in a single split. Do not allow near-duplicates to leak between train, validation and test.
- Do not store real ID images, names, addresses, DOBs, Aadhaar numbers or QR payloads in this public repository.
- Treat a detector score as a region hypothesis, not a document-authenticity score.
