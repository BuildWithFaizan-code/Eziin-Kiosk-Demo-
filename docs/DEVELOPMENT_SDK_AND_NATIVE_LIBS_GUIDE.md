# EZinn Concierge Kiosk — Development, Vendor SDKs & Native Libraries (`.so` / `.dll` / `.jar`) Guide

> **Audience:** Android, C++ NDK, and Hardware Integration Engineers extending `EzinnKiosk` or swapping Cloud PMS / Scanner / QR / Camera vendor SDKs.

---

## 1. Build Environment & Toolchain

| Component | Exact Version / Path | Notes |
| :--- | :--- | :--- |
| **JDK** | **OpenJDK `21.0.10`** (`C:\Program Files\Android\Android Studio\jbr`) | Always set `JAVA_HOME` to Android Studio JBR; newer JDKs (e.g., Java `26`) break Gradle 8.14 Groovy scripts. |
| **Gradle / AGP / Kotlin** | Gradle **`8.14`**, AGP **`8.11.1`**, Kotlin **`2.0.21`**, KSP **`2.0.21-1.0.27`** | Compose BOM `2024.10.00`, Room `2.6.1`, OkHttp `4.12.0`. |
| **Android SDK / NDK** | `compileSdk = 35`, `minSdk = 26`, **NDK `28.2.13676358`**, **CMake `3.22.1`** | Builds C++17 (`libezinn_hal.so`) for `arm64-v8a`, `armeabi-v7a`, `x86_64` with `ANDROID_STL=c++_shared`. |
| **Host C++ Compiler (Windows)** | `C:\msys64\ucrt64\bin\g++.exe` (`-std=c++17`) | Used to execute `app/src/test/cpp/hal_protocol_test.cpp` directly on Windows in `<1s`. |

### Build & Test Commands (Windows PowerShell)
```powershell
# 1. Build Debug APK + Run All 5 JVM Unit Checkpoints
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
Set-Location "g:\Clients Works\New tech Infosol\Ezinn Kiosk sft\EzinnKiosk"
.\gradlew.bat testDebugUnitTest assembleDebug --no-daemon

# 2. Compile & Run Host C++17 Protocol Tests (with POSIX SerialPort stub)
$gxx = "C:\msys64\ucrt64\bin\g++.exe"
$cpp = "g:\Clients Works\New tech Infosol\Ezinn Kiosk sft\EzinnKiosk\app\src\main\cpp"
& $gxx -std=c++17 -Wall -Wextra -I $cpp `
  "g:\Clients Works\New tech Infosol\Ezinn Kiosk sft\EzinnKiosk\app\src\test\cpp\hal_protocol_test.cpp" `
  "<path-to-serial-stub.cpp>" `
  "$cpp\k750_protocol.cpp" "$cpp\crt603_ccid.cpp" "$cpp\masung_escpos.cpp" "$cpp\mrz_parser.cpp" "$cpp\card_crypto.cpp" `
  -o "hal_protocol_test.exe"; .\hal_protocol_test.exe
```

---

## 2. Vendor SDK & Native Binary Audit (`Hardware res/`)

All vendor packages inside [`Hardware res/`](../Hardware%20res) were extracted into [`Hardware res/_extracted/`](../Hardware%20res/_extracted) and inspected down to protocol/JNI/bytecode level. **Why we wrote `libezinn_hal.so` instead of blindly bundling every vendor binary:**

