# FramePick

[![Android CI](https://github.com/spicyfood2/framepick/actions/workflows/ci.yml/badge.svg)](https://github.com/spicyfood2/framepick/actions/workflows/ci.yml)

An offline Android app in Kotlin that compares the sharpness of two photos of the same scene using discrete Laplacian variance—and explains when high-frequency noise or texture can mislead the score.

<p align="center">
  <img src="docs/assets/framepick-emulator-demo.png" width="320" alt="FramePick running offline on a Pixel 6 Android 13 emulator showing Photo A sharper at score 5529.1 versus Photo B at score 113.3 with noise caution">
</p>

*Real screenshot captured during the automated offline instrumented test (`connectedDebugAndroidTest`) on a Pixel 6 (API 33) Android emulator with Wi-Fi and mobile data disabled, using the built-in synthetic calibration pair (`sample_sharp.png` vs `sample_soft.png`).*

---

## Quickstart & Build From Source

**Requirements:** JDK 17 and Android SDK (Platform 35, Build Tools 35). Gradle 8.11.1 is pinned via the checked-in Gradle wrapper.

```bash
# Linux / macOS
./gradlew --no-daemon testDebugUnitTest lintDebug assembleDebug

# Windows PowerShell / CMD
.\gradlew.bat --no-daemon testDebugUnitTest lintDebug assembleDebug

# Instrumented UI tests (with an Android emulator or test device connected)
./gradlew --no-daemon connectedDebugAndroidTest
```

- **Minimum Android version:** Android 7.0 (API 24) · **Target SDK:** Android 15 (API 35)
- **Debug APK output:** `app/build/outputs/apk/debug/app-debug.apk`
- **CI Debug APK artifact:** Built and uploaded on every run of the [Android CI workflow](https://github.com/spicyfood2/framepick/actions/workflows/ci.yml) (`framepick-debug-apk`, includes `app-debug.apk` and `app-debug.apk.sha256`; GitHub Actions artifacts require GitHub sign-in to download and expire after 30 days—build locally from source anytime using the commands above).

---

## How the Comparison Works

```mermaid
flowchart LR
    A["Photo Picker / Document Picker<br/>or Built-In Sample"] --> B["SelectionValidator<br/>require exactly 2 items"]
    B --> C["ImageLoader (background thread)<br/>bounded decode <= 1024px + EXIF rotation"]
    C --> D["Like-for-like crop<br/>center square -> 256x256 Rec.601 gray"]
    D --> E["SharpnessAnalyzer (pure Kotlin)<br/>4-neighbor Laplacian + Welford variance"]
    E --> F["Verdict, scores &amp; noise caution"]
```

### Formula & Tie Policy

1. **Like-for-like preprocessing:** Both photos are decoded with `inSampleSize` bounding the longest side to `≤ 1024 px`, rotated according to their EXIF orientation tag, center-cropped to a square, and scaled to **`256 × 256`**. Comparing at identical resolution and aspect ratio prevents a higher-megapixel shot from winning purely on pixel count.
2. **Grayscale conversion (ITU-R BT.601):** $Y = 0.299 R + 0.587 G + 0.114 B$ applied directly to sRGB channels (alpha ignored, intended for opaque photos).
3. **4-neighbor discrete Laplacian** over all $(W - 2)(H - 2) = 254 \times 254 = 64{,}516$ interior pixels:
   $$L(x, y) = I(x - 1, y) + I(x + 1, y) + I(x, y - 1) + I(x, y + 1) - 4\,I(x, y)$$
4. **Sharpness score:** Population variance $\operatorname{Var}(L)$ computed with **Welford's online algorithm** for numerical stability against catastrophic cancellation. This is a deterministic signal-processing metric—not a trained ML model and not a confidence percentage.
5. **Tie policy:** FramePick reports a **Tie** when
   $$|S_A - S_B| \le \max\!\left(1.0,\; 0.05 \cdot \max(S_A, S_B)\right)$$
   (within 5% relative difference or ≤ 1.0 variance unit).

---

## Counterexample: When the Score Can Mislead

Because the discrete Laplacian measures high-frequency intensity changes, **sensor noise or dense fine texture can inflate the score** even when a photo is visibly out of focus.

![Side-by-side synthetic counterexample: clean blurred calibration chart on the left vs the same blurred chart with synthetic sensor noise on the right](docs/assets/noise-counterexample.png)

*Synthetic calibration chart (`480 × 360`, zero EXIF): on Android's bilinear `256 × 256` center crop (`sample_sharp.png` vs `sample_soft.png`), the crisp chart scores **5,529.1** and the Gaussian-blurred copy ($\sigma = 2.2$) scores **113.3** (~49× separation). On the nearest-neighbor Python reference of the same chart, the crisp chart scores **8,794.9**, the clean blurred copy scores **229.9**, and the **same blurred copy with added zero-mean sensor noise** ($\sigma = 26$) jumps to **12,510.8**—higher than both the clean blur and the sharp original. Compare two shots taken of the same scene under similar lighting.*

---

## Design Trade-Off

**Center-square `256 × 256` Laplacian variance vs. full-frame or learned focus scoring.**  
Evaluating a shared `256 × 256` center square keeps processing instant, deterministic, offline, and free of multi-megabyte ML model weights—at the trade-off of ignoring off-center subjects near the frame edges and remaining sensitive to high-ISO noise.

---

## Tests & Verification

- **JVM unit tests (`SharpnessAnalyzerTest` — 12 tests):** Flat image (`0.0` variance), exact analytical `4 × 4` ground-truth variance (`425.0`), quadratic ramp (`I(x,y) = 0.01(x² + y²)`) zero-variance Welford cancellation test, identical images (`TIE`), sharp vs. blurred ordering and reversal symmetry, 5% relative tie tolerance vs. >5% winner, `1.0` absolute tie floor on near-flat images, `3 × 3` boundary size and `< 3 × 3` / mismatched-dimension rejection, Rec. 601 RGB weights, noise counterexample (noisy blur beating crisp sharp), `ImageLoader.computeInSampleSize` bounds, and `SelectionValidator` (cancel, 1 item, 3 items, valid pair).
- **Android emulator instrumented tests (`MainActivityInstrumentedTest` — 3 tests, offline Pixel 6 API 33):** App launch, built-in **Try sample** comparison and screenshot capture, **Compare again** reset, canceled picker selection, wrong item count, unreadable/malformed URIs, and `ImageLoader.prepareBitmap` regression coverage for non-square `400 × 256` and square `256 × 256` bitmaps.
- **Manifest check:** CI asserts that the merged debug `AndroidManifest.xml` requests **zero** `INTERNET`, `READ_MEDIA_IMAGES`, `READ_MEDIA_VISUAL_USER_SELECTED`, `READ_EXTERNAL_STORAGE`, or `WRITE_EXTERNAL_STORAGE` permissions.
- **Verification note:** Build, lint, unit tests, APK install, and offline instrumented UI tests are verified on GitHub-hosted Linux + headless Android API 33 emulator; physical-device camera/photo-picker testing has not yet been run.

---

## Privacy & Provenance

- **Offline by design:** Zero network permission, zero analytics, zero accounts, zero background scans, `android:allowBackup="false"`.
- **Least-privilege selection:** Uses the Android Photo Picker (`PickMultipleVisualMedia(2)`) with a local-only platform document picker fallback (`OpenMultipleDocuments` + `EXTRA_LOCAL_ONLY`)—never requests broad gallery/storage permissions, reads only EXIF orientation, and never modifies, deletes, logs, or retains user photos.
- **Synthetic assets:** Built-in sample images (`sample_sharp.png`, `sample_soft.png`) and the README counterexample (`noise-counterexample.png`) are original synthetically generated calibration charts containing no EXIF metadata or private images.

---

## Next Upgrade

Allow the user to tap a shared region of interest (ROI) on both frames so off-center subjects can be compared without relying on the default center square crop.
