# PulseBattery

[![Latest Release](https://img.shields.io/github/v/release/Md-Musfikuzzaman/PulseBattery?label=Latest%20Release)](https://github.com/Md-Musfikuzzaman/PulseBattery/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/Md-Musfikuzzaman/PulseBattery/total?label=Downloads)](https://github.com/Md-Musfikuzzaman/PulseBattery/releases)

**All-in-One Android Battery Health, Cycle Count, Charger Safety Inspector, Smart Battery Optimizer & Floating FPS Analyzer**  
*Developed by Nahin-Zaman (Md. Musfikuzzaman) • Built via AI-Assisted Development (Vibe Coding)*

---

## Download APK (GitHub Releases)

APK builds are published under **[GitHub Releases](https://github.com/Md-Musfikuzzaman/PulseBattery/releases)** so version history and download counts stay clear and organized.

- **Latest Release Page:** [PulseBattery Releases (Latest)](https://github.com/Md-Musfikuzzaman/PulseBattery/releases/latest)
- **Direct APK Download (`v5.3.0`):** [PulseBattery-v5.3.0-NahinZaman.apk](https://github.com/Md-Musfikuzzaman/PulseBattery/releases/download/v5.3.0/PulseBattery-v5.3.0-NahinZaman.apk)
- **Package:** `com.nahinzaman.pulsebattery` • **Version:** `5.3.0` (`versionCode 19`) • **Android:** `8.0+` (`minSdk 26`, `targetSdk 35`)

---

## Key Features

### 1. Multi-Tier Battery Health (%), Cycle Count & Provenance
- Reads battery health (`%`), cycle count, manufacture date, and activation date across standard and OEM-restricted Android devices (tested on **Samsung Galaxy S25 Ultra**, **Samsung Galaxy S23 FE**, **OnePlus 13**, **Motorola Edge 50 Pro**, and **Realme Narzo 50**).
- Combines Android battery APIs, `sysfs` / fuel-gauge nodes, SysDump parsing, and an optional *"Want 100% accurate results?"* elevation drawer supporting **Shizuku IPC (AIDL)**, **Root access**, and **HiddenApiBypass** for locked OEM BMS registers.

### 2. Live Charging Wattage & OEM-Aware Charger Verification
- Displays real-time charging speed in watts (`W`), voltage, current, temperature, and device name.
- Identifies OEM-specific fast-charging protocols (**USB PD 3.0**, **PPS**, **VOOC / SUPERVOOC**, **Quick Charge**, **AFC**) and provides stabilized brand-aware verdicts distinguishing:
  - Official OEM chargers
  - Original-quality protocol-matched third-party chargers
  - Unverified or unsafe adapters

### 3. Ultra-Low-Overhead Screen Time & Drain Monitor
- Opt-in foreground notification service showing active screen-on drain per hour, screen-off idle drain, live charging wattage, estimated time to full charge, and OEM charge tier (e.g., *Super Fast 2.0*, *Fast*, *VOOC*).
- Event-driven design with minimal background battery footprint.

### 4. Zero-Respawn Smart Battery Optimizer
- Protects essential apps by default (**Phone, WhatsApp, Messenger, Messages, Alarms, Contacts**) with a customizable app exemption picker.
- Uses non-destructive Android power controls—kernel cached-apps freezer, standby buckets, idle Wi-Fi/BLE scan guards, and an optional safe CPU power-saver toggle—without killing processes into cold-boot respawn loops.

### 5. Collapsible Single-Row Floating FPS & Performance Analyzer
- Movable on-screen floating HUD staying strictly on **one minimal horizontal row** so it does not obstruct gameplay or apps.
- Starts compact by default with a **`▸` / `◂`** arrow to expand inline for larger controls (**Start, Pause, Stop, Save, Discard**).
- Tracks live **FPS**, **CPU**, **GPU**, **RAM**, **temperature**, and **battery**, automatically stops recording on app exit, and generates post-session graphs (average, max, min, 1% low, fluctuation, smoothness, and thermals).

### 6. 120 FPS Liquid Compose UI & Dynamic Theming
- Built in **Jetpack Compose (Material 3)** with categorized bottom navigation, liquid glass transitions, Light & Dark modes, **10 minimal/classic color palettes**, and system/wallpaper color adaptation.

---

## Tech Stack
- **Language & UI:** Kotlin, Jetpack Compose (Material 3), Coroutines & StateFlow (`23` Kotlin modules, ~12.5k LOC)
- **System & Hardware:** Android SDK (`minSdk 26` / `targetSdk 35`), AIDL, Shizuku API (`v13.1.5`), LSPosed HiddenApiBypass (`v6.2`), Linux `sysfs` / BMS telemetry, WindowManager Overlay, Foreground Services
- **Build System:** Gradle (Kotlin DSL)

---

## Build from Source
1. Open this folder in **Android Studio** (JDK 17, Android SDK installed).
2. Let Gradle sync, then run:
   ```bash
   ./gradlew assembleRelease
   ```
   or build directly via **Build → Build Bundle(s) / APK(s) → Build APK(s)** in Android Studio.
