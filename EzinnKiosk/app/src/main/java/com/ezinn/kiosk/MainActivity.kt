package com.ezinn.kiosk

import android.content.BroadcastReceiver
import android.os.Bundle
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.ezinn.kiosk.hardware.kiosk.KioskLockManager
import com.ezinn.kiosk.ui.screens.KioskRootApp
import com.ezinn.kiosk.ui.theme.EzinnKioskTheme

class MainActivity : ComponentActivity() {

    private var usbReceiver: BroadcastReceiver? = null
    private lateinit var app: EzinnKioskApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as EzinnKioskApp

        KioskLockManager.applyImmersiveKioskMode(this)
        KioskLockManager.requestMissingUsbPermissions(this)
        usbReceiver = KioskLockManager.registerUsbReceiver(this) {
            app.hardwareClient.probeAllDevices()
        }

        setContent {
            EzinnKioskTheme {
                KioskRootApp(orchestrator = app.orchestrator)
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (::app.isInitialized) {
            app.orchestrator.touchActivity()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            KioskLockManager.applyImmersiveKioskMode(this)
        }
    }

    override fun onDestroy() {
        usbReceiver?.let { runCatching { unregisterReceiver(it) } }
        super.onDestroy()
    }
}
