# Mobile Waste Segregation: Multi-Tier ML System

CEMCLRN (ML Systems) final project, De La Salle University. Group 6.

A mobile waste classification system that identifies household waste from a photo and recommends the corresponding disposal bin based on RA 9003 (Ecological Solid Waste Management Act of 2000). The Android application performs classification on-device. Users can confirm or correct predictions, with corrected or uncertain images submitted to a server for future model retraining. Updated models can then be distributed to the application.

## Documentation

For more details about the system design, implementation, model evaluation, and results, see the [Project Paper](./report/CEMCLRN_Finalpaper.pdf) and  [Google Drive](https://drive.google.com/drive/folders/1UhgOLXXkBCErEZOqMAiAGAjmKwWB9zrd?usp=sharing).

## Architecture

| Tier | Runs on | Framework | Job |
|---|---|---|---|
| Tier 1 (Mobile) | Android phone | LiteRT (TFLite), Kotlin | On-device classification, RA 9003 bin, user feedback, upload corrected or uncertain photos, download new models |
| Tier 2 (Cloud/Edge) | Laptop (FastAPI server) + Google Colab (T4 GPU) | FastAPI, TensorFlow/Keras | Ingest uploads, train ResNet50 teacher, distill MobileNetV2 student, store and serve model versions |

Data flow:

```
Phone classifies -> user confirms or corrects -> POST /upload -> server
Colab pulls GET /uploads/export -> retrain teacher -> re-distill student -> export .tflite v2
Team registers v2 (POST /model) -> phone checks GET /model/latest -> downloads v2, verifies SHA-256, switches
```

## Labeling Standards (Classes and bins)

| Class | RA 9003 bin |
|---|---|
| biological | Biodegradable |
| paper | Recyclable |
| cardboard | Recyclable |
| plastic | Recyclable |
| glass | Recyclable |
| metal | Recyclable |
| trash | Residual |
| battery | Special / Hazardous |

`labels.txt` is the single source of truth for class order. The app, server and notebook all read it.

## Data Provenance

| Field | Details |
|---|---|
| Dataset name | Garbage Classification (12 Classes) ENHANCED |
| Original creator | Mostafa Abla |
| Original dataset | Garbage Classification dataset |
| Kaggle uploader | huberthamelin |
| Source URL | [[Kaggle dataset link](https://www.kaggle.com/datasets/huberthamelin/garbage-classification-labels-corrections)] |
| Retrieval date | December 06, 2026 |
| License | ODbL v1.0 (database) and DbCL v1.0 (contents) |
| Dataset modifications | Green, brown, and white glass merged into `glass`; clothes and shoes excluded |

Images are not included in this repository; `splits/` lists the files used.

## Repository layout

| Path | Contents |
|---|---|
| `waste_segregation_training.ipynb` | Colab notebook: splits, MobileNetV2 baseline, ResNet50 teacher, distillation, int8 export, evaluation |
| `labels.txt` | Class order (model output order) |
| `splits/` | Fixed train/val/test file lists (70/15/15, stratified, seed 42) |
| `models/` | `model_vN.json` metadata only (`.tflite` files are on Drive and the server) |
| `app/` | Android app (Tier 1). See `app/README.md` |
| `server/` | FastAPI server (Tier 2). See `server/README.md` |
| `report/` | Notes for the report |

## Model v1

Distilled MobileNetV2 (teacher: ResNet50), trained on 6,004 images, int8 post-training quantization.

| | fp32 | int8 (shipped) |
|---|---|---|
| Test accuracy (Kaggle split, 1,287 images) | 92.23% | 91.92% |
| Size | 8.53 MB | 2.63 MB |

Input: 224x224 RGB, raw 0 to 255 (preprocessing is inside the model). Output: 8 softmax probabilities.

## Model Evaluation

The final INT8 model was evaluated using a held-out test set of 1,287 images from the Kaggle dataset.

- **Test accuracy:** 91.92%
- **Macro-F1 score:** 0.9189
- **Macro precision:** 0.9189
- **Macro recall:** 0.9232

Per-class precision, recall, and F1-scores, along with the confusion matrix, are included in the project paper.

### Confidence Threshold

The application uses a confidence threshold of 0.60. Predictions at or above this threshold can be confirmed or corrected by the user, while predictions below it require manual category selection.
On the validation set, this threshold achieved 93.22% accepted accuracy with 96.27% coverage.

### Mobile Inference Benchmark

| **Field** | **Result** |
|---|---|
| Device | Xiaomi 24090RA29G |
| Operating System | Android 14 |
| Warm-up runs | 10 |
| Timed runs | 100 |
| Median inference time | 9.50 ms |

## Responsible AI and Data Privacy

- **Class imbalance:** Class weights are used during training to help balance the categories. Per-class scores and the confusion matrix are also checked to identify categories the model struggles with.
- **User feedback:** The application allows users to confirm or correct predictions. Predictions with confidence scores below 0.60 require manual category selection.
- **Data privacy:** The application does not require user accounts or collect GPS information. Images are converted to JPEG before uploading to remove EXIF metadata.
- **Uploaded images:** Only corrected or uncertain images are submitted to the server for future retraining.
- **Model updates:** The SHA-256 checksum of a downloaded model is verified before it replaces the current model.

## Limitations and Future Improvements

The test set was separated from the training and validation sets using a stratified 70/15/15 split. However, all sets came from the same Kaggle dataset, so separation by people, locations, dates, or devices was not guaranteed. Further testing is needed using images from different environments, lighting conditions, camera devices, angles, and backgrounds. Additional testing should also focus on visually similar materials, particularly glass, plastic, and metal. Furthermore, future improvement include collecting more local waste images, expanding underrepresented categories, evaluating performance under real-world conditions, and conducting pilot testing with users. Memory usage, throughput, and energy consumption may also be measured in future evaluations.

## AI Declaration

AI tools were used to assist with project planning and development through back-and-forth discussions, brainstorming, and suggestions. They were also used to generate and debug code for the mobile application, machine learning model, and server-side implementation. All generated code was reviewed, tested, and modified by the group as needed.

## Quick start

1. Server: follow `server/README.md` (install, start, ngrok, register the model).
2. App: follow `app/README.md` (open in Android Studio, or install the APK).
3. In the app, enter the server URL and tap Save URL.

## Team

- Dimaunahan, Chelsea Jei
- Lee, Ashley Fiona
- Ong, Eiress Bassey
- Tiu, Kyle Thomas
- Xu, Kai Wen