| Kiosk Peripheral | Vendor Archive in `Hardware res/` | Vendor Binaries Inspected | Strategy Implemented in `EzinnKiosk` |
| :--- | :--- | :--- | :--- |
| **TTCE-K750-L Room Card Dispenser** | `K720、K730、K750通用_Android开发资料-(V20170122)(1).rar` | `K720_Dll.jar`, **`armeabi/libhello-jni.so`** *(32-bit ARMv5 only!)* | **CRITICAL FIX:** `libhello-jni.so` crashes with `UnsatisfiedLinkError` on 64-bit `arm64-v8a` Android boards. We decompiled `K720_Serial` bytecode and implemented the exact `STX/Addr/Len/Payload/ETX/XOR` + `ACK`/`ENQ` protocol in 64-bit/32-bit C++17 (`serial_port.cpp` + `k750_protocol.cpp`). |
| **T-603 (`CRT-603-CZX`) NFC Reader** | `crt603czx安卓完整版.rar` | **`armeabi/libcrt603czxjni.so`**, `libccid.so`, `libpcscd_jni.so`, `libpcsclite.so`, `libusb.so`, `libwlt2bmp.so` *(all 32-bit `armeabi` only!)* | Implemented pure 64-bit/32-bit USB CCID (`0x62`/`0x6B`/`0x6F`) + PC/SC APDU (`FF CA`, `FF 82`, `FF 86`, `FF B0`, `FF D6`) + Creator `0x68 0x92` RF/Mifare control frames in `crt603_ccid.cpp` driven over Android `UsbManager` bulk pipes in `T603NfcDriver.kt`. |
| **ITL Spectral Payout Cash Module** | `ITL纸币器通用开发资料.7z` + `.bv1` firmware dataset | **`Android-REST-API-V1.5.1.apk`**, `.NET 4.8` & `.NET 8.0` **`ITLCashDevice.dll`**, `ITLComms.dll`, `EmbedIO.dll` | On Android, ITL runs as an external service (`Android-REST-API-V1.5.1.apk`) exposing loopback HTTP JSON/JWT on `127.0.0.1:5000/api` (`OpenConnection`, `SetDenominationInhibits`, `EnableAcceptor`, `EnablePayout`, `GetDeviceStatus` at `200ms` poll, `DispenseValue`, `GetAllLevels`). Driven by `ItlRestCashDriver.kt`. *(Do NOT bundle Windows `.dll` files into Android!)* |
| **Masung 80mm Thermal Printer** | `美松安卓打印机开发资料.7z` | **`arm64-v8a`/`armeabi-v7a`/`x86_64` `libmsprintdata1.so`**, `libmsprintsdk.so`, `libmsprintcom.so`, `jna.jar`, `PrintCmd.java`, `UsbDriver.java` | Extracted exact `VID=0x0519` (`PID=0x2013` / `0x2015`), ESC/POS byte commands, `13 50 48` `PrintQrcodeII`, and `10 04 01..04` 4-byte sensor bitmask into `masung_escpos.cpp` + `MasungPrinterDriver.kt` — eliminating heavyweight JNA reflection overhead and supporting both USB & RS232 cleanly. |
| **KR160 Passport & ID Scanner** | `2025开发包.7z` | `Sinosecu Passport Reader64bitV6.8.2.1 Update5.iso` (`setup.exe`, USB CDC & QR module drivers — Windows x64 installer) | Implemented native 64-bit C++17 + JVM validator for ICAO 9303 TD3 (`2×44`), TD1 (`3×30` ID/`DL`), and **AAMVA PDF417 Driving Licenses** (`mrz_parser.cpp`). Exposed drop-in `Kr160ScannerDriver.ExternalVendorSdkHook` for binding any Android-board camera/OCR capture `.so`/`.aar`. |

---

## 3. Native C++17 JNI Surface (`libezinn_hal.so`)

Declared in [`NativeHalBridge.kt`](../EzinnKiosk/app/src/main/java/com/ezinn/kiosk/hardware/jni/NativeHalBridge.kt) and implemented in [`ezinn_jni_bridge.cpp`](../EzinnKiosk/app/src/main/cpp/ezinn_jni_bridge.cpp):

| Category | JNI Method Signature | Underlying C++ Module |
| :--- | :--- | :--- |
| **Serial Probe** | `nativeProbeSerialPorts(): Array<String>` | `SerialPort::probeCandidatePorts()` (`/dev/ttyS*`, `/dev/ttyUSB*`, `/dev/ttyACM*`, `/dev/s3c2410_serial*`, `/dev/ttymxc*`) |
| **TTCE-K750-L** | `nativeK750Open(portPath, baudrate)`, `nativeK750Close()`, `nativeK750QuerySensors()`, `nativeK750TransportCmd(cmdCode)`, `nativeK750GetCardUid()`, `nativeK750WriteSectorBlocks(sector, key6, payload48)`, `nativeK750ReadSectorBlocks(sector, key6)` | `serial_port.cpp` (POSIX `termios` + `poll`) & `k750_protocol.cpp` (`FC0`, `FC4`, `FC7`, `FC8`, `DB`, `RS`, S50 Mifare) |
| **T-603 (`CRT-603`)** | `nativeCrt603BuildPowerOn(seq)`, `nativeCrt603BuildEscape(seq, ctrlCmd)`, `nativeCrt603BuildXfr(seq, apdu)`, `nativeCrt603BuildGetUid(seq)`, `nativeCrt603ParseResponse(rawRx)` | `crt603_ccid.cpp` (USB CCID `0x62`/`0x6B`/`0x6F` & `0x80`/`0x83` parser) |
| **Masung 80mm** | `nativeMasungStatusQuery()`, `nativeMasungDecodeStatus(rx4)`, `nativeMasungBuildReceiptBytes(title, bodyText, qrPayload)`, `nativeMasungSerialPrint(portPath, baudrate, printBytes)` | `masung_escpos.cpp` (ESC/POS + `PrintQrcodeII` + 4-byte sensor decoder) |
| **ID / DL Parser** | `nativeParseMrz(rawMrz, year, month, day): Array<String>` | `mrz_parser.cpp` (ICAO 9303 TD3/TD1 + AAMVA PDF417 Driving License) |
| **Room Card Crypto** | `nativeEncodeRoomCardSector(...)`, `nativeVerifyRoomCardSector(sector48)` | `card_crypto.cpp` (SHA-256 + HMAC-SHA256 48-byte Sector 2 codec) |

