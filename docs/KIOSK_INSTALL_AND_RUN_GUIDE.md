# EZinn Concierge Kiosk — Installation, Deployment & Runbook

> **Applies To:** Pre-delivery tablet/emulator testing (`Simulation Mode`) and production EZinn Android Kiosk cabinet deployment (`Live Hardware Mode`).

---

## 1. Prerequisites & APK Location

* **Installable Debug APK:**
  `g:\Clients Works\New tech Infosol\Ezinn Kiosk sft\EzinnKiosk\app\build\outputs\apk\debug\app-debug.apk`
* **Application / Activity IDs:**
  * Debug Package: **`com.ezinn.kiosk.debug`**
  * Release Package: **`com.ezinn.kiosk`**
  * Launcher / Home Activity: **`com.ezinn.kiosk.MainActivity`**
  * Hardware Daemon Process: **`com.ezinn.kiosk.hardware.service.KioskHardwareService`** (`android:process=":hardware"`)
* **Target Android Requirements:**
  * Android **8.0+ (API 26+)** (`minSdk = 26`, `targetSdk = 35`)
  * Bundled native ABIs: **`arm64-v8a`**, **`armeabi-v7a`**, **`x86_64`** (zero 32-bit-only `.so` crashes).
  * USB Host (`android.hardware.usb.host`) support for OTG / internal hub hardware.

---

## 2. Installing on Android Tablet / Kiosk Hardware via ADB

### Step 1 — Authorize USB Debugging
1. On the Android kiosk/tablet, go to **Settings → About Tablet → tap Build Number 7 times** to enable **Developer Options**.
2. Open **Settings → System → Developer Options** and enable **USB Debugging**.
3. Connect USB-C / USB-A to PC and tap **Allow** (*"Always allow from this computer"*) on the prompt.
4. Verify connection from Windows PowerShell:
   ```powershell
   & "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" devices -l
   ```
   Confirm status reads `device` (not `unauthorized`).

### Step 2 — Install & Launch the Kiosk App
```powershell
# Install or upgrade cleanly (-r keeps user permissions; add -d if downgrading)
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" install -r "g:\Clients Works\New tech Infosol\Ezinn Kiosk sft\EzinnKiosk\app\build\outputs\apk\debug\app-debug.apk"

# Launch immediately
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" shell am start -n com.ezinn.kiosk.debug/com.ezinn.kiosk.MainActivity
```

*(Database upgrades automatically from `v1` to `v2` via `fallbackToDestructiveMigration()` with fresh seeded rooms `101`–`402`, active stays `EZ103` & `EZ203`, and `64 / 80` recycler cash float.)*

---

## 3. Running in Production Kiosk Cabinet (Live Hardware Setup)

### Step 1 — Install Vendor ITL Android Service (`Spectral Payout`)
The `ItlRestCashDriver` communicates over loopback **`http://127.0.0.1:5000/api`** (`network_security_config.xml` explicitly permits `127.0.0.1` / `localhost` cleartext only):
1. Install ITL's background REST server APK bundled in Vendor SDKs:
   ```powershell
   & "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" install "g:\Clients Works\New tech Infosol\Ezinn Kiosk sft\Hardware res\_extracted\ITL纸币器通用开发资料\ITL通用开发资料\ITL_SDK_Package_v3.2.4_ext\ITL_SDK_Package_v3.2.4\REST_API_Android\Android-REST-API-V1.5.1.apk"
   ```
2. Launch ITL's Android service once, grant USB permission for the **Spectral Payout** USB/CDC port, and verify its service runs on port `5000` (credentials configured in `ItlRestCashDriver`: `admin` / `password`).

### Step 2 — Verify Physical Peripherals & Permissions
When USB cables are attached inside the kiosk cabinet:
* `MainActivity` + `KioskLockManager.requestMissingUsbPermissions()` requests Android `UsbManager` permission automatically on startup and hot-plug (`USB_DEVICE_ATTACHED`).
* Approve **"Always open EZinn Concierge Kiosk when device is connected"** on each USB popup so unattended reboots never stall:
  * **Masung 80mm Thermal Printer** (`VID: 0x0519`, `PID: 0x2013` / `0x2015`)
  * **T-603 (`CRT-603-CZX`) Contactless NFC Reader** (`USB CCID Class 11` / `VID: 0x23A4`)
  * **USB-Serial Bridges (`FTDI 0x0403`, `PL2303 0x067B`, `CH340 0x1A86`, `CP210x 0x10C4`)** for **TTCE-K750-L Card Dispenser** (`/dev/ttyS*` / `/dev/ttyUSB*`, `9600 baud`).
