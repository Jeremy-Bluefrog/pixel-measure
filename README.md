# Pixel Measure

**Pixel Measure** is an Android measurement app built with Kotlin, Jetpack Compose, and Google ARCore. Use the device camera and AR plane detection to place measurement points in the physical world, calculate distances, and review results.

[![Platform](https://img.shields.io/badge/Platform-Android-green.svg)](https://developer.android.com)
[![Language](https://img.shields.io/badge/Language-Kotlin-7F52FF.svg)](https://kotlinlang.org)
[![UI](https://img.shields.io/badge/UI-Jetpack_Compose-4285F4.svg)](https://developer.android.com/jetpack/compose)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

## Features

- Uses AR plane detection and the camera feed for spatial measurement
- Supports placing points, selecting points, and viewing current measurements
- Provides metric and imperial unit options
- Supports light and dark themes with dynamic color
- Includes a settings screen for measurement and interface preferences
- Includes compatibility handling for camera, Vulkan, and non-AR devices

## Technology Stack

- **Language:** Kotlin
- **UI:** Jetpack Compose and Material 3
- **Camera and AR:** Camera2 and ARCore
- **Local data:** AndroidX Room
- **Build system:** Gradle Kotlin DSL
- **Minimum Android API:** 29 (Android 10)
- **Target Android API:** 37
- **Compile SDK:** 35
- **JVM:** Java 17

> AR features require a device supported by ARCore and suitable camera conditions. Camera and Vulkan features are declared optional in the Android manifest, allowing the app to be launched on some devices that do not support AR.

## Getting Started

### Requirements

- Android Studio
- JDK 17
- Android SDK API 35
- A physical Android device with Camera2 support
- An ARCore-supported device is recommended for measurements

### Build the Project

```bash
git clone https://github.com/Jeremy-Bluefrog/pixel-measure.git
cd pixel-measure
./gradlew assembleDebug
```

On Windows:

```powershell
gradlew.bat assembleDebug
```

The debug APK will be created at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

To copy the APK into the repository's `build-outputs/` directory:

```bash
./gradlew copyApkToBuildOutputs
```

## Install a Prebuilt APK

A debug APK is included in the repository:

- [`build-outputs/app-debug.apk`](build-outputs/app-debug.apk)
- [`build-outputs/README.md`](build-outputs/README.md)
- [`build-outputs/說明_如何安裝與下載.txt`](build-outputs/說明_如何安裝與下載.txt)

Before installation, allow the Android system to install apps from unknown sources. On first launch, grant camera permission and install or update ARCore if prompted.

## Usage

1. Start the app in a well-lit area with visible textures on a floor, tabletop, or other surface.
2. Move the phone so the camera can detect and track a plane.
3. Tap the screen to place the first measurement point.
4. Move to another position and place the second point.
5. Review the distance displayed on the screen.
6. Open Settings to change measurement preferences and the interface appearance.

Measurement accuracy depends on device hardware, camera calibration, lighting, plane quality, and movement. Results are intended for reference and should not replace professional measurement equipment.

## Permissions

The app declares or uses the following permissions and features:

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

## Testing and Debugging

List available Gradle tasks:

```bash
./gradlew tasks
```

Run unit tests:

```bash
./gradlew test
```

Run tests on a connected Android device:

```bash
./gradlew connectedAndroidTest
```

## Contributing

Issues and pull requests are welcome. Before submitting changes, verify that:

- Kotlin code builds successfully
- Compose UI changes work across screen sizes and dark mode
- Signing keys, passwords, and personal configuration are not committed
- New features include appropriate tests and documentation

## License

This project is licensed under the [MIT License](LICENSE).
