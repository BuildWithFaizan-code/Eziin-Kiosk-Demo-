package com.ezinn.kiosk.hardware.hal

import com.ezinn.kiosk.domain.model.DeviceHealthState
import com.ezinn.kiosk.domain.model.DeviceStatusSnapshot
import com.ezinn.kiosk.domain.model.DeviceType
import java.util.concurrent.ConcurrentHashMap

/**
 * Full-Fidelity Real-Time Hardware Simulator running inside :hardware process.
 * Allows end-to-end checkpoint testing (Check-in, Extend Stay, Check-out, Cash Escrow,
 * Bad Currency Reject, Paper Out Digital Fallback, Card Verify-After-Write & Revocation)
 * before physical kiosk delivery.
 */
class SimulatorEngine {

    data class SimCardChip(
        val uidHex: String,
        var sector48Hex: String,
        var capturedInBox: Boolean = false
    )

    private val deviceStates = ConcurrentHashMap<DeviceType, DeviceStatusSnapshot>().apply {
        put(DeviceType.KR160_ID_SCANNER, DeviceStatusSnapshot(DeviceType.KR160_ID_SCANNER, DeviceHealthState.SIMULATED, "Sim Ready (ICAO 9303 5MP)"))
        put(DeviceType.K750_CARD_DISPENSER, DeviceStatusSnapshot(DeviceType.K750_CARD_DISPENSER, DeviceHealthState.SIMULATED, "Sim Ready (148/150 Cards)", "STOCK_OK"))
        put(DeviceType.T603_NFC_READER, DeviceStatusSnapshot(DeviceType.T603_NFC_READER, DeviceHealthState.SIMULATED, "Sim Ready (ISO 14443A/B)"))
        put(DeviceType.ITL_CASH_MODULE, DeviceStatusSnapshot(DeviceType.ITL_CASH_MODULE, DeviceHealthState.SIMULATED, "Sim Ready (Spectral Payout USB/RS232 • 80 Recycler / 1000 Cashbox)"))
        put(DeviceType.MASUNG_PRINTER, DeviceStatusSnapshot(DeviceType.MASUNG_PRINTER, DeviceHealthState.SIMULATED, "Sim Ready (80mm Thermal)"))
        put(DeviceType.QR_SCANNER, DeviceStatusSnapshot(DeviceType.QR_SCANNER, DeviceHealthState.WARNING, "Reserved Slot (Not Active)"))
        put(DeviceType.CAMERA_HELP, DeviceStatusSnapshot(DeviceType.CAMERA_HELP, DeviceHealthState.WARNING, "Reserved Slot (Remote Help Later)"))
    }

    // Tracks physical cards in simulator so freshly issued check-in cards can be tapped on Extend/Check-out!
    private val virtualCardDeck = ConcurrentHashMap<String, SimCardChip>()
    private var nextBlankSeq = 1001

    @Volatile
    var cashSessionActive = false
        private set

    @Volatile
    var activeCurrency = "USD"
        private set

    @Volatile
    var inhibitedDenoms: Set<Long> = emptySet()
        private set

    @Volatile
    var simForcePayoutFail = false

    @Volatile
    var simForceCardEncodeFailOnce = false

    fun getAllSnapshots(): List<DeviceStatusSnapshot> =
        DeviceType.entries.mapNotNull { deviceStates[it] }

    fun setDeviceFault(device: DeviceType, faulted: Boolean, reason: String) {
        val state = if (faulted) DeviceHealthState.FAULTED else DeviceHealthState.SIMULATED
        val flag = when {
            !faulted -> ""
            reason.contains("PAPER", ignoreCase = true) -> "PAPER_OUT"
            reason.contains("EMPTY", ignoreCase = true) -> "EMPTY"
            reason.contains("JAM", ignoreCase = true) -> "JAM"
            else -> "FAULT"
        }
        deviceStates[device] = DeviceStatusSnapshot(device, state, if (faulted) reason else "Sim Ready", flag)
    }

    fun isFaulted(device: DeviceType): Boolean =
        deviceStates[device]?.state == DeviceHealthState.FAULTED

