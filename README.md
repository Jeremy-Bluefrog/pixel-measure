# Pixel Measure

Pixel Measure is an Android app for measuring distances in your surroundings. Built with Kotlin, Jetpack Compose, and Google ARCore, it uses your device's camera and AR plane detection to place measurement points and calculate distances.

[![Platform](https://img.shields.io/badge/Platform-Android-green.svg)](https://developer.android.com)
[![Language](https://img.shields.io/badge/Language-Kotlin-7F52FF.svg)](https://kotlinlang.org)
[![UI](https://img.shields.io/badge/UI-Jetpack_Compose-4285F4.svg)](https://developer.android.com/jetpack/compose)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

## Features

- Measure distances using AR plane detection and the camera
- Place and select measurement points, and view results on screen
- Choose between metric and imperial units
- Use light or dark themes with dynamic colors
- Adjust measurement and display preferences in Settings
- Includes compatibility handling for devices without AR support

## Technology Stack

- **Language:** Kotlin
- **UI:** Jetpack Compose and Material 3
- **Camera and AR:** Camera2 and ARCore
- **Local storage:** AndroidX Room
- **Build system:** Gradle Kotlin DSL
- **Minimum Android version:** Android 10 (API 29)
- **Target Android API:** 35
- **Compile SDK:** 35
- **Java:** 17

> AR features require an ARCore-supported device and suitable camera conditions. AR and Vulkan hardware features are optional in the Android manifest, so the app may run on devices without AR support, with limited functionality.

## Getting Started

### Requirements

- Android Studio
- JDK 17
- Android SDK API 35
- A physical Android device with Camera2 support
- An ARCore-supported device for AR measurements

### Build

```bash
git clone https://github.com/Jeremy-Bluefrog/pixel-measure.git
cd pixel-measure
./gradlew assembleDebug
```

On Windows, run:

```powershell
gradlew.bat assembleDebug
```

The debug APK is created at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

To copy it to the repository's `build-outputs/` directory, run:

```bash
./gradlew copyApkToBuildOutputs
```

## Install a Prebuilt APK

A debug APK is available in the repository:

- [`build-outputs/app-debug.apk`](build-outputs/app-debug.apk)
- [`build-outputs/README.md`](build-outputs/README.md)
- [`build-outputs/說明_如何安裝與下載.txt`](build-outputs/說明_如何安裝與下載.txt)

Allow installation from unknown sources before installing the APK. On first launch, grant camera permission and install or update ARCore if prompted.

## Usage

1. Open the app in a well-lit area with a visible, textured surface.
2. Move your phone to let the camera detect and track a plane.
3. Tap the screen to place the first measurement point.
4. Move to another position and place the second point.
5. View the distance on screen.
6. Open Settings to change measurement or display preferences.

Accuracy depends on the device, camera calibration, lighting, surface detection, and movement. Measurements are for reference only and are not a substitute for professional measuring equipment.

## Permissions

The app declares or uses these permissions:

- `CAMERA` — Camera access and AR plane detection
- `FLASHLIGHT` — Flashlight control
- `INTERNET` — Network-related functionality
- `VIBRATE` — Haptic feedback

## Project Structure

```text
app/src/main/
├── java/com/example/
│   ├── MainActivity.kt       # Main screen and AR measurement entry point
│   ├── SettingsActivity.kt   # Settings screen
│   ├── data/                 # Data models and local storage
│   ├── logic/                # Measurement, sensor, and calibration logic
│   └── ui/                   # Compose screens and UI components
└── res/                      # Resources, strings, icons, and themes
```

## License

This project is licensed under the [MIT License](LICENSE).