* Note: On factory rooted kiosk Android images, if `/dev/ttyS*` nodes return permission denied to non-system apps, run inside `adb shell` (or kiosk `init.rc`):
  ```bash
  chmod 0666 /dev/ttyS* /dev/ttyUSB*
  ```

### Step 3 — Switch From Simulator Mode to Live Hardware
1. Tap anywhere on **IdleScreen** → tap **`HAL`** (top-right) or 5-tap **`EZ`** logo.
2. Turn **Simulation Mode OFF**.
3. Tap **Re-Probe USB/COM**.
4. Open **`8 Checkpoints`** → tap **`RUN ALL 8 HARDWARE & CORE CHECKPOINT TESTS`**. Confirm **`CP1`–`CP8`** all show green.

---

## 4. Production Kiosk Lockdown (Home Launcher + 24/7 Screen Pinning)

The app already includes **`KioskLockManager`** (immersive sticky fullscreen, hides Android navigation/status bars, `FLAG_KEEP_SCREEN_ON`) and **`BootReceiver`** (auto-starts `MainActivity` on `BOOT_COMPLETED` / `LOCKED_BOOT_COMPLETED`).

To lock the cabinet permanently so guests cannot exit to Android Settings:
1. **Set EZinn as Home Launcher:** First press Home → choose **EZinn Kiosk** → **Always** (manifest declares `CATEGORY_HOME` + `CATEGORY_DEFAULT`).
2. **Optional Full Device Owner (`LockTask` mode):** On a factory-reset kiosk tablet provisioned via MDM (or after adding a `DeviceAdminReceiver` component for `dpm set-device-owner`), once `DevicePolicyManager.isLockTaskPermitted(packageName)` returns `true`, `KioskLockManager.applyImmersiveKioskMode()` automatically calls `activity.startLockTask()`.

---

## 5. Seeded Data & Test Scenarios Immediately Available

| Seed Item | Code / Card UID | Details / How to Use in Testing |
| :--- | :--- | :--- |
| **Active Stay #1** | Code **`EZ103`** / NFC UID **`A47B2C19`** | Guest: `ELENA ROSTOVA`, Room `103` (Standard Queen), **`EUR`**, `€50.00` **refundable security deposit held**. Use in **Extend Stay** or **Check-Out** (tests automatic cash deposit refund!). |
| **Active Stay #2** | Code **`EZ203`** / NFC UID **`D90E3F81`** | Guest: `MARCUS VANCE`, Room `203` (Deluxe King), **`USD`**, **`$25.00` balance due** (`Late Lounge Service Fee`). Use in **Check-Out** (tests balance payment + change return). |
| **Available Walk-In Rooms** | `101` (`$110`), `102` (`$118`), `201` (`$150`), `202` (`$165`), `301` (`$180`), `302` (`$195`), `401` (`$240`), `402` (`$265`) | Distinct wing/suite rates in both `USD` and `EUR` selectable during **Check-In**. |
| **Circulation Box Float** | `64 / 80` mixed notes (`36 USD`, `28 EUR`) | Overflow notes beyond `80` auto-route to `1000`-sheet cashbox. |

---

## 6. Operational Troubleshooting

| Symptom | Root Cause & Resolution |
| :--- | :--- |
| **`HAL` bar shows `K750-L Disconnected`** | Check RS232 `/dev/ttyS*` permissions (`chmod 0666`) or USB-to-RS232 adapter power (`24V` cabinet rail for K750-L). Tap **Re-Probe USB/COM**. |
| **`Warning: Receipt Printer paper out`** | Masung `10 04 01..04` status decoder returned code `7` (`PAPER_OUT`). Replace 80mm paper roll; guests continue uninterrupted using **Digital QR / Email receipt fallback**. |
| **High Bills (`$100`, `€200`, `€500`) Show `⊘` Inhibited** | Expected safety behavior! `ChangeCalculator` detected that the `80`-note circulation box lacks exact change denominations for the current `remainingDueCents`. Insert smaller denominations or refill recycler float. |
| **Boot Alert Banner: `Escrow Vouchers Recovered`** | Power loss or force-stop occurred after cash was inserted. `KioskOrchestrator.runBootRecovery()` recovered inserted cents from `tx_wal` into `escrow_vouchers` (check `HAL` → `Cash & DB WAL` tab for voucher code). |
