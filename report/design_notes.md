# Design Notes for the Report

Running list of design decisions and the reasons behind them. Each entry is a note to expand into the report, not final text.

- TODO: needs a measured number before it goes in.

## Platform: Android only

- Tier 1 targets Android with LiteRT (Kotlin).
- Reason: iOS would require a Mac with Xcode, a second app in Swift, and re-signing on a free Apple account every 7 days. A cross-platform framework (Flutter) would replace the official LiteRT Android sample the app is based on. Neither fits the deadline.
- The course requires one resource-constrained device, not multiple platforms.
- Limitation / future work: iOS support, possibly through Flutter (`tflite_flutter`) or a browser app (TF.js / LiteRT.js).

## Dataset: Garbage Classification (12 Classes) ENHANCED

- Source: Kaggle, huberthamelin ("garbage-classification-labels-corrections", folder `garbage_classification_enhanced`), based on Mostafa Abla's Garbage Classification (12 classes).
- Per its listing: duplicates removed, labels corrected, new images added (about 15,870 images vs about 15,150 in the original).
- License: ODbL v1.0 (database) + DbCL v1.0 (contents). Requires attribution. The dataset is not redistributed (only file lists are in the repo), so share-alike does not apply.
- Images used after filtering: 8,578 (from `splits/`).

| Class | Images | Source folders |
|---|---|---|
| biological | 1,035 | biological |
| paper | 1,108 | paper |
| cardboard | 936 | cardboard |
| plastic | 901 | plastic |
| glass | 2,056 | white-glass 796, green-glass 641, brown-glass 619 |
| metal | 837 | metal |
| trash | 726 | trash |
| battery | 979 | battery |

- glass is the largest class (about 2.8x trash) because three folders were merged. trash is the smallest.
- TODO: independently verify the "no duplicates" claim with an image-hash check, and report the number of near-duplicate pairs found. Duplicates across splits would inflate test accuracy.

## Class definitions

- Green-glass, brown-glass, and white-glass merged into `glass`. Clothes and shoes dropped (not typical household segregation items).
- 8 classes, including battery (maps to the Special / Hazardous bin).
- `labels.txt` order is the model's output order: biological, paper, cardboard, plastic, glass, metal, trash, battery. The app and server must use this exact file.
- `trash` is a catch-all class for items that are none of the specific materials (wrappers, sachets, tissues, soiled or mixed packaging). It maps to the Residual bin under RA 9003.
- Sachets are labeled `trash`, not `plastic`, because multilayer packaging is not practically recyclable.
- Limitation: the model predicts the material, but the correct bin depends on recyclability. Expect confusion between sachets and `plastic`. `trash` is also visually diverse and the smallest class, so it is likely one of the harder classes.

## Splits

- Stratified 70/15/15: 6,004 train, 1,287 val, 1,287 test. Checked: no file appears in more than one split.
- The split files are fixed in `splits/` and reused for every retrain, so the test set never changes and v1 vs v2 is a fair comparison.
- Random seed 42 for the split, `tf.keras.utils.set_random_seed(42)` for training.

## Input size: 224x224 RGB

- All images (Kaggle, phone camera, uploads) are resized to 224x224 before entering the model.
- Reason 1: MobileNetV2 and ResNet50 were pretrained on ImageNet at 224x224. Using the same size lets the pretrained features transfer best.
- Reason 2: batching requires every image in a batch to have the same shape. Source images vary in size, and phone camera frames are much larger (for example 3000x4000).
- Reason 3: 224 is a tradeoff between detail and cost. Larger inputs keep finer texture (for example paper vs cardboard) but increase training time and on-device latency. Smaller inputs are faster but may lose those details.
- The same resize is applied in training, in the Android app (inference), and in retraining (uploads), so the model always sees the same input format.
- Resize method: the whole image is resized directly to 224x224 (`tf.image.resize`), with no crop. Non-square photos are stretched. The app must also stretch the full frame, not center-crop, to match training.
- Input to the `.tflite` model: float32, raw RGB 0 to 255. Each model's `preprocess_input` is inside the model (MobileNetV2 scales to -1 to 1; ResNet50 uses caffe-style BGR mean subtraction), so teacher and student take the same raw input and the app does no normalization.
- Output: softmax probabilities for 8 classes in `labels.txt` order (a Softmax layer is added before export; training uses logits).

