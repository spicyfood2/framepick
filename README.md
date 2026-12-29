# FramePick

An offline Android app in Kotlin that compares the sharpness of two photos of the same scene using discrete Laplacian variance—and explains when high-frequency noise or texture can mislead the score.

> **Status:** Building and verifying on Android CI (unit tests, lint, debug APK, and emulator instrumented suite).

---

## Quickstart & Build From Source

**Requirements:** JDK 17, Android SDK (Platform 35, Build Tools 35). Gradle 8.11.1 is pinned via the included wrapper.

```bash
# Linux / macOS
./gradlew --no-daemon testDebugUnitTest lintDebug assembleDebug

# Windows PowerShell / CMD
.\gradlew.bat --no-daemon testDebugUnitTest lintDebug assembleDebug

# Instrumented UI tests (with a booted Android emulator or connected test device)
./gradlew --no-daemon connectedDebugAndroidTest
```

- **Minimum Android version:** Android 7.0 (API 24) · **Target SDK:** Android 15 (API 35)
- **Debug APK output:** `app/build/outputs/apk/debug/app-debug.apk`

---

## How the Comparison Works

```mermaid
flowchart LR
    A["Photo Picker / Document Picker<br/>or Built-In Sample"] --> B["SelectionValidator<br/>require exactly 2 items"]
    B --> C["ImageLoader (background thread)<br/>bounded decode + EXIF rotation"]
    C --> D["Like-for-like crop<br/>center square -> 256x256 Rec.601 gray"]
    D --> E["SharpnessAnalyzer (pure Kotlin)<br/>4-neighbor Laplacian variance"]
    E --> F["Verdict, scores &amp; noise caution"]
```

### Formula & Tie Policy

1. **Like-for-like preprocessing:** Both photos are decoded at a bounded thumbnail size (`≤ 1024 px` decode bound), rotated according to their EXIF orientation tag, center-cropped to a square, and scaled to **`256 × 256`**. Comparing at identical resolution and aspect ratio prevents a higher-megapixel image from winning purely on pixel count.
2. **Grayscale conversion (ITU-R BT.601):** $Y = 0.299 R + 0.587 G + 0.114 B$.
3. **4-neighbor discrete Laplacian** over all $(W - 2)(H - 2) = 254 \times 254 = 64{,}516$ interior pixels:
   $$L(x, y) = I(x - 1, y) + I(x + 1, y) + I(x, y - 1) + I(x, y + 1) - 4\,I(x, y)$$
4. **Sharpness score:** Population variance $\operatorname{Var}(L)$ over the interior pixels. This is a deterministic classical signal-processing metric—not a trained ML model and not a confidence percentage.
5. **Tie policy:** FramePick reports a **Tie** when
   $$|S_A - S_B| \le \max\!\left(1.0,\; 0.05 \cdot \max(S_A, S_B)\right)$$
   (within 5% relative difference or ≤ 1.0 variance unit).

---

## Counterexample: When the Score Can Mislead

Because the discrete Laplacian measures high-frequency intensity changes, **sensor noise or heavy fine texture can inflate the score** even when a photo is visibly out of focus.

![Side-by-side synthetic counterexample: clean blurred calibration chart on the left vs the same blurred chart with synthetic sensor noise on the right](docs/assets/noise-counterexample.png)

*Synthetic calibration chart (`480 × 360`, zero EXIF): the crisp chart scores **8,794.9**, the Gaussian-blurred copy ($\sigma = 2.2$) scores **229.9**, and the **same blurred copy with added zero-mean sensor noise** ($\sigma = 26$) jumps to **12,510.8**—higher than both the clean blur and the sharp original. Always compare two shots taken of the same scene under comparable lighting.*

---

## Design Trade-Off

**Center-square `256 × 256` Laplacian variance vs. full-frame or learned focus scoring.**  
Evaluating a shared `256 × 256` center square keeps processing instant, deterministic, offline, and free of multi-megabyte ML model weights—at the trade-off of ignoring off-center subjects near the frame edges and remaining sensitive to high-ISO noise.

---

## Tests & Verification

- **Unit tests (`SharpnessAnalyzerTest`):** Flat image (`0.0` variance), identical images (`TIE`), sharp vs. blurred ordering, input reversal symmetry, 5% tie tolerance, `3 × 3` boundary size and `< 3 × 3` rejection, Rec. 601 RGB weights, noise counterexample, and `SelectionValidator` (cancel, 1 item, 3 items, valid pair).
- **Instrumented tests (`MainActivityInstrumentedTest`):** App launch, built-in **Try sample** comparison, **Compare again** reset, canceled picker selection, wrong item count, and unreadable/malformed URIs.
- **Manifest check:** CI asserts that the merged debug `AndroidManifest.xml` requests **zero** `INTERNET`, `READ_MEDIA_IMAGES`, `READ_EXTERNAL_STORAGE`, or `WRITE_EXTERNAL_STORAGE` permissions.

---

## Privacy & Provenance

- **Offline by design:** Zero network permission, zero analytics, zero accounts, zero background scans.
- **Least-privilege selection:** Uses the Android Photo Picker (`PickMultipleVisualMedia(2)`) with a platform document picker fallback (`OpenMultipleDocuments`)—never requests broad gallery/storage permissions and never modifies, deletes, logs, or retains user photos.
- **Synthetic assets:** Built-in sample images (`sample_sharp.png`, `sample_soft.png`) and the README counterexample (`noise-counterexample.png`) are original synthetically generated calibration charts containing no EXIF metadata or real-world private images.

---

## Next Upgrade

Allow the user to tap a shared region of interest (ROI) on both frames so off-center subjects can be compared without relying on the default center square crop.
