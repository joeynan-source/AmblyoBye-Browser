# Diff Summary & Measured Verification — AmblyoBye Browser v1.0.9 (from v1.0.8)

Base: `v1.0.8` (`3acda8b`, preserving 4K UHD `VirtualDisplay`, 4-tap RGSS + CAS + sRGB-to-Linear shaders, `uTexMatrix`, offline Daqian Zhuyin IME, DRM `RESOURCE_PROTECTED_MEDIA_ID`, mouse-wheel scroll, and Google Search submit fix).

---

## 1. Measured Verification

| Check | Command / Source | Result |
| :--- | :--- | :--- |
| Kotlin JVM unit tests | `gradle testReleaseUnitTest --no-daemon` | **9 passed, 0 failed** (`TherapySettingsTest`: 4/4, `ZhuyinImeEngineTest`: 5/5) |
| Release APK build (NDK + Kotlin + Lint) | `gradle assembleRelease --no-daemon` | **BUILD SUCCESSFUL** (0 errors, 0 warnings) |
| Release APK artifact | `AmblyoByeBrowser-v1.0.9.apk` | `versionCode=10`, `versionName=1.0.9`, 5,562,222 bytes |
| On-device Quest VR runtime test | Not executed in this environment | **Unverified on hardware** (requires Meta Quest 2/3/3S) |

---

## 2. Changes by Module

### C++ / GLSL (`app/src/main/cpp/`)
- **`xr_math.h`**: Hardened `Normalize`, `NormalizeQuat`, `RotateByQuat`, `FromPose`, `InvertRigid`, `CreateProjectionFov`, `CreateQuadModel`, and `RayIntersectQuad` against `NaN`, `Inf`, `1e25f` dot-product overflow, unnormalized/zero-norm quaternions, degenerate FOV/near-far, zero-size or collinear quads, and unnormalized ray directions exceeding the 15m cap.
- **`dichoptic_shader.h`**: Preserved v1.0.8 RGSS/CAS/`uTexMatrix`/`uOutputSrgb` pipeline; switched to `inline constexpr const char*`, added explicit `precision highp float;` across all 5 shaders, guarded `gradDir` against zero-length vectors, clamped `uEyeBias`/`uBlobScale`/`uBlobGray`/`uBlobSoftness`/`uSharpenStrength`/`maskAlpha`, and bounded `uCursorUv` to `[0.0, 1.0]`.
- **`native_vr_engine.cpp`**:
  - Added `lifecycleMutex` around `Start()`/`Stop()`, validated `GetJavaVM`/`NewGlobalRef`/`GetMethodID`, and replaced `std::strcpy` with `CopyBounded`.
  - Removed dead `hasFbLayerSettingsExt` field and dead private `struct Vec2`.
  - Checked OpenXR return codes (`xrCreateReferenceSpace`, `xrEnumerateViewConfigurationViews`, `xrEnumerateSwapchainFormats`, `xrEnumerateSwapchainImages`, `InitActions`) and `imgIdx < swapchains[eye].images.size()`.
  - Fixed GL shader/program failure cleanup, EGL init failure reset, and full handle reset in `Cleanup()`.
  - Consolidated B/Y/thumbstick-click panel toggles to once per frame (eliminates same-frame double-toggle), added `ReleaseStuckTrigger()` on aim tracking loss, paused blob shift timer while `paused`, and clamped all 6 float inputs in `nativeUpdateTherapyParams()`.

### Android / Kotlin (`app/src/main/java/com/amblyobye/browser/`)
- **`TherapySettings.kt`**: Added `coerceFiniteIn()`, `clampInPlace()`, `sanitizeUrl()` (`http://`/`https://` only), centralized default/range constants, and `resetTherapyDefaults()`.
- **`ZhuyinImeEngine.kt`**: Enforced 16-item cap on 2-char associative prefixes (`p2`), stripped UTF-8 BOM (`\uFEFF`) when loading assets, and switched candidate iteration to Unicode code points so non-BMP surrogate pairs stay intact.
- **`MainActivity.kt`**: Added `isDestroyedFlag`, cleared all pending `mainHandler` callbacks in `onDestroy()`, filtered non-finite pointer/scroll inputs before posting, used explicit `else if (target == 1)`, sanitized saved URLs, and clamped settings before JNI push.
- **`VrBrowserPresentation.kt`**: Disabled `allowFileAccess`/`allowContentAccess`, enabled `safeBrowsingEnabled`, enforced `http://`/`https://` across navigation/callbacks/search, guarded `onShowCustomView`/`onProgressChanged`/`onHideCustomView`/`backspaceInWeb`/`clearWebInput` against null/destroyed state, deduplicated shadow-DOM traversal into `JS_FIND_ACTIVE_ELEMENT`, and hardened `destroyWebView()`.
- **`VrControlPresentation.kt`**: Replaced truncating `.toInt()` with `.roundToInt()` for SeekBar sync/labels, capped input buffers at `2048` chars, guarded `injectPointer()` against non-finite coords, and delegated clamping/reset to `TherapySettings`.
- **`AndroidManifest.xml` & `app/build.gradle.kts`**: Set `android:allowBackup="false"`, bumped to `versionCode = 10` / `versionName = "1.0.9"`, added JUnit 4 test dependency.
