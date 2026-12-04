# ⌚ OpenWear

> A privacy-first, offline-capable Android companion app for the **DIZO Watch R Talk Go** — built with direct Bluetooth Low Energy (BLE) communication, local Room storage, and no vendor cloud dependency.

[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Platform-Android-green.svg)](https://android.com)
[![Kotlin](https://img.shields.io/badge/Language-Kotlin-purple.svg)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/UI-Jetpack%20Compose-orange.svg)](https://developer.android.com/jetpack/compose)

**Supported watch:** DIZO Watch R Talk Go (Firmware `RH304V001797`, `360×360` round display)  
**Package ID:** `com.nandakumar.openwear`

---

## ✨ Features

| Area | Capabilities |
|------|-------------|
| 🏠 **Dashboard & Sync** | Time (`0xA3`), units & 12h/24h clock (`0xA0`), user profile & raise-to-wake (`0xA9`), battery (`0xA2`), Open-Meteo 2-day weather push (`0xCA`) |
| 🏃 **Steps, Calories & Workouts** | Live hourly steps (`0xB1`) & full-day historical sync (`0xB2 FA`), calories & distance, watch workouts (`0xFD`: Walk, Run, Cycle, Free) with Room history |
| 😴 **Sleep** | Multi-stage sleep sync (`0x31 0x01` + `0x32` on `34F2`: Deep, Light, REM, Awake) with sleep score & efficiency |
| ❤️ **Heart Rate & SpO2** | Live HR (`0xE5`), 24h 10-minute HR history (`0xF7 FA`), daily HR summary (`0xF7 04`), 24h SpO2 history (`0x34 FA`), plus on-demand **Measure HR / SpO2** triggers |
| 🔔 **Smartwatch Controls** | App/SMS notifications (`0xC5` UTF-16BE via `NotificationListenerService`), **Find Watch** (`0xAB`), **Find Phone** (`0xD1 0A`), Alarms, Sedentary (`0xD3`), Drink Water (`0xD4`), Do Not Disturb (`0xD7`) |
| 📦 **Export & Self-Update** | Export health history to CSV/JSON (`OpenWear/exports/`), built-in BLE packet sniffer (`OpenWear/logs/`), and in-app GitHub Release updater (`Settings → About & Updates`) |

---

## 🛠️ Tech Stack

| Layer | Technology |
|-------|-----------|
| **UI** | Jetpack Compose + Material 3 |
| **Architecture** | MVVM + Clean Architecture |
| **DI** | Dagger Hilt |
| **Database** | Room (local, offline) |
| **Async** | Kotlin Coroutines & Flow |
| **BLE** | Android `BluetoothGatt` API (serialized read/write/stream queue) |
| **Background** | Foreground Service + `NotificationListenerService` |

---

## 🧠 DIZO Watch R Talk Go — BLE Protocol (`55FF` / `56FF`)

| Service UUID | Characteristic UUID | Properties | Purpose |
|--------------|---------------------|------------|---------|
| `000055ff-0000-1000-8000-00805f9b34fb` | `000033f1-0000-1000-8000-00805f9b34fb` | `READ \| WRITE` | Feature bitmap (20B) & command writes |
| `000055ff-0000-1000-8000-00805f9b34fb` | `000033f2-0000-1000-8000-00805f9b34fb` | `NOTIFY` | Live HR, steps, battery, SpO2, acks |
| `000056ff-0000-1000-8000-00805f9b34fb` | `000034f1-0000-1000-8000-00805f9b34fb` | `READ \| WRITE_NO_RESPONSE` | Data channel info (`maxPacketLen = 244`) |
| `000056ff-0000-1000-8000-00805f9b34fb` | `000034f2-0000-1000-8000-00805f9b34fb` | `NOTIFY` | Sleep stage payloads (`0x32`) |
| `0000180f-0000-1000-8000-00805f9b34fb` | `00002a19-0000-1000-8000-00805f9b34fb` | `READ \| NOTIFY` | Standard Battery Service |

*(Legacy `000001ff` / `0000fee7` characteristics are retained as a fallback for non-Talk Go Watch R models.)*

---

## ⚡ Build & Install

### GitHub Actions (Recommended)
Every push to `main` builds `app-debug.apk` and publishes it to the **`latest-dev`** GitHub Release, which can also be installed directly from **Settings → About & Updates → Check for Update** inside the app.

### Local CLI Build
```bash
git clone https://github.com/nandakumarjobs9090-png/OpenWear.git
cd OpenWear
.\gradlew.bat assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Pull Debug Logs
```powershell
adb pull /sdcard/Android/data/com.nandakumar.openwear/files/OpenWear/logs/ ./logs
```

---

## 🗺️ Roadmap

- [x] **Phase 1:** Talk Go (`55FF`/`56FF`) sync for time, steps/kcal/km, sleep, 24h HR & SpO2, battery, weather, and capability probe
- [x] **Phase 2:** Phone notifications (`0xC5`), Find Watch / Find Phone, alarms, reminders, DND, and live Settings controls
- [x] **Phase 3:** On-demand HR/SpO2 triggers, watch workouts (`0xFD`), CSV/JSON health export, and in-app GitHub Release updater
- [ ] **Phase 4:** Custom `360×360` watch face builder & BLE uploader (`0x26` / `0x27`)

---

## ⚖️ License

Licensed under the **Apache 2.0 License** — see [LICENSE](LICENSE) for details.

## ⚠️ Disclaimer

This project is an independent effort and is **not affiliated with, endorsed by, or connected to** DIZO, Realme, or any watch manufacturer. Provided as-is with no warranty.
