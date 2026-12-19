// xFermata: where the measured touch calibrations are kept (AARE keeps them in its car list).
package me.aap.fermata.projection.calibration

import aap_protobuf.service.control.message.ServiceDiscoveryResponseOuterClass.ServiceDiscoveryResponse
import android.content.Context
import java.util.Locale

/** One touch calibration per head unit, in the app's preferences. */
class TouchCalibrationStore(context: Context) {
    private val prefs = (context.applicationContext ?: context).getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun get(key: String): TouchCalibration? = TouchCalibration.decode(prefs.getString(CAL + key, null))

    /** Stores [c] for the head unit [key]; null forgets it. */
    fun set(key: String, c: TouchCalibration?) {
        prefs.edit().apply { if (c == null) remove(CAL + key) else putString(CAL + key, c.encode()) }.apply()
    }

    /** The head unit connected now or, with none, the last one: what the phone's settings act on. */
    var lastKey: String?
        get() = prefs.getString(LAST, null)
        set(v) { if (v != lastKey) prefs.edit().putString(LAST, v).apply() }

    companion object {
        const val PREFS = "xf_projection_touch"
        private const val CAL = "cal:"
        private const val LAST = "last"

        /**
         * What a calibration belongs to: the kind of car and head unit and its declared touch panel.
         * Nothing of the owner's in it: not the name the car shows, not its vehicle id or addresses.
         */
        @Suppress("DEPRECATION") // Older head units fill in only the response's own fields.
        fun keyOf(r: ServiceDiscoveryResponse, panelWidth: Int, panelHeight: Int): String {
            val hu = r.headunitInfo
            return listOf(hu.make.ifEmpty { r.make }, hu.model.ifEmpty { r.model }, hu.headUnitMake.ifEmpty { r.headUnitMake },
                hu.headUnitModel.ifEmpty { r.headUnitModel }, "${panelWidth}x$panelHeight")
                .joinToString("|") { it.trim().lowercase(Locale.ROOT) }
        }
    }
}
