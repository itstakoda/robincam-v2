# Repository Audit: PureRawCam / ROBIN Camera

Date: 2027-01-01. Source: https://github.com/itstakoda/robincam-v2 , branch `main`,
commit `e76998a` (4 commits). The repository is **public**.
No source, resource, build or dependency file was changed. Nothing was committed or pushed.
This replaces the earlier audit of the zip upload, which is older code.

Evidence labels: **Code** = read in source. **Probe** = `docs/ModelSOG02_camera2api_probe.txt`.
**Inferred** = reasoning that still needs a device test. Nothing here was run on a phone.

## 1. Summary
A single-module Camera2 app with RAW + JPEG capture that **builds in CI**. The core design is
reasonable and should not be rewritten. The most urgent problems: a shader that fails the reference
GLSL compiler, new looks that crush shadows to black, a hardware shutter that cancels manual focus,
and a save path that can lose a DNG.

Changes since the zip: 7 new looks (16 total), rewritten LUT and bokeh shaders, half-press and
tap-metering changes, an auto-exposure FPS range, FN 2 turned into a Settings button, a rewritten
CI workflow, and `.gitignore` removed.

## 2. Project structure
- `app/src/main/java/com/pureraw/cam/` (15 Kotlin files)
  - `MainActivity`, `RawCameraController`, `CameraDiscovery`
  - `GlRenderer`, `Looks` (looks and lens presets), `LookPreview`, `DepthEstimatorHelper`
  - `GalleryActivity`, `PreferencesManager`, `WhiteBalance`, `FocusPeaking`
  - `OverlayView`, `HistogramView`, `RulerSliderView`, `ShutterButtonView`
- `app/src/main/assets/shaders/` (LUT pass, bokeh pass, vertex shader)
- `app/src/main/res/` (XML layouts, drawables)
- `.github/workflows/build-apk.yml`, `docs/` (device probe, reference images)

## 3. Architecture
- Kotlin, Android Views/XML with ViewBinding enabled. No Compose, no Jetpack ViewModel.
- Camera2 directly. Threads: `CameraBackground`, single save executor, GL render thread,
  depth thread, UI analysis executor.
- UI state, permissions, key handling and overlay loops all live in `MainActivity`.
  Camera session, requests and file writing all live in `RawCameraController`.
- Discovery is a separate object producing a per-camera model (`RawCameraInfo`).

## 4. Build configuration and status
| Item | Value |
|---|---|
| AGP / Kotlin | 8.5.2 / 1.9.24 |
| Gradle | 8.7 in CI; README says 8.8. No wrapper |
| JDK | 17 in CI |
| compile / target / min SDK | 34 / 33 / 31 |
| Version | 3.1.0 (code 5), not raised for the new changes |
| Tests / lint config | None |

