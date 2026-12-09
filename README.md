# Mobile Waste Segregation: Multi-Tier ML System

CEMCLRN (ML Systems) final project, De La Salle University. Group 6.

A phone classifies a photo of household waste on-device and shows the correct bin under RA 9003 (Ecological Solid Waste Management Act of 2000). Photos the model got wrong or was unsure about are uploaded to a server, used to retrain a better model in Colab, and the new model is sent back to the phone.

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
