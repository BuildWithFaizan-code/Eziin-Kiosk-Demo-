package com.ezinn.kiosk.hardware.hal

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import com.ezinn.kiosk.domain.model.DeviceHealthState
import com.ezinn.kiosk.domain.model.DeviceType
import com.ezinn.kiosk.hardware.jni.NativeHalBridge

/**
 * Native 64-bit/32-bit USB CCID + PC/SC Driver for T-603 (CRT-603-CZX) NFC Reader.
 * Uses Android UsbManager bulk endpoints + C++ CCID frame builder in libezinn_hal.so.
 */
class T603NfcDriver(context: Context) : BaseDeviceActor(DeviceType.T603_NFC_READER) {

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private var usbDevice: UsbDevice? = null
    private var usbInterface: UsbInterface? = null
    private var connection: UsbDeviceConnection? = null
    private var epIn: UsbEndpoint? = null
    private var epOut: UsbEndpoint? = null
    private var seq: Int = 1

    data class TappedCardData(
        val uidHex: String,
        val sectorBytes: ByteArray?
    )

    suspend fun probeAndOpen(): Boolean = execute {
        if (!NativeHalBridge.isLoaded) {
            updateState(DeviceHealthState.DISCONNECTED, "Native HAL .so unavailable")
            return@execute false
        }
        val candidate = usbManager.deviceList.values.firstOrNull { dev ->
            (0 until dev.interfaceCount).any { idx ->
                dev.getInterface(idx).interfaceClass == UsbConstants.USB_CLASS_CSCID ||
                    dev.vendorId == 0x23A4 // Creator CRT series VID
            }
        }
        if (candidate == null) {
            updateState(DeviceHealthState.DISCONNECTED, "No USB CCID NFC reader detected")
            return@execute false
        }
        if (!usbManager.hasPermission(candidate)) {
            updateState(DeviceHealthState.WARNING, "USB permission pending for T-603")
            return@execute false
        }

        val intf = (0 until candidate.interfaceCount)
            .map { candidate.getInterface(it) }
            .firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_CSCID }
            ?: candidate.getInterface(0)

