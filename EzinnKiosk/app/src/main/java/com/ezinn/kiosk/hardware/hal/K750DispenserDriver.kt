package com.ezinn.kiosk.hardware.hal

import com.ezinn.kiosk.domain.model.DeviceHealthState
import com.ezinn.kiosk.domain.model.DeviceType
import com.ezinn.kiosk.hardware.jni.NativeHalBridge
import kotlinx.coroutines.delay

/**
 * Native C++ JNI Driver for TTCE-K750-L Electric Card Transceiver & Dispenser.
 * Runs over POSIX serial (/dev/ttyS*, /dev/ttyUSB*, /dev/s3c2410_serial*) via libezinn_hal.so.
 */
class K750DispenserDriver : BaseDeviceActor(DeviceType.K750_CARD_DISPENSER) {

    @Volatile
    private var connectedPort: String? = null

    data class DispenseOutcome(
        val success: Boolean,
        val cardUid: String = "",
        val error: String = ""
    )

    suspend fun probeAndOpen(preferredPort: String? = null): Boolean = execute {
        if (!NativeHalBridge.isLoaded) {
            updateState(DeviceHealthState.DISCONNECTED, "Native HAL .so unavailable")
            return@execute false
        }
        val candidates = buildList {
            if (!preferredPort.isNullOrBlank()) add(preferredPort)
            addAll(NativeHalBridge.nativeProbeSerialPorts())
        }.distinct()

        for (port in candidates) {
            val rc = NativeHalBridge.nativeK750Open(port, 9600)
            if (rc >= 0) {
                val sensors = NativeHalBridge.nativeK750QuerySensors()
                if (sensors.size >= 7 && sensors[0] == 1) {
                    connectedPort = port
                    val empty = sensors[1] == 1
                    val low = sensors[2] == 1
                    val jammed = sensors[5] == 1
                    when {
                        jammed -> updateState(DeviceHealthState.FAULTED, "Card jam detected ($port)", "JAM")
                        empty -> updateState(DeviceHealthState.FAULTED, "Card hopper empty ($port)", "EMPTY")
                        low -> updateState(DeviceHealthState.WARNING, "Card hopper low ($port)", "LOW")
                        else -> updateState(DeviceHealthState.READY, "Connected K750-L on $port")
                    }
                    return@execute true
                }
                NativeHalBridge.nativeK750Close()
            }
        }
        connectedPort = null
        updateState(DeviceHealthState.DISCONNECTED, "No K750-L dispenser detected on COM ports")
        false
    }

    suspend fun pollHealth() = execute {
        if (isBusyInTransaction || connectedPort == null || !NativeHalBridge.isLoaded) return@execute
        val s = NativeHalBridge.nativeK750QuerySensors()
        if (s.size < 7 || s[0] != 1) {
            updateState(DeviceHealthState.FAULTED, "K750 sensor timeout on $connectedPort")
            return@execute
        }
        when {
            s[5] == 1 -> updateState(DeviceHealthState.FAULTED, "Card jam detected", "JAM")
            s[1] == 1 -> updateState(DeviceHealthState.FAULTED, "Card hopper empty", "EMPTY")
            s[2] == 1 -> updateState(DeviceHealthState.WARNING, "Card hopper low", "LOW")
            else -> updateState(DeviceHealthState.READY, "Hopper stocked & ready ($connectedPort)")
        }
    }

