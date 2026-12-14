# EZinn Concierge Kiosk — Architecture & System Design Specification (AI & Engineering Reference)

> **Purpose:** Complete canonical blueprint for AI agents and senior engineers working on the **EZinn Kiosk** software (`com.ezinn.kiosk`). Everything in this document reflects the implemented codebase inside [`EzinnKiosk/`](../EzinnKiosk).

---

## 1. System Objectives & Enterprise Guarantees

| Constraint | Implemented Engineering Solution |
| :--- | :--- |
| **Zero UI Freeze / Crash Containment** | All serial/USB/REST polling runs in an isolated Android Foreground Service process (`android:process=":hardware"`, `KioskHardwareService`) bound via typed Binder AIDL (`IKioskHardwareService` / `IHardwareEventListener`). A blocking or dying hardware driver never drops the Compose UI or database transaction. |
| **Zero Lost Cash / Crash Safety** | **Room SQLite Write-Ahead Logging (WAL)** + **Write-Ahead Transaction Ledger (`tx_wal`)**. Every inserted banknote is persisted before UI counters update; boot-time crash recovery (`KioskOrchestrator.runBootRecovery`) detects incomplete cash sessions and generates cryptographically referenced **Escrow Vouchers (`escrow_vouchers`)** redeemable at the front desk. |
| **Zero Stuck-Change Traps** | **Bounded Subset-Sum Backtracking Solver (`ChangeCalculator.solveChangePlan`)** + **Dynamic ITL Bill Inhibit Engine (`ChangeCalculator.computeDynamicInhibits`)** inhibits high denominations *before* insertion if the `80`-note circulation box cannot return exact change. |
| **Strict Currency Isolation** | Each payment session locks strictly to a single chosen currency (**USD** `$1, $2, $5, $10, $20, $50, $100` OR **EUR** `€5, €10, €20, €50, €100, €200, €500`). Mixed-currency insertion and third-party currencies (e.g., `GBP`) are rejected in hardware inhibits, `SimulatorEngine`, and `KioskOrchestrator`. |
| **64-bit Native Performance** | Pure C++17 NDK/JNI shared library (**`libezinn_hal.so`**) compiled across `arm64-v8a`, `armeabi-v7a`, and `x86_64`, bypassing 32-bit-only vendor `.so` binaries (`armeabi`). |
| **Cloud PMS Ready / Offline Local First** | Kiosk core tables are permanently decoupled from hotel inventory/stay tables via domain ports **`IPmsGateway`** and **`IKeyCardAuthority`**. Currently backed by `LocalTempPmsGateway` + `LocalCardAuthority`, swappable 1:1 with Cloud PMS REST/GraphQL without rewriting UI or HAL code. |

---

## 2. Two-Process Architecture Diagram

```
+-----------------------------------------------------------------------+
|  PROCESS 1: :ui (Main Application Process)                            |
|                                                                       |
|  MainActivity -> EzinnKioskTheme -> KioskRootApp (Jetpack Compose)    |
|     ├── Screens: Idle, Welcome, Check-In, Extend, Check-Out, Reserve  |
|     ├── Chrome:  KioskTopChrome, InactivityModal, RemoteHelpOverlay   |
|     └── Admin:   HardwareDiagnosticSheet ("HAL" button / 5-tap EZ)    |
|                                                                       |
|  KioskOrchestrator (Coroutine StateFlow + cashMutex + InactivityLoop) |
|     ├── Ports: IPmsGateway (LocalTempPmsGateway)                      |
|     │          IKeyCardAuthority (LocalCardAuthority)                 |
|     ├── Domain: ChangeCalculator, ReceiptBuilder                      |
|     └── DB:    KioskDatabase (Room SQLite WAL mode, v2)               |
+-----------------------------------+-----------------------------------+
                                    |  Binder IPC (AIDL)
                                    |  IKioskHardwareService / IHardwareEventListener
+-----------------------------------v-----------------------------------+
|  PROCESS 2: :hardware (KioskHardwareService Foreground Service)       |
|                                                                       |
|  Mode Switch: LIVE HARDWARE  <--->  SIMULATOR MODE (SimulatorEngine)  |
|  Device Actors (single-writer coroutine queues via BaseDeviceActor):  |
|     ├── ItlRestCashDriver   --> OkHttp -> 127.0.0.1:5000/api (ITL)    |
|     ├── K750DispenserDriver --> JNI libezinn_hal.so -> /dev/ttyS|USB  |
|     ├── T603NfcDriver       --> UsbManager + JNI CCID framer          |
|     ├── MasungPrinterDriver --> UsbManager / COM + JNI ESC/POS        |
|     └── Kr160ScannerDriver  --> Vendor hook + JNI MRZ/AAMVA parser    |
+-----------------------------------------------------------------------+
```

---

## 3. Core Algorithms & State Machines

