# SRNT Android — Handwriting Lab

Android prototype with two camera modes:
- HIDDEN: experimental dark-point tracking and trajectory overlay.
- VISIBLE: OCR of text visible on paper using Google ML Kit.

## Build
GitHub Actions builds a debug APK on every push to main and on manual dispatch.
Download the APK from the workflow run's Artifacts section.

Local build: Android Studio, JDK 17, Android SDK 35, Gradle 8.9:
`gradle assembleDebug`

## Current limitations
HIDDEN currently follows the darkest sampled point in the center of the camera image. It is a prototype, not a robust pen-tip detector; fingers, shadows and dark objects can confuse it.
VISIBLE uses ML Kit Latin OCR; handwriting accuracy depends on focus, lighting, angle and handwriting style.