**Build status: PASSES in GitHub Actions** for `e76998a`
([run 53012430938](https://github.com/itstakoda/robincam-v2/actions/runs/53012430938)):
`gradle assembleDebug --no-daemon`, all steps successful, started 2026-12-31 17:56 UTC.
This was read from the GitHub API; the job log and APK were not inspected.

Local build not possible here: no `gradlew`, Gradle or Android SDK, and Google's build
servers do not resolve. Lint and unit tests were not run.

**A green build does not check the shaders**, which compile on the phone at run time.
`glslangValidator` results:
- `quad.vert`, `pass2_bokeh.frag`: pass
- `pass1_lut.frag`: **fails**, `'sampler/image' : type requires declaration of default precision qualifier`

## 5. Permissions
`CAMERA`, `VIBRATE`, `READ_MEDIA_IMAGES`, `READ_EXTERNAL_STORAGE` (<=32),
`WRITE_EXTERNAL_STORAGE` (<=28, dead since minSdk is 31). No location or internet permission.
`VIBRATE` appears unnecessary because haptics use `performHapticFeedback`.

## 6. Existing camera features (from code)
- Rear RAW camera discovery; lens pill 16/24/70.
- Manual ISO and shutter (third stops; Sony vendor key extends the shutter range up to 30 s),
  EV in auto, manual focus, tap focus/metering, WB presets and Kelvin.
- DNG, JPEG, DNG+JPEG from one capture request, matched by sensor timestamp.
- AEB 3/5 frames, self-timer, torch, OIS switch, DNG thumbnail and lens-shading map.
- Half-press AF + AE lock, full press capture, volume-key shutter.
- Histogram, focus peaking, grid, level, gallery with share/delete, shareable debug report.
- 16 procedural looks; "aperture mode" blur.

## 7. Findings, by priority
### High
1. **The look shader may not compile.** `pass1_lut.frag` declares `sampler3D` with no precision,
   which GLSL ES 3.00 requires. A strict driver would reject it, and every JPEG would then be saved
   with no look. The "Look not applied" message is likely replaced at once by "Saved JPG". Some drivers are lenient: test on the phone.
   Adding `precision highp sampler3D;` made a temporary copy pass. The zip version has the same error.
2. **The 7 new looks apply display-space tone curves to linearised values.** Calculated for neutral
   grey, excluding grain, clarity and vignette:

   | Input (8-bit) | 32 | 64 | 96 | 128 | 192 |
   |---|---|---|---|---|---|
   | B&W Natural SL2 | 0 | 0 | 59 | 113 | 195 |
   | B&W HC Grain | 0 | 0 | 0 | 51 | 198 |
   | Classic M10 | 14 | 41 | 85 | 122 | 191 |

   Shadow detail in the two B&W looks is lost in the JPEG. The viewfinder approximation does not
   show this. It becomes visible once finding 1 is fixed or if the driver accepts the shader.
3. **Half-press switches manual focus off and leaves it off.** With a two-stage button, a full press
   normally passes through half-press, so the hardware shutter likely cannot take a manual-focus
   shot. (Code; key order inferred)
4. **A JPEG save error loses the DNG.** The JPEG is written first, then the DNG, in one `try`.
5. **Closing the camera during a save can break it.** Both `ImageReader`s are closed while the save
   thread may still hold images. (Inferred)
6. **Aperture mode has no depth estimation.** The "depth" map is a radial gradient mixed with
   brightness, and the viewfinder does not show the blur.
7. **Third-party branding in a public repository.** Leica names (more in the new looks), lens names,
   and a UI modelled on Leica LUX screenshots stored in `docs/samples/`.

### Medium
8. **Auto exposure can slow to 1 fps.** `pickAutoAeFpsRange` selects the widest range up to 30,
   which is `[1, 30]` on this phone (Probe). Expect a laggy viewfinder and slow, blurred shots in
   low light. It also applies to stills.
9. **No untouched camera JPEG.** Every JPEG goes through the renderer and is re-encoded, dropping
   most EXIF.
10. **Aperture simulation changed behaviour.** Lens focal length no longer affects blur, and f/5.6,
    8, 11 and 16 give the same result.
11. **Torch is probably unavailable**: discovery drops logical camera 0, and IDs 2-4 show no flash
    AE modes. (Inferred)
12. **Viewfinder is probably only 960x720** on the physical lenses.
13. **Tap metering is not applied to the still.**
14. **Overlays and tap points may not match a letterboxed preview.** (Device test)
15. **Disconnect is silent**, and session failure has no fallback.
16. **Files are split** between `Pictures/ROBIN Camera` and `DCIM/PureRawCam`.
17. **Level indicator assumes portrait.**
18. **CI debug signing is not stable**, so a new APK will likely not install over an older one.

### Low
- `.gitignore` is missing, so local files and build output could be committed by accident.
- New looks name `.cube` files that do not exist and call themselves "calibrated"; there are no
  sample pairs in the repository to support that. README's LUT import does not exist.
- FN 2 now opens Settings, so its assignable function is dead code and differs from repo `CLAUDE.md`.
- `androidx.window` is unused. `HistogramView` shares arrays across threads unguarded.
- The preview request keeps RAW-only ISP-off values until the camera reopens.
- Gallery delete may fail for files owned by a previous install.

## 8. Hardware assumptions
| Assumption | Where | Assessment |
|---|---|---|
| ID 3 = 16 mm, ID 4 = 70 mm | repo `CLAUDE.md`, `pillCameras` | **Probably reversed.** Probe: OIS on 2 and 3, not 4. Published specs: OIS on 24 and 70 mm, not 16 mm. |
| ID 2 = 24 mm | same | Consistent with probe, still unverified by focal length |
| Logical ID 0 = IDs 2+3 | `CameraDiscovery` comment | Matches probe |
| Labels 16/24/70 | layout, `pillCameras` | Fixed text; selection is by focal range |
| 30 s shutter from Sony private key | `sonyMaxShutter` | Must be confirmed by capture result |
| Portrait app, 1080x2520 | manifest, docs | Acceptable for target only |

The ID mapping does not currently pick the wrong lens: `pillCameras` requires the focal range to
match and falls back to focal length. The document and comment should still be corrected after testing.
The probe has no focal lengths, apertures, ISO/exposure ranges, RAW sizes or min focus distance.

## 9. Conflicts between instruction sets
| Topic | Repo `CLAUDE.md` | Instruction pack |
|---|---|---|
| Lens IDs | Fixed mapping | Discover at runtime |
| Branding | Leica look and lens names in UI contract (also says no brand logos) | No Leica names or copied layout |
| Looks | Apply to JPEG output | Keep an unmodified baseline JPEG |
| Save path | Not specified | Not specified |

Proposed rule: the instruction pack wins; keep the repo file's HAL notes (synchronous
`openCamera` errors, `commit = true`, keep CI). **Needs your approval.**
The pack was not copied into the repository, to avoid overwriting `CLAUDE.md` and `README.md`.

## 10. Dependencies and licensing
- AndroidX and Material libraries (Apache-2.0). No native libraries, models or LUT files.
- No `LICENSE` file.
- `docs/samples/*.jpg` appear to be third-party promotional/UI material; ownership unknown,
  and they are publicly downloadable.
- A keyword search found no API keys or secrets.

## 11. Technical risks
- No tests and no reproducible local build (no wrapper). CI does not check shaders.
- Two very large classes make changes to capture logic risky.
- Full-resolution JPEG grading holds several 12 MP buffers: memory and latency unmeasured.
- RAW + JPEG + preview is a guaranteed combination for RAW-capable Camera2 devices on paper, but
  still needs confirming on each lens on this phone.

## 12. Recommended minimal changes (none applied)
1. Make the repository private, or remove the Leica names and images (history keeps old copies).
2. Add `precision highp sampler3D;`, and a CI step that validates the shaders.
3. Apply the new looks' curves in the space they were designed for, then retune on real photos.
4. Keep manual focus on half-press.
5. Save the DNG first with separate error handling; delay `ImageReader` close until saves finish.
6. Raise the AE minimum frame rate.
7. Label or disable aperture mode; offer an unprocessed JPEG.
8. Add the Gradle wrapper, restore `.gitignore`, add unit tests for pure logic.

No UI framework migration or rewrite is recommended.

## 13. Needs testing on the phone
- Focal length, sensor size and OIS per camera ID; which lens is ID 3 and ID 4.
- RAW+JPEG+preview session per lens; DNG opens in two RAW editors.
- Whether a JPEG shot with a black and white look comes out monochrome; viewfinder frame rate in dim light.
- Half/full press key codes, repeats and order; behaviour on quick full press and release.
- Torch availability; real preview size; tap and peaking alignment.
- Requested vs reported exposure at 1, 10 and 30 s; Kelvin accuracy.
- Background the app immediately after capture and during a 5-shot bracket.
- 50 repeated shots: memory, heat, latency.

## 14. Limits of this audit
The changed code was reviewed as diffs against the zip version, which was read earlier.
`GlRenderer`, `Looks`, custom views and layouts were read in part or searched. The tone table is
a Python re-calculation of the code, not a phone capture.

## 15. Changes made after this audit
Sections 1-14 describe commit `e76998a`. These are on branch `fix/audit-recommendations`.

| Finding | Status |
|---|---|
| 1 shader precision | Fixed; CI now validates shaders |
| 2 crushed shadows | Curves now applied to display values. Not retuned on photos |
| 3 manual focus on half-press | Manual focus kept; half-press locks exposure only |
| 4 DNG lost on JPEG error | Fixed |
| 5 reader closed during save | Close now queued behind pending saves |
| 6 fake depth | Labelled as simulated (DEPTH FX, SIM lenses). Still no depth sensing |
| 7 branding | Names and `docs/samples/` removed. **Still in git history; repo visibility unchanged** |
| 8 1 fps auto exposure | Picks 30-30 on this phone. Trade-off: auto shutter no longer slower than 1/30 s |
| 9 no untouched JPEG | New `ORIG` look saves the camera JPEG unchanged (not the default) |
| `.gitignore`, wrapper, tests | Added: Gradle 8.7 wrapper, 6 unit tests |

Open: findings 10-18 and the Low items except `.gitignore`.

Checked here: 6 unit tests pass, three shaders validate, controller and rendering code type-check
against API 34 with AndroidX stubs, XML parses. **Not checked:** full app build
(`MainActivity` was not compiled), CI, and anything on a phone.

## 16. Robcam update
- App renamed to Robcam; new launcher icon; new photos go to `DCIM/Robcam` and `Pictures/Robcam`
  (gallery still lists the old folders).
- Frosted-glass background on the three bottom sheets, drawn from the live viewfinder.
- Exposure: AE frame-rate range back to a low floor (finding 8 reopened as a deliberate trade-off,
  replacing the 30 fps lock above); AE region now applied to stills; metering tap expires in MF too.
- Not built as a full app here and not tested on a phone. `MainActivity` and `GalleryActivity`
  were not compiled.