        var inEp: UsbEndpoint? = null
        var outEp: UsbEndpoint? = null
        for (i in 0 until intf.endpointCount) {
            val ep = intf.getEndpoint(i)
            if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.direction == UsbConstants.USB_DIR_IN) inEp = ep
                else outEp = ep
            }
        }
        if (inEp == null || outEp == null) {
            updateState(DeviceHealthState.FAULTED, "T-603 missing bulk endpoints")
            return@execute false
        }
        val conn = usbManager.openDevice(candidate) ?: run {
            updateState(DeviceHealthState.FAULTED, "Failed to open T-603 USB")
            return@execute false
        }
        if (!conn.claimInterface(intf, true)) {
            conn.close()
            updateState(DeviceHealthState.FAULTED, "Failed to claim T-603 interface")
            return@execute false
        }
        usbDevice = candidate
        usbInterface = intf
        connection = conn
        epIn = inEp
        epOut = outEp

        // Power on RF & switch CRT-603 to Mifare S50 mode
        transceiveCcid(NativeHalBridge.nativeCrt603BuildPowerOn(nextSeq()))
        updateState(DeviceHealthState.READY, "T-603 NFC Reader ready (${candidate.deviceName})")
        true
    }

    suspend fun tryReadTappedCard(): TappedCardData? = execute {
        if (connection == null || !NativeHalBridge.isLoaded) return@execute null
        val uidApduResp = transceiveCcid(NativeHalBridge.nativeCrt603BuildGetUid(nextSeq())) ?: return@execute null
        if (uidApduResp.size < 4 || uidApduResp[uidApduResp.size - 2] != 0x90.toByte()) {
            return@execute null
        }
        val uidBytes = uidApduResp.copyOfRange(0, uidApduResp.size - 2)
        val uidHex = uidBytes.joinToString("") { "%02X".format(it) }

        // Load Key A & read 3 blocks (8, 9, 10) from Sector 2
        val loadKey = byteArrayOf(0xFF.toByte(), 0x82.toByte(), 0x00, 0x00, 0x06) + MifareKeyConfig.DEFAULT_KEY_A
        transceiveCcid(NativeHalBridge.nativeCrt603BuildXfr(nextSeq(), loadKey))

        val sectorData = ByteArray(48)
        for (rel in 0 until 3) {
            val absBlock = (MifareKeyConfig.HOTEL_SECTOR * 4 + rel).toByte()
            val authApdu = byteArrayOf(0xFF.toByte(), 0x86.toByte(), 0x00, 0x00, 0x05, 0x01, 0x00, absBlock, 0x60, 0x00)
            val authRx = transceiveCcid(NativeHalBridge.nativeCrt603BuildXfr(nextSeq(), authApdu))
            if (authRx == null || authRx.size < 2 || authRx[authRx.size - 2] != 0x90.toByte()) {
                return@execute TappedCardData(uidHex, null)
            }
            val readApdu = byteArrayOf(0xFF.toByte(), 0xB0.toByte(), 0x00, absBlock, 0x10)
            val readRx = transceiveCcid(NativeHalBridge.nativeCrt603BuildXfr(nextSeq(), readApdu))
            if (readRx == null || readRx.size < 18) {
                return@execute TappedCardData(uidHex, null)
            }
            System.arraycopy(readRx, 0, sectorData, rel * 16, 16)
        }
        TappedCardData(uidHex, sectorData)
    }

    suspend fun writeSectorOnTappedCard(expectedUid: String, sector48: ByteArray): Boolean = execute {
        if (connection == null || sector48.size < 48 || !NativeHalBridge.isLoaded) return@execute false
        val tapped = tryReadTappedCardInternal() ?: return@execute false
        if (expectedUid.isNotBlank() && !tapped.equals(expectedUid, ignoreCase = true)) return@execute false

        val loadKey = byteArrayOf(0xFF.toByte(), 0x82.toByte(), 0x00, 0x00, 0x06) + MifareKeyConfig.DEFAULT_KEY_A
        transceiveCcid(NativeHalBridge.nativeCrt603BuildXfr(nextSeq(), loadKey))

        for (rel in 0 until 3) {
            val absBlock = (MifareKeyConfig.HOTEL_SECTOR * 4 + rel).toByte()
            val authApdu = byteArrayOf(0xFF.toByte(), 0x86.toByte(), 0x00, 0x00, 0x05, 0x01, 0x00, absBlock, 0x60, 0x00)
            val authRx = transceiveCcid(NativeHalBridge.nativeCrt603BuildXfr(nextSeq(), authApdu))
            if (authRx == null || authRx.size < 2 || authRx[authRx.size - 2] != 0x90.toByte()) return@execute false

            val block16 = sector48.copyOfRange(rel * 16, rel * 16 + 16)
            val writeApdu = byteArrayOf(0xFF.toByte(), 0xD6.toByte(), 0x00, absBlock, 0x10) + block16
            val writeRx = transceiveCcid(NativeHalBridge.nativeCrt603BuildXfr(nextSeq(), writeApdu))
            if (writeRx == null || writeRx.size < 2 || writeRx[writeRx.size - 2] != 0x90.toByte()) return@execute false
        }
        true
    }

    private fun tryReadTappedCardInternal(): String? {
        val uidResp = transceiveCcid(NativeHalBridge.nativeCrt603BuildGetUid(nextSeq())) ?: return null
        if (uidResp.size < 4 || uidResp[uidResp.size - 2] != 0x90.toByte()) return null
        return uidResp.copyOfRange(0, uidResp.size - 2).joinToString("") { "%02X".format(it) }
    }

    private fun transceiveCcid(txPacket: ByteArray): ByteArray? {
        val conn = connection ?: return null
        val out = epOut ?: return null
        val inp = epIn ?: return null
        val sent = conn.bulkTransfer(out, txPacket, txPacket.size, 800)
        if (sent <= 0) return null
        val rxBuf = ByteArray(270)
        val rec = conn.bulkTransfer(inp, rxBuf, rxBuf.size, 1000)
        if (rec < 10) return null
        return NativeHalBridge.nativeCrt603ParseResponse(rxBuf.copyOf(rec))
    }

    private fun nextSeq(): Int {
        seq = (seq + 1) and 0xFF
        return seq
    }

    override fun shutdown() {
        try {
            usbInterface?.let { connection?.releaseInterface(it) }
            connection?.close()
        } catch (_: Exception) {
        }
        super.shutdown()
    }
}