## Training environment and data handling

- v1 was trained in Google Colab on a Tesla T4 GPU. The dataset is downloaded with `kagglehub`; Colab serves it from its Kaggle cache, which is why paths in `splits/` start with `/kaggle/input/`.
- Augmentation (training only): horizontal flip, rotation about +/- 15 degrees, zoom 0.1, brightness 0.15, contrast 0.15.
- Class imbalance: `class_weight="balanced"` (glass, the largest class, gets weight 0.52; trash, the smallest, gets 1.48).
- Time per epoch on the T4 (6,004 training images, batch 32, no dataset cache): about 70 to 85 s for both MobileNetV2 and ResNet50, with the first epoch of each stage slower (100 to 145 s) because of startup and image decoding. Each model was trained for 8 + 5 = 13 epochs, so about 16 to 18 minutes per model.
- Possible speedup: caching decoded 224x224 images after resizing (before augmentation) would make later epochs read from memory.

## Model v1 (from `models/model_v1.json`)

- Three models were trained, each in two stages: (1) ImageNet base frozen, head trained with Adam 1e-3 for 8 epochs; (2) top 30 base layers unfrozen, Adam 1e-5 for 5 epochs.

| Model | Role | Val accuracy |
|---|---|---|
| ResNet50 | Teacher | 95.18% |
| MobileNetV2 baseline | Fallback student, no distillation | 91.06% |
| MobileNetV2 distilled | Shipped student | 91.53% |

- Distillation: loss = alpha x CE(true label, student) + (1 - alpha) x KL(teacher soft, student soft) x T^2, with T = 3 and alpha = 0.5. The teacher is frozen during distillation.
- Rule: keep the distilled student only if its val accuracy is at least the baseline's. It was higher by 0.47 points (about 6 of 1,287 val images), so the gain is small and may not be significant.

| Variant | Val accuracy | Test accuracy | Size |
|---|---|---|---|
| fp32 | 91.53% | 92.23% | 8.53 MB |
| int8 (shipped) | 91.30% | 91.92% | 2.63 MB |

- Quantization: post-training int8, 200 training images for calibration, float32 input and output kept.
- Rule: ship int8 unless it loses more than 2 val accuracy points vs fp32. int8 lost 0.23 points on val (0.31 on test) and is about 3.2x smaller, so int8 is shipped.
- Both `.tflite` files were evaluated in Python with the TFLite interpreter on the actual files, not only the Keras model.

### v1 int8 on the Kaggle test split (1,287 images)

- Accuracy 91.92%, macro precision 91.89%, macro recall 92.32%, macro F1 91.89%.
- Strongest: biological (F1 0.971), cardboard (0.947), trash (0.950), battery (0.949).
- Weakest: metal (F1 0.838, precision 0.748) and plastic (F1 0.849, recall 0.793).
- Main confusions (confusion matrix): glass predicted as metal 22 times, plastic as glass 11 times, plastic as metal 11 times. Shiny or transparent containers are the hardest case.
- Bin impact: glass, plastic, and metal are all in the Recyclable bin, so most of these errors still give the correct bin.
- TODO: home test set results (folder `waste_segregation/home_test` on Drive is not created yet).

## Confidence threshold (v1 int8, val set)

| Threshold | Coverage | Accuracy on accepted |
|---|---|---|
| 0.50 | 98.99% | 91.60% |
| 0.60 | 96.27% | 93.22% |
| 0.70 | 94.09% | 94.30% |
| 0.80 | 91.38% | 95.41% |
| 0.90 | 86.79% | 96.87% |

- Target: accepted predictions at least 90% accurate. 0.60 meets it with 96% coverage, so about 4% of images would ask the user to pick the material.
- TODO: repeat on home photos, which are likely harder than Kaggle images.

## Retraining loop: imbalance between Kaggle and uploaded images

- The uploaded phone photos are a very small fraction of the 6,004 Kaggle training images, so fine-tuning on old plus new data may barely change the model.
- Planned mitigation: oversample uploaded images, or fine-tune on the uploads plus a smaller Kaggle subset per class.
- TODO: record which option was used and its effect on the home test set (v1 vs v2).
