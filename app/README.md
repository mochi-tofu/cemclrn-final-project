# WasteSort Android app (Tier 1)

Takes a photo, classifies it on the phone with the v1 model (LiteRT), shows the RA 9003 bin, and sends corrected or uncertain photos to the Tier 2 server. It also downloads newer models from the server.

## Open and run

1. Install Android Studio.
2. Download `model_v1_int8.tflite` from the team Drive folder (`waste_segregation/models/v1`) and copy it to:
   ```
   app/app/src/main/assets/model_v1_int8.tflite
   ```
   `.tflite` files are in `.gitignore`, so every teammate has to copy it once. Without it, the app opens but says "No model found".
3. In Android Studio: **File > Open** and pick the `app` folder (the one with `settings.gradle.kts`). Wait for the Gradle sync to finish. Accept the SDK license if asked.
4. On the phone: turn on **Developer options** and **USB debugging**, then plug it in.
5. Press the green **Run** button and pick your phone.

## How to use it

1. Tap **Take photo** (or **Pick photo** for a saved picture). Photograph one item.
2. The colored box shows the bin, and below it are the top 3 materials and the inference time.
3. If the model is sure (confidence at least 60%): tap **Correct**, or pick the right material and tap **Submit material**.
4. If the model is not sure (below 60%): it says "Not sure. Please select the material." Pick it and tap **Submit material**.
5. Set the server URL once under **Server URL** and tap **Save URL**.

## What it does, and why

| Part | Behavior | Why |
|---|---|---|
| Preprocessing | Stretch the whole photo to 224x224, raw RGB 0 to 255, float32 | Same as training (`tf.image.resize`, `preprocess_input` is inside the model) |
| Output | 8 softmax probabilities in `labels.txt` order | The exported model ends with a Softmax layer |
| Photo rotation | Turned upright using EXIF before classifying | Phone cameras often save photos sideways |
| Threshold | 0.60 | On the val set: 93.2% accuracy on accepted predictions, 96.3% coverage |
| Bin | Lookup table in `Bins.kt` | Not a second model |
| Upload policy | Upload only if the user corrected the label OR confidence < 0.60 | Confident and correct photos teach the model nothing new |
| Privacy | Photo is re-encoded as a new JPEG before upload | Removes EXIF data (GPS location, phone model, time) |
| Offline | Every upload is saved on the phone first, then sent; failures are retried on the next upload, on app start, or with **Retry uploads** | Works with bad Wi-Fi |
| Model update | On start (and **Check update**): `GET /model/latest`; if newer, download, check SHA-256, switch | The phone never runs a file that does not match its hash |
| Rollback | The previous model file is kept; **Rollback** switches back | Spec requirement |

## Server contract (Tier 2 must match this)

Base URL is whatever you type in the app, for example `https://xxxx.ngrok-free.app` or `http://192.168.1.20:8000` (same Wi-Fi). The app sends the header `ngrok-skip-browser-warning: true` on every request.

**`POST /upload`** (multipart/form-data)

| Field | Example |
|---|---|
| `image` | file `3f2c...e1.jpg` (image/jpeg) |
| `predicted_label` | `plastic` |
| `confidence` | `0.4213` |
| `user_label` | `trash` |
| `model_version` | `v1` |
| `timestamp` | `2026-12-08T09:15:02.123Z` (UTC, ISO 8601) |

Any 2xx response counts as success.

**`GET /model/latest`** returns JSON:

```json
{"version": "v2", "url": "/model/v2", "sha256": "5dfefbad..."}
```

- `version`: `v` + number. The app updates only if the number is higher than its current one.
- `url`: absolute (`https://...`) or relative to the base URL.
- `sha256`: lowercase hex of the `.tflite` file.

**`GET /model/{version}`** returns the `.tflite` file bytes.

## Latency measurement (for the report)

1. Take one photo (or skip it: the benchmark then uses a gray image).
2. Tap **Benchmark**. It runs 10 warm-up + 100 timed inferences and shows the median.
3. Record the phone model, Android version, threads (4) and delegate (CPU). The text can be selected and copied.

The model load time is shown under the server URL after the app starts.

## Files

| File | What it does |
|---|---|
| `MainActivity.kt` | Screen, buttons, the whole flow |
| `WasteClassifier.kt` | Loads the model, preprocessing, inference, benchmark |
| `Bins.kt` | Label to RA 9003 bin table |
| `ImageUtils.kt` | Decode photo, fix rotation, re-encode JPEG |
| `UploadQueue.kt` | Offline queue of uploads |
| `ApiClient.kt` | HTTP calls to the server |
| `ModelStore.kt` | Which model is active, install update, rollback |
| `assets/labels.txt` | Copy of the repo's `labels.txt` (must stay the same order) |

## Versions

Android Gradle Plugin 8.13.2, Gradle 8.14.3, Kotlin 2.2.21, LiteRT 1.4.2, minSdk 26 (Android 8.0), compileSdk 35, targetSdk 34.
