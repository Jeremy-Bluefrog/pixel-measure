# Pixel Measure

**Pixel Measure** 是一款使用 Android、Jetpack Compose 與 Google ARCore 製作的空間測量應用。透過裝置相機與 AR 平面偵測，可在實體環境中放置測量點、計算距離與查看測量結果。

[![Platform](https://img.shields.io/badge/Platform-Android-green.svg)](https://developer.android.com)
[![Language](https://img.shields.io/badge/Language-Kotlin-7F52FF.svg)](https://kotlinlang.org)
[![UI](https://img.shields.io/badge/UI-Jetpack_Compose-4285F4.svg)](https://developer.android.com/jetpack/compose)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

## 功能特色

- 使用 AR 平面偵測與相機畫面進行空間測量
- 支援測量點放置、點位選取與目前測量結果顯示
- 提供公制與英制單位切換
- 支援明暗主題與動態配色
- 提供設定頁面調整測量與介面偏好
- 預留相機、Vulkan 與非 AR 裝置相容性處理

## 技術棧

- **語言：** Kotlin
- **介面：** Jetpack Compose、Material 3
- **相機與 AR：** Camera2、ARCore
- **資料儲存：** AndroidX Room
- **建置工具：** Gradle Kotlin DSL
- **最低 Android API：** 29（Android 10）
- **目標 Android API：** 37
- **編譯 SDK：** 35
- **JVM：** Java 17

> AR 功能需要支援 ARCore 的裝置與合適的相機環境；應用清單已將 AR 與 Vulkan 功能設為非必要，因此未支援 AR 的裝置仍可嘗試進入應用。

## 快速開始

### 環境需求

- Android Studio
- JDK 17
- Android SDK API 35
- 支援 Camera2 的實體 Android 裝置
- 建議使用支援 ARCore 的裝置進行測量

### 建置專案

```bash
git clone https://github.com/Jeremy-Bluefrog/pixel-measure.git
cd pixel-measure
./gradlew assembleDebug
```

Windows 可使用：

```powershell
gradlew.bat assembleDebug
```

產出的 APK 位於：

```text
app/build/outputs/apk/debug/app-debug.apk
```

若要複製到倉庫的 `build-outputs/` 目錄：

```bash
./gradlew copyApkToBuildOutputs
```

## 安裝預建 APK

倉庫內已包含 Android 除錯 APK：

- [`build-outputs/app-debug.apk`](build-outputs/app-debug.apk)
- [`build-outputs/README.md`](build-outputs/README.md)
- [`build-outputs/說明_如何安裝與下載.txt`](build-outputs/說明_如何安裝與下載.txt)

安裝前請允許來源為此 APK 的「未知應用程式」安裝權限。首次啟動時，請依畫面提示授予相機權限並安裝或更新 ARCore（如有提示）。

## 使用方式

1. 在光線充足且具有明顯紋理的桌面、地板或牆面前啟動應用。
2. 移動手機讓相機偵測並建立平面。
3. 點擊畫面放置第一個測量點。
4. 移動至下一個位置並放置第二個點。
5. 查看畫面顯示的距離結果，並透過介面功能清除或管理測量點。
6. 透過設定頁面切換測量偏好與介面外觀。

測量精度可能受到裝置硬體、相機校準、光線、平面偵測品質及移動速度影響。本應用的測量結果僅供參考，不應取代專業測量工具。

## 權限

應用使用或宣告以下權限與功能：

- `CAMERA`：相機與 AR 平面偵測
- `FLASHLIGHT`：閃光燈控制
- `INTERNET`：網路功能與相關元件需求
- `VIBRATE`：觸覺回饋

## 專案結構

```text
app/src/main/
├── java/com/example/
│   ├── MainActivity.kt       # 應用主畫面與 AR 測量入口
│   ├── SettingsActivity.kt   # 設定介面
│   ├── data/                 # 資料模型與本機儲存
│   ├── logic/                # 測量、感測器與校正邏輯
│   └── ui/                   # Compose 畫面與介面元件
└── res/                      # 資源、字串、圖示與主題設定
```

## 建置與除錯

列出可用 Gradle 工作：

```bash
./gradlew tasks
```

執行測試：

```bash
./gradlew test
```

執行 Android 裝置測試：

```bash
./gradlew connectedAndroidTest
```

建置設定包含釋出及除錯簽章設定。釋出建置會從環境變數讀取金鑰儲存路徑與憑證密碼；請勿將金鑰、密碼或 `.env` 提交到版本庫。

## 貢獻

歡迎提交 Issue 或 Pull Request。修改前請確保：

- Kotlin 程式碼可通過專案建置
- Compose UI 變更沒有破壞不同螢幕尺寸與深色主題
- 不提交簽章金鑰、密碼或個人設定
- 新功能附帶必要的測試與說明

## 授權

本專案採用 [MIT License](LICENSE)。
