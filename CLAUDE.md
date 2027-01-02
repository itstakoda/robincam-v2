# CLAUDE.md — ROBIN Camera (Sony Xperia 5 II / SOG02)

## Target & Scope
- App Name: **ROBIN Camera** (update `app_name` in `strings.xml` and launcher labels).
- Platform: Android 12+ (API 31+, target SDK 33) in Kotlin + GLSL ES 3.0.
- Device: Sony Xperia 5 II (SOG02), 1080x2520 display.
- Priority: Professional still photography ONLY (RAW + JPEG). No video recording bloat.

## Non-Negotiable Architecture Rules
1. **Dual-Pipeline Isolation:** `ImageFormat.RAW_SENSOR` frames MUST be written untouched to DNG via `DngCreator` with `CaptureResult` metadata. OpenGL ES 3.0 shaders (3D LUT Looks + Virtual Aperture bokeh) apply ONLY to the live preview and JPEG output.
2. **Concurrency:** All Camera2 session/capture work MUST run on `HandlerThread("CameraBackground")`. All OpenGL ES 3.0 rendering MUST run on an isolated EGL render thread. Never block the UI thread.
3. **SOG02 Physical Lens Mapping (ID 3 / ID 4 unverified):** the probe shows OIS on IDs 2 and 3, so 3 may be the telephoto. Verify focal lengths on the phone and never select a lens by ID alone.
   - ID 2 = 24mm Main (FULL, RAW, MANUAL_SENSOR, OIS, 4032x3024)
   - ID 3 = 16mm Ultrawide (LIMITED, RAW, MANUAL_SENSOR, 4288x3216)
   - ID 4 = 70mm Telephoto (LIMITED, RAW, MANUAL_SENSOR, 4032x3024)
4. **Hardware Shutter Bindings:**
   - `KeyEvent.KEYCODE_FOCUS` (80) down = AF trigger start + AE lock; up = reset AF/AE. In manual focus, half-press locks AE only and keeps the focus distance.
   - `KeyEvent.KEYCODE_CAMERA` (27) down = simultaneous RAW + JPEG still capture.
5. **Camera2 HAL Safety Rules:**
   - Wrap `manager.openCamera()` in `runCatching` to handle synchronous `CAMERA_DISABLED` throws on background/keyguard relaunch.
   - Persist preferences synchronously (`edit(commit = true)`) rather than `apply()` so settings survive quick app kills.
   - Never delete explanatory comments documenting Camera2/HAL quirks. Keep `.github/workflows/build-apk.yml` intact.

## UI Layout Contract (ROBIN Camera — Minimal Rangefinder Style)
- **Canvas & Proportions:** Matte black (`#0A0A0A`) background. Viewfinder occupies the middle ~60% of the screen, framed by a black top bar and a black bottom control deck. No third-party brand names, logos, lens names or copied interfaces. The blur is simulated, with no depth sensing, and must be labelled so.
- **Top Bar (Forehead):** Left `FN 1` button | Center AF-lock status dot (`#E2001A` / green) | Right `FN 2` button. Tapping `FN 1`/`FN 2` opens a "Choose Function" sheet (`File Format`, `Grid`, `Timer`, `Flash`, `Level Indicator`, `Histogram`, `Focus Peaking`) with `Done`.
- **Viewfinder Overlays:** Top-left translucent live Histogram, subtle dashed Rule-of-Thirds Grid, optional Focus Peaking (`#E2001A` edge highlights), and Level indicator.
- **Bottom Control Deck (3 Tiers):**
  1. **Parameter Row:**
     - In `P MODE` (Photo): Horizontal EV/Shutter/ISO/Focus ruler (`RulerSliderView`) with `#E2001A` center tick + right-side active Look badge (`STD` / `VIV`).
     - In `A MODE` (Aperture): Horizontal f-stop dial (`1.2  1.4  2  2.8 ... 16`) + floating translucent lens card (e.g., `Simulated 50 style f/1.2`).
     - When `Looks` is open: Horizontal scrollable Look codes (`STD`, `VIV`, `NAT`, `CLS`, ... `ORIG`; `ORIG` saves the camera JPEG unchanged) with active Look in `#E2001A`.
  2. **Lens / Selector Pill:** Dark rounded pill (`#1C1C1E`) showing `16mm` | `24mm` | `70mm` directly tappable (active lens in `#E2001A` circle) in `P MODE`, or lens codes (`28 SIM`, `35 SIM`, `50 SIM`, `135 SIM` with `#E2001A` dot) in `A MODE`.
  3. **Shutter Row:** Left Gallery thumbnail | Center solid white circular Shutter button | Right `P MODE` / `A MODE` rounded-square button.
- **Mode & Quick-Toggle Sheet (`sheet_settings.xml`):** Rounded dark sheet (`#161616`) with `PHOTO` | `DEPTH FX` tabs (`#E2001A` active underline), 2x4 toggle grid (`Format` [`RAW+JPG`], `Looks`, `Flash`, `Timer`, `Grid`, `Level`, `Focus Peaking`, `Histogram`), and footer with Battery `%` (left) and Settings gear (right).
