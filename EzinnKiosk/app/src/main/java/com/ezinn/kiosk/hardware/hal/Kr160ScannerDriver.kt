package com.ezinn.kiosk.hardware.hal

import com.ezinn.kiosk.domain.model.DeviceHealthState
import com.ezinn.kiosk.domain.model.DeviceType
import com.ezinn.kiosk.hardware.jni.NativeHalBridge

/**
 * KR160 ID & Passport Scanner Driver.
 * Pairs with native C++ ICAO 9303 MRZ parser & check-digit validator in libezinn_hal.so.
 * Supports USB HID/CDC/Serial raw MRZ feeds and optional drop-in Sinosecu Android SDK hook.
 */
class Kr160ScannerDriver : BaseDeviceActor(DeviceType.KR160_ID_SCANNER) {

    interface ExternalVendorSdkHook {
        fun isConnected(): Boolean
        fun triggerCaptureMrz(): String?
    }

    @Volatile
    var vendorHook: ExternalVendorSdkHook? = null

    suspend fun probe(): Boolean = execute {
        val connected = vendorHook?.isConnected() == true
        if (connected) {
            updateState(DeviceHealthState.READY, "KR160 Passport Scanner online")
        } else {
            updateState(DeviceHealthState.DISCONNECTED, "KR160 waiting for USB/SDK hook")
        }
        connected
    }

    suspend fun captureRawMrz(): String? = execute {
        isBusyInTransaction = true
        try {
            vendorHook?.triggerCaptureMrz()
        } finally {
            isBusyInTransaction = false
        }
    }

    fun parseMrzNative(rawMrz: String) = NativeHalBridge.parseMrz(rawMrz)
}