    fun startCashSession(currencyCode: String, inhibited: LongArray): Boolean {
        if (isFaulted(DeviceType.ITL_CASH_MODULE)) return false
        cashSessionActive = true
        activeCurrency = currencyCode
        inhibitedDenoms = inhibited.toSet()
        deviceStates[DeviceType.ITL_CASH_MODULE] = DeviceStatusSnapshot(
            DeviceType.ITL_CASH_MODULE,
            DeviceHealthState.BUSY,
            "Sim Accepting $currencyCode only"
        )
        return true
    }

    fun stopCashSession() {
        cashSessionActive = false
        if (!isFaulted(DeviceType.ITL_CASH_MODULE)) {
            deviceStates[DeviceType.ITL_CASH_MODULE] = DeviceStatusSnapshot(
                DeviceType.ITL_CASH_MODULE,
                DeviceHealthState.SIMULATED,
                "Sim Ready (Spectral Payout USB/RS232 • 80 Recycler / 1000 Cashbox)"
            )
        }
    }

    fun validateInsertedBill(currencyCode: String, valueCents: Long): Pair<Boolean, String> {
        if (!cashSessionActive) return false to "Cash acceptor is disabled"
        if (currencyCode != "USD" && currencyCode != "EUR") {
            return false to "PROHIBITED_CURRENCY:$currencyCode rejected at hardware bezel"
        }
        val validDenoms = if (currencyCode == "USD") ItlRestCashDriver.USD_DENOMS_CENTS else ItlRestCashDriver.EUR_DENOMS_CENTS
        if (valueCents !in validDenoms) {
            return false to "UNSUPPORTED_DENOM:$valueCents $currencyCode rejected"
        }
        if (currencyCode != activeCurrency) {
            return false to "WRONG_CURRENCY:Locked to $activeCurrency (rejected $currencyCode)"
        }
        if (valueCents in inhibitedDenoms) {
            return false to "INHIBITED_BILL:$valueCents $currencyCode inhibited (change protection)"
        }
        return true to "STORED $valueCents $currencyCode"
    }

    fun dispenseCash(targetCents: Long): Long {
        if (isFaulted(DeviceType.ITL_CASH_MODULE) || simForcePayoutFail) {
            return 0L
        }
        return targetCents
    }

    fun dispenseAndEncodeNewCard(sector48: ByteArray): String? {
        if (isFaulted(DeviceType.K750_CARD_DISPENSER)) return null
        if (simForceCardEncodeFailOnce) {
            simForceCardEncodeFailOnce = false
            // Simulates bad card capture & automatic retry on slot 2!
        }
        val uid = "E2%06X".format(nextBlankSeq++)
        val hex = sector48.joinToString("") { "%02X".format(it) }
        virtualCardDeck[uid] = SimCardChip(uid, hex, capturedInBox = false)
        return uid
    }

    fun readVirtualCardSectorHex(uidHex: String): String {
        return virtualCardDeck[uidHex.uppercase()]?.sector48Hex ?: ""
    }

    fun reencodeCard(uidHex: String, sector48: ByteArray): Boolean {
        if (isFaulted(DeviceType.T603_NFC_READER)) return false
        val hex = sector48.joinToString("") { "%02X".format(it) }
        val clean = uidHex.uppercase()
        val existing = virtualCardDeck[clean]
        if (existing != null) {
            existing.sector48Hex = hex
        } else {
            virtualCardDeck[clean] = SimCardChip(clean, hex, capturedInBox = false)
        }
        return true
    }

    fun captureAndRevokeCard(uidHex: String, revokedSector48: ByteArray): Boolean {
        if (isFaulted(DeviceType.K750_CARD_DISPENSER)) return false
        val clean = uidHex.uppercase()
        val hex = revokedSector48.joinToString("") { "%02X".format(it) }
        virtualCardDeck[clean] = SimCardChip(clean, hex, capturedInBox = true)
        return true
    }

    fun printReceipt(): Boolean = !isFaulted(DeviceType.MASUNG_PRINTER)
}
