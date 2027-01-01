package me.aap.fermata.projection

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import me.aap.fermata.projection.ProjLog as Log
import me.aap.fermata.projection.transport.UsbAccessoryTransport

/**
 * Started by Android when a wired head unit switches the phone to accessory mode (only while the
 * Projection mode is on, see [setEnabled]): hands the accessory to [ProjectionService] and goes.
 */
class UsbAccessoryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val a: UsbAccessory? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY)
        if (a != null && UsbAccessoryTransport.isAndroidAuto(a)) {
            Log.i(TAG, "head unit attached: ${a.manufacturer} ${a.model}")
            ProjectionService.startUsb(this, a)
        } else {
            // The filter lets only Android Auto's models through: said, so a cable that does nothing can be told apart
            Log.w(TAG, if (a == null) "started without an accessory" else "not an Android Auto head unit: ${a.manufacturer} ${a.model}")
        }
        finish()
    }

    companion object {
        private const val TAG = "XfUsbAccessory"

        /**
         * The Projection mode switch: while enabled, Android offers wired head units to us (the user
         * picks us over Google's Android Auto once, "always" sticks).
         */
        fun setEnabled(context: Context, enabled: Boolean) {
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context, UsbAccessoryActivity::class.java),
                if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                PackageManager.DONT_KILL_APP,
            )
        }

        fun isEnabled(context: Context) = context.packageManager.getComponentEnabledSetting(
            ComponentName(context, UsbAccessoryActivity::class.java)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }
}