### 3.1 Cash Settlement & Change Saga (`ITL Spectral Payout`)
* **Hardware Specs Enforced:**
  * Interface: **USB / Open Collector RS232** via ITL Android REST API v1.5.1 (`http://127.0.0.1:5000/api`) or `SimulatorEngine`.
  * **Circulation Box (Recycler):** Max **`80` mixed notes** (`RECYCLER_MAX_NOTES = 80`).
  * **Drop Cashbox:** Max **`1000` sheets** (`CASHBOX_MAX_NOTES = 1000`).
  * **Routing Rule (`KioskOrchestrator.handleCashEvent`):** Every inserted note increments `recyclerCount` only if `invRow.routeToRecycler == true` AND `db.cashInventoryDao().getTotalRecyclerNotes() < 80`; otherwise it automatically routes to `cashboxCount`. If cashbox count hits `1000`, intake stops and protects existing funds.
* **Single-Writer Serialization:** All banknote events execute under `cashMutex.withLock` so rapid bill insertions cannot race balance or inhibit updates.
* **Two-Phase Settlement Confirmation Gate:**
  1. While `insertedCents < dueCents`: after every note (`STORED`/`STACKED`), recompute `remaining`, update dynamic channel inhibits, and display `Total Due`, `Cash Received`, and `Remaining`.
  2. Immediately when `insertedCents >= dueCents`:
     * Disable cash acceptor (`hardware.stopCashSession()`).
     * Compute `changeTarget = insertedCents - dueCents` and run `ChangeCalculator.solveChangePlan(changeTarget, inv)`.
     * Enter **`awaitingConfirm = true`** showing **Exact Total Due**, **Total Cash Received** (plus note counts), and **Change Due Back** (plus payout note plan).
     * Guest taps **`Confirm, Return $X.XX Change & Print Receipt`** (`confirmCashSettlementAndDispenseChange()`), which calls `hardware.dispenseCash(...)`, creates an `EscrowVoucherEntity` for any shortfall, advances WAL state to `CASH_SETTLED`, encodes key card / extends / checks out, and prints the receipt.

