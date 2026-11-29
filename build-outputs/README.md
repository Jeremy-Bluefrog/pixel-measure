# Build Outputs

This directory contains a debug APK for installing and testing Pixel Measure.

## Download

Download [`app-debug.apk`](./app-debug.apk) from this directory.

## Install

1. Transfer the APK to your Android device.
2. Open it and allow installation from this source if prompted.
3. Follow the on-screen instructions.

To install using Android Debug Bridge (ADB):

```bash
adb install -r build-outputs/app-debug.apk
```

## Notes

- This is a debug build for testing, not a Play Store release.
- The APK supports `arm64-v8a`, `armeabi-v7a`, and `x86_64` devices running Android 8.0 (API 26) or later.
- AR measurement requires a compatible device with Google Play Services for AR (ARCore) installed. Some features may be unavailable on unsupported devices.
