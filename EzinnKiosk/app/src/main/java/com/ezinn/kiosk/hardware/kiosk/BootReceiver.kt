package com.ezinn.kiosk.hardware.kiosk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.ezinn.kiosk.MainActivity

/**
 * Automatically relaunches the EZinn Concierge Kiosk UI when the Android kiosk unit boots up.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_LOCKED_BOOT_COMPLETED) {
            val launch = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            context.startActivity(launch)
        }
    }
}