---

## 4. Extending & Swapping External Modules

### 4.1 Attaching a Vendor Android KR160 `.aar` / `.so` Capture Hook
1. Drop the Android `.aar` into `EzinnKiosk/app/libs/` (or `arm64-v8a` `.so` into `app/src/main/jniLibs/arm64-v8a/`).
2. Implement `Kr160ScannerDriver.ExternalVendorSdkHook` inside [`KioskHardwareService.kt`](../EzinnKiosk/app/src/main/java/com/ezinn/kiosk/hardware/service/KioskHardwareService.kt) and set `kr160Driver.vendorHook`:
   * Return `rawMrzOrPdf417` string from `triggerCaptureMrz()`.
   * `KioskOrchestrator.onRawIdCaptured()` automatically routes it through `NativeHalBridge.parseMrz()` and displays the Review & Confirm ID screen.

### 4.2 Attaching a QR Code Scanner (`Reserved Slot`) & Dual-Lens Camera (`Remote Help`)
* **QR Scanner:** Add a `QrScannerDriver` extending `BaseDeviceActor(DeviceType.QR_SCANNER)` in `hardware/hal/`, wire USB HID / CDC / CameraX ML Kit into `KioskHardwareService`, expose scan AIDL event, and replace `RetrieveBookingReservedSlotScreen` in [`ReservedScreens.kt`](../EzinnKiosk/app/src/main/java/com/ezinn/kiosk/ui/screens/ReservedScreens.kt) calling `pmsGateway.findReservation(...)`.
* **Remote Help Camera:** Connect WebRTC / SIP / VoIP view inside `RemoteHelpOverlay` (`ReservedScreens.kt`); inactivity watchdog automatically freezes while `remoteHelpOpen == true`.

### 4.3 Swapping Local Temp DB with Live Cloud Hotel PMS & Card Server
1. Implement [`IPmsGateway`](../EzinnKiosk/app/src/main/java/com/ezinn/kiosk/domain/ports/HotelPorts.kt) (e.g., `CloudPmsGateway`) with OkHttp/Retrofit calls to the hotel's PMS API.
2. Optionally implement `IKeyCardAuthority` if the PMS server issues proprietary Mifare sector bytes.
3. Swap instantiation inside [`EzinnKioskApp.kt`](../EzinnKiosk/app/src/main/java/com/ezinn/kiosk/EzinnKioskApp.kt).
4. **Never remove** `CoreEntities.kt` (`tx_wal`, `cash_recycler_inventory`, `escrow_vouchers`, `receipt_jobs`, `hardware_health_events`, `audit_logs`) — they remain the local kiosk financial & hardware audit vault regardless of Cloud PMS connectivity.

---

## 5. Adding a New C++ / `.so` Native Driver Cleanly
1. Place `.h` and `.cpp` inside `EzinnKiosk/app/src/main/cpp/`.
2. Register the `.cpp` in `EzinnKiosk/app/src/main/cpp/CMakeLists.txt` (`add_library(ezinn_hal SHARED ...)`).
3. Add `JNIEXPORT` C linkage wrapper in `ezinn_jni_bridge.cpp` and matching `external fun` in `NativeHalBridge.kt`.
4. Wrap in a single-writer actor extending `BaseDeviceActor` inside `hardware/hal/`.
5. Add protocol unit assertions in `app/src/test/cpp/hal_protocol_test.cpp` and JVM assertions in `app/src/test/java/com/ezinn/kiosk/CheckpointVerificationTest.kt`.
