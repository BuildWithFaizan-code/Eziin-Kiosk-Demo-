# EZinn Concierge — Hotel Self-Service Check-In / Check-Out Kiosk Software

Enterprise-grade, high-contrast Android kiosk application built with **Kotlin + Jetpack Compose + C++17 NDK/JNI + Room SQLite WAL**.

## Repository Structure

| Folder | Description |
| :--- | :--- |
| [`EzinnKiosk/`](EzinnKiosk/) | Android Studio / Gradle (`8.14`) project (`com.ezinn.kiosk`) including Kotlin Compose UI, `:hardware` isolated AIDL service, Room WAL DB + swappable PMS ports, C++17 NDK (`libezinn_hal.so`), and C++/JVM checkpoint tests. |
| [`docs/`](docs/) | System architecture, installation/deployment runbook, and vendor SDK / JNI development documentation. |
| [`dev res/`](dev%20res/) | Physical kiosk cabinet references, hardware datasheets, and guest flow diagrams. |

> **Note:** Vendor binary archives & ISOs in `Hardware res/` (~2.3 GB) are excluded via `.gitignore` due to GitHub's 100 MB file size limit; every protocol, VID/PID, REST API, and `.so`/`.dll` integration detail is documented in [`docs/DEVELOPMENT_SDK_AND_NATIVE_LIBS_GUIDE.md`](docs/DEVELOPMENT_SDK_AND_NATIVE_LIBS_GUIDE.md).

## Documentation

* [Architecture & System Design (`ARCHITECTURE_AND_SYSTEM_DESIGN.md`)](docs/ARCHITECTURE_AND_SYSTEM_DESIGN.md)
* [Kiosk Install & Run Guide (`KIOSK_INSTALL_AND_RUN_GUIDE.md`)](docs/KIOSK_INSTALL_AND_RUN_GUIDE.md)
* [Development, Vendor SDKs & Native Libs (`DEVELOPMENT_SDK_AND_NATIVE_LIBS_GUIDE.md`)](docs/DEVELOPMENT_SDK_AND_NATIVE_LIBS_GUIDE.md)

## Quick Build & Verification

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
Set-Location "EzinnKiosk"
.\gradlew.bat testDebugUnitTest assembleDebug --no-daemon
```
