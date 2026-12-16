# SRNT — Hand Motion Lab

Android prototype for consent-based, on-device hand pose and keyboard geometry analysis.

## Current prototype
- CameraX live preview.
- MediaPipe Hand Landmarker (21 landmarks per detected hand, up to two hands).
- Manual calibration of the keyboard area using two points.
- Live estimation of the Russian keyboard zone under the index fingertip.
- No OCR, text reconstruction, keypress history, video recording, or network transmission from the app.
- Camera processing starts only after the user checks the consent box and taps Start.

## Build
GitHub Actions downloads the official MediaPipe Hand Landmarker task model into the app assets directory, then runs `gradle assembleDebug`.

## Important limitations
The current keyboard map is a rough geometric overlay, not a trained typing decoder. It does not infer or save typed words. Perspective, device angle, keyboard layout, hand occlusion, and screen size require further calibration and testing on real devices.