    /**
     * Check-in Dispense Algorithm:
     * Pull to internal RF position -> read UID -> write 48-byte signed Sector 2 + verify ->
     * if bad card, recycle to error bin and retry (max 3 attempts) -> dispense to mouth & wait for pickup.
     */
    suspend fun dispenseAndEncodeCard(sector48: ByteArray): DispenseOutcome = execute {
        if (connectedPort == null || !NativeHalBridge.isLoaded) {
            return@execute DispenseOutcome(false, error = "K750-L not connected")
        }
        isBusyInTransaction = true
        updateState(DeviceHealthState.BUSY, "Encoding room key...")
        try {
            repeat(3) { attempt ->
                if (NativeHalBridge.nativeK750TransportCmd(1) != 0) { // FC7 -> RF Position
                    NativeHalBridge.nativeK750TransportCmd(5) // Capture faulty card if stuck
                    delay(300)
                    return@repeat
                }
                delay(200)
                val uidBytes = NativeHalBridge.nativeK750GetCardUid()
                if (uidBytes == null || uidBytes.isEmpty()) {
                    NativeHalBridge.nativeK750TransportCmd(5) // DB -> capture bin
                    delay(300)
                    return@repeat
                }
                val wr = NativeHalBridge.nativeK750WriteSectorBlocks(
                    MifareKeyConfig.HOTEL_SECTOR,
                    MifareKeyConfig.DEFAULT_KEY_A,
                    sector48
                )
                if (wr != 0) {
                    NativeHalBridge.nativeK750TransportCmd(5) // Capture bad card, retry next
                    delay(300)
                    return@repeat
                }
                // Move verified card to exit bezel
                if (NativeHalBridge.nativeK750TransportCmd(2) != 0) { // FC4 -> mouth
                    return@execute DispenseOutcome(false, error = "Failed to move encoded card to bezel")
                }
                val uidHex = uidBytes.joinToString("") { "%02X".format(it) }
                // Wait up to 25s for guest to take card; retract if forgotten
                var taken = false
                repeat(50) {
                    delay(500)
                    val st = NativeHalBridge.nativeK750QuerySensors()
                    if (st.size >= 7 && st[0] == 1 && st[3] == 0) {
                        taken = true
                        return@repeat
                    }
                }
                if (!taken) {
                    NativeHalBridge.nativeK750TransportCmd(5) // Retract uncollected card!
                    return@execute DispenseOutcome(false, uidHex, "Card uncollected — retracted for security")
                }
                updateState(DeviceHealthState.READY, "Issued room card $uidHex (attempt ${attempt + 1})")
                return@execute DispenseOutcome(true, uidHex)
            }
            DispenseOutcome(false, error = "Failed to encode a healthy card after 3 attempts")
        } finally {
            isBusyInTransaction = false
        }
    }

    /**
     * Check-out Card Return & Wipe:
     * Enable front intake -> wait up to 20s for card -> read UID -> overwrite sector with REVOKED ->
     * capture physical card into internal box.
     */
    suspend fun intakeWipeAndCapture(expectedUid: String, revokedSector48: ByteArray): Boolean = execute {
        if (connectedPort == null || !NativeHalBridge.isLoaded) return@execute false
        isBusyInTransaction = true
        updateState(DeviceHealthState.BUSY, "Waiting for room card return...")
        try {
            if (NativeHalBridge.nativeK750TransportCmd(4) != 0) return@execute false // FC8 Front intake
            var cardArrived = false
            repeat(40) {
                delay(500)
                val st = NativeHalBridge.nativeK750QuerySensors()
                if (st.size >= 7 && st[0] == 1 && st[4] == 1) {
                    cardArrived = true
                    return@repeat
                }
            }
            if (!cardArrived) {
                NativeHalBridge.nativeK750TransportCmd(0) // Reset intake gate
                return@execute false
            }
            val uidBytes = NativeHalBridge.nativeK750GetCardUid()
            val uidHex = uidBytes?.joinToString("") { "%02X".format(it) } ?: ""
            if (expectedUid.isNotBlank() && !uidHex.equals(expectedUid, ignoreCase = true)) {
                NativeHalBridge.nativeK750TransportCmd(3) // Eject wrong card
                return@execute false
            }
            NativeHalBridge.nativeK750WriteSectorBlocks(
                MifareKeyConfig.HOTEL_SECTOR,
                MifareKeyConfig.DEFAULT_KEY_A,
                revokedSector48
            )
            NativeHalBridge.nativeK750TransportCmd(5) // DB -> capture into internal box
            updateState(DeviceHealthState.READY, "Card $uidHex wiped & reclaimed")
            true
        } finally {
            isBusyInTransaction = false
        }
    }
}