### 3.2 Identity Document Extraction & Confirmation (`KR160`)
Both native C++ (`MrzParser` in `mrz_parser.cpp`) and JVM (`NativeHalBridge.parseMrzJvm`) execute identical validation rules:
1. **Passport (ICAO 9303 TD3 — 2 × 44 chars):** Validates all 5 check digits (`doc`, `dob`, `expiry`, optional/personal, composite `line2[43]`) using modulus-10 weights `{7, 3, 1}` + expiry check against current calendar date.
2. **National ID / EU Driving License (ICAO 9303 TD1 — 3 × 30 chars):** Validates `DL`/`D1`/`DR` vs `ID` document types and all 4 TD1 check digits + expiry.
3. **US / Canada Driving License (AAMVA PDF417 2D Barcode):** Parses ANSI subfile tags (`DAQ` License #, `DCS` Last Name, `DAC` First Name, `DAD` Middle Name, `DBB` DOB `MMDDYYYY`/`YYYYMMDD`, `DBA` Expiry, `DBC` Sex, `DCG` Country, `DAJ` State).
4. **Mandatory Review & Confirm Gate (`CHECKIN_ENTER_DETAILS`):** Extracted identity fields (`Document Type`, `Full Name`, `License/Doc #`, `Issuing Country/State`, `DOB`, `Expiry`, `Sex`) are presented to the guest for visual verification, optional phone/email entry, and explicit confirmation checkbox + **`Confirm Details & Select Room`** (or **`Re-Scan ID`**) before room selection.

### 3.3 Room Key Card Cryptographic Encoding & Lifecycle (`TTCE-K750-L` + `T-603`)
* **Mifare Classic S50 Sector 2 (`48` bytes = Blocks `8, 9, 10`):** Built & verified bit-identically by C++ `CardCrypto` and Kotlin `RoomCardPayloadCodec`:
  * Magic `EZKN` + active flag (`1`/`0`) + Booking hash (`4B`) + Room number (`8B` UTF-8) + Key sequence (`4B` big-endian) + Valid-From & Valid-Until timestamps (`8B` each) + Version (`1B`) + **`16`-byte HMAC-SHA256** tag (`hmacSha256` with server-secret key).
* **Check-In Card Issuance (`K750DispenserDriver.dispenseAndEncodeCard`):**
  1. `FC7` move blank card to RF position -> read chip UID -> authenticate & write 48-byte Sector 2 (`keySeq = 1`, `active = true`) -> **read-back HMAC verify**.
  2. On verification failure: retract bad card (`DB` to recycle box) and automatically retry on a fresh card up to 3 times before moving to mouth (`FC4`/`FC0`)!
* **Extend Stay (`T603NfcDriver`):** Reads card UID + Sector 2, computes `newCheckOutMs` (deposit strictly skipped on extension), and re-writes Sector 2 with incremented `keySeq` & new expiry.
* **Check-Out (`K750DispenserDriver.intakeWipeAndCapture`):** Enables front card intake (`FC8`), overwrites Sector 2 with `active = false`, captures card into internal recycle bin (`DB`), marks `REVOKED` / `RETRACTED_REVOKED` in DB, and writes `KEY_REVOCATION` audit log.

### 3.4 Multi-Kiosk Room Concurrency & Per-Room Pricing
* **`RoomEntity` & `RoomInfo`:** Carry per-room `rateUsdCents`, `rateEurCents`, and `wingLabel` (distinct wing/corner/view pricing displayed directly on each room tile in `CheckInSelectRoomScreen` and confirmed prior to payment).
* **Atomic Room Soft-Lock:** `TempPmsDao.tryAcquireLock` executes an atomic conditional SQL `UPDATE` checking `status = 'AVAILABLE'` and expiry TTL (`300s`). Releasing on cancel/back frees the room immediately.

---

## 4. Database Schema Split (`KioskDatabase` — Room WAL v2)

### A. Permanent Kiosk Core Tables (Never Removed When Swapping Cloud PMS)
| Table | Entity Class | Purpose |
| :--- | :--- | :--- |
| `tx_wal` | `TxWalEntity` | Crash-safe cash & hardware state ledger (`CASH_COLLECTING`, `CASH_SETTLED`, `COMPLETED`, `CANCELLED`, `ESCROW_RECOVERY`, `FAULTED`). |
| `cash_recycler_inventory` | `CashInventoryEntity` | Per-denomination counts (`recyclerCount`, `cashboxCount`, `routeToRecycler`) across `USD` & `EUR`. Enforces 80/1000 note caps. |
| `escrow_vouchers` | `EscrowVoucherEntity` | Signed owed-cash receipts issued on boot recovery, payout failure, or float shortage. |
| `receipt_jobs` | `ReceiptJobEntity` | Printable 80mm receipt + QR + `KW:` safety keywords + digital fallback contact log. |
| `hardware_health_events` | `HardwareHealthEntity` | Persistent hardware state changes & warning telemetry. |
| `audit_logs` | `AuditLogEntity` | Immutable trail (`KEY_REVOCATION`, check-in/out actions). |

### B. Swappable Temporary Hotel PMS Tables (Replace via `IPmsGateway` / `IKeyCardAuthority`)
| Table | Entity Class | Purpose |
| :--- | :--- | :--- |
| `temp_pms_room_types` | `RoomTypeEntity` | Category catalog, amenities, base rates & security deposit policy. |
| `temp_pms_rooms` | `RoomEntity` | Room inventory (`101`–`402`), floor/wing label, per-room USD/EUR rates, concurrency soft-lock columns. |
| `temp_pms_guests` | `GuestEntity` | Extracted & verified ID/DL identity + optional contact details. |
| `temp_pms_bookings` | `BookingEntity` | Stay state (`CHECKED_IN`, `CHECKED_OUT`), dates, rate, deposit tracking (`depositCollected`, `depositRefunded`). |
| `temp_pms_folio_items` | `FolioItemEntity` | Itemized room charges, deposits, lounge fees, and cash credits (`net balance`). |
| `temp_pms_room_keys` | `RoomKeyEntity` | Issued Mifare UID, `keySeq`, hex payload, `ACTIVE` / `REVOKED` status. |

---

## 5. Complete UI Navigation & Reserved Expansion Slots

| Flow | Screen Enum Sequence (`KioskScreen`) | Pre-Flight Gate / Hardware Checkpoints |
| :--- | :--- | :--- |
| **Attract / Home** | `IDLE` -> `WELCOME` | GPU-light pulsing canvas (`IdleScreen`); pre-flight hardware readiness matrix (`WelcomeScreen`). |
| **Check-In (Walk-in)** | `CHECKIN_ROOM_TYPE` -> `CHECKIN_SCAN_ID` -> `CHECKIN_ENTER_DETAILS` -> `CHECKIN_SELECT_ROOM` -> `CHECKIN_PAYMENT` -> `CHECKIN_ISSUING_KEY` -> `CHECKIN_COMPLETE` | Blocked if `KR160`, `K750`, or `ITL` faulted. Validates MRZ/PDF417, soft-locks room, enforces currency & 80/1000 caps, confirms settlement & change, encodes/verifies key, prints 80mm/QR receipt. |
| **Extend Stay** | `EXTEND_TAP_OR_LOOKUP` -> `EXTEND_SUMMARY` -> `EXTEND_DURATION` -> `EXTEND_REVIEW` -> `EXTEND_PAYMENT` -> `EXTEND_REENCODE_KEY` -> `EXTEND_COMPLETE` | Requires `ITL` online (`T-603` offline falls back to Booking Code lookup). Deposit strictly skipped (`$0.00`). Re-encodes key on `T-603`. |
| **Check-Out** | `CHECKOUT_TAP_OR_LOOKUP` -> `CHECKOUT_REVIEW` -> `CHECKOUT_PAYMENT_OR_REFUND` -> `CHECKOUT_RETURN_AND_WIPE_KEY` -> `CHECKOUT_GOODBYE` | Handles balance due OR negative net refund (`depositCollected && !depositRefunded`), prints folio receipt, wipes & retracts key in `K750` (or marks lost digitally). |
| **Reserved Slots** | `RESERVE_RETRIEVE`, `RemoteHelpOverlay` | `IPmsGateway.findReservation()` and QR / Camera overlays pre-wired in `ReservedScreens.kt` & `KioskRootApp.kt`. |
