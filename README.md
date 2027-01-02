# Robcam for Sony Xperia 5 II

A minimal manual camera app. Black screen, a row of exposure dials and a two-stage shutter button.

## Controls

- **Shutter and ISO:** third-stop dials. Setting either one switches to manual (M). Tap M or AUTO to go back to program (P).
- **EV:** exposure compensation in P mode.
- **Aperture:** shown, not adjustable. The Xperia 5 II lenses have fixed apertures.
- **Focus:** autofocus, tap to focus, or manual distance.
- **White balance:** presets.
- **Lens:** every rear camera that reports RAW support.
- **Also:** exposure bracketing, self-timer, grid, level, histogram, torch.

In manual mode, shutter times longer than 1/15 s are shortened in the viewfinder only, so it stays responsive.

## Hardware shutter button

- Half-press: focus and lock exposure. White frame is focusing, green is locked, red means focus was not found.
- Full press: take the photo. If focus is still hunting, the app waits for it (up to 1.5 s).
- Release: unlock.

## Formats

Files go to `DCIM/Robcam/ (DNG) and Pictures/Robcam/ (JPEG)`.

- **RAW+JPEG** (default): a DNG and a JPEG with the same name. The JPEG gets the phone's normal processing.
- **RAW:** DNG only, with noise reduction, sharpening and other ISP processing switched off where the camera allows it.
- **JPEG:** JPEG only.

## Looks

JPEG only; the DNG is never altered. Standard, Soft Film, Rich, Mono and Mono Hard, or import your own 3D `.cube` LUT.

## Long exposure

Shutter times up to 30 s are offered where Sony's camera data lists them. The app tells you if the camera used a shorter time.

## Debug report

Settings, Camera information, Share report.

## Build

Push to `main` or run the "Build Robcam APK" workflow, then download the APK from the run's artifacts.
Locally: `gradle assembleDebug` with JDK 17 or newer, Gradle 8.7 and Android SDK 34.
